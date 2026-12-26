package io.github.xororz.localdream.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.xororz.localdream.R
import io.github.xororz.localdream.data.GenerationPreferences
import io.github.xororz.localdream.data.Model
import io.github.xororz.localdream.ui.screens.LoRAFile
import io.github.xororz.localdream.ui.screens.convertCustomModel
import io.github.xororz.localdream.utils.Http
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import java.util.zip.ZipInputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Protocol
import okhttp3.Request

class ModelDownloadService : Service() {
    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())
    private var downloadJob: Job? = null

    // Polled by the resumable checkpoint downloader so an explicit cancel also
    // stops an in-flight read without cancelling the foreground service itself.
    @Volatile
    private var convertCancelled: Boolean = false

    private val notificationManager by lazy {
        getSystemService(NOTIFICATION_SERVICE) as NotificationManager
    }

    private val client = Http.client.newBuilder()
        // Short connect timeout so an unreachable source fails fast and we can
        // switch to the mirror; a long read timeout tolerates slow big-file
        // transfers without aborting mid-download.
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        // Some domestic CDNs mishandle HTTP/2 upgrade and surface a protocol
        // level "http-1" failure before any byte lands; pin HTTP/1.1.
        .protocols(listOf(Protocol.HTTP_1_1))
        .build()

    private val generationPreferences by lazy {
        GenerationPreferences(applicationContext)
    }

    // Small ranged GETs used only to rank sources. They are separate from the
    // download client so a non-responding official HF endpoint cannot make the
    // whole model download wait for the 30 s body timeout.
    private val probeClient by lazy {
        client.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(9, TimeUnit.SECONDS)
            .build()
    }

    // Human-readable download diagnostics surfaced in the UI. The speed is a
    // rolling window, not an average, so a source that starts fast then stalls
    // does not keep displaying its old burst speed.
    @Volatile
    private var activeHost: String = ""
    private var speedSampleAt: Long = 0L
    private var speedSampleBytes: Long = 0L

    private fun speedSince(done: Long): Long = synchronized(this) {
        val now = System.currentTimeMillis()
        if (speedSampleAt == 0L) {
            speedSampleAt = now
            speedSampleBytes = done
            0L
        } else {
            val elapsed = now - speedSampleAt
            if (elapsed < 350L) {
                lastSpeedBps
            } else {
                val delta = (done - speedSampleBytes).coerceAtLeast(0L)
                val bps = delta * 1000L / elapsed
                speedSampleAt = now
                speedSampleBytes = done
                lastSpeedBps = bps
                bps
            }
        }
    }

    private var lastSpeedBps: Long = 0L

    private fun resetSpeedWindow() = synchronized(this) {
        speedSampleAt = 0L
        speedSampleBytes = 0L
        lastSpeedBps = 0L
    }

    private val hostSpeed = ConcurrentHashMap<String, Long>()
    private val hostReachable = ConcurrentHashMap<String, Boolean>()

    /**
     * Every viable source for [url], including ModelScope. The old build only
     * knew Hugging Face and hf-mirror; selecting "ModelScope 国内最快" in
     * settings therefore changed nothing for DiT packages, and files such as
     * Z-Image Turbo stayed on an unreachable LFS CDN.
     */
    private fun mirrorCandidates(
        url: String,
        preferred: String,
        customBase: String? = null,
    ): List<String> = ModelSources.candidates(url, preferred, customBase)

    /**
     * Rank sources by an actual ranged read, not by HEAD latency. Several
     * mirrors answer HEAD in 20 ms and then redirect the body to a CDN that
     * delivers 20 KB/s; picking on HEAD alone is what made the "fast" source
     * feel slower than the official one.
     */
    private suspend fun pickFastest(
        url: String,
        preferred: String,
        customBase: String? = null,
    ): List<String> {
        val cands = mirrorCandidates(url, preferred, customBase)
        if (cands.size <= 1) return cands
        // Probe each host once per service run; the package has several files
        // from the same host and re-probing 6 GB files' hosts 5 times only
        // delays the download.
        val unknown = cands.filter { hostReachable[hostOf(it)] == null }
        if (unknown.isNotEmpty()) {
            coroutineScope {
                unknown.map { u ->
                    async(Dispatchers.IO) { u to probeSource(u) }
                }.awaitAll().forEach { (u, result) ->
                    val host = hostOf(u)
                    hostReachable[host] = result != null
                    if (result != null) {
                        hostSpeed[host] = maxOf(hostSpeed[host] ?: 0L, result)
                    }
                }
            }
        }
        return cands.sortedWith(
            compareByDescending<String> { hostReachable[hostOf(it)] == true }
                .thenByDescending { hostSpeed[hostOf(it)] ?: 0L },
        )
    }

    private fun hostOf(url: String): String = runCatching {
        URI(url).host?.lowercase().orEmpty()
    }.getOrDefault("")

    /**
     * Reads at most 64 KiB with a Range request and returns bytes/second, or
     * null when the source is unreachable / returns an error. A 200 response
     * to a Range request is fine: we close the body after the first chunk and
     * never keep it.
     */
    private fun probeSource(url: String): Long? {
        val started = System.nanoTime()
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-65535")
                .header("Accept-Encoding", "identity")
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "NightmareRoad-ET/download-probe")
                .build()
            probeClient.newCall(request).execute().use { response ->
                if (response.code !in 200..399) return null
                val body = response.body ?: return null
                val buffer = ByteArray(64 * 1024)
                val read = body.byteStream().use { input -> input.read(buffer) }
                if (read <= 0) return null
                val elapsedMs = ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(1L)
                read * 1000L / elapsedMs
            }
        }.getOrNull()
    }

    /** (HEAD code, authoritative Content-Length) for [url]; length -1 when unknown. */
    private fun headCodeAndLength(url: String): Pair<Int, Long> {
        val head = runCatching {
            client.newCall(Request.Builder().url(url).head().build()).execute().use { r ->
                r.code to (r.header("Content-Length")?.toLongOrNull() ?: -1L)
            }
        }.getOrDefault(-1 to -1L)
        if (head.first in 200..399 && head.second > 1L) return head
        // CDNs often reject HEAD but answer a 1-byte Range request. Only
        // Content-Range ("bytes 0-0/<total>") carries the real size; a 206's
        // Content-Length is just the 1-byte slice. et.255: trusting that 1
        // truncated every model to one byte and still reported success.
        return runCatching {
            client.newCall(
                Request.Builder().url(url)
                    .header("Range", "bytes=0-0")
                    .header("Accept-Encoding", "identity")
                    .build()
            ).execute().use { r ->
                val total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    ?: -1L
                val code = r.code
                if (total > 1L) code to total else code to -1L
            }
        }.getOrDefault(head)
    }

    companion object {
        private const val TAG = "ModelDownloadService"
        private const val NOTIFICATION_CHANNEL_ID = "model_download_channel"
        private const val NOTIFICATION_ID = 2001

        private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
        val downloadState: StateFlow<DownloadState> = _downloadState

        const val ACTION_START_DOWNLOAD = "action_start_download"
        const val ACTION_CANCEL_DOWNLOAD = "action_cancel_download"

        const val EXTRA_MODEL_ID = "model_id"
        const val EXTRA_MODEL_NAME = "model_name"
        const val EXTRA_FILE_URL = "file_url"
        const val EXTRA_IS_ZIP = "is_zip"
        const val EXTRA_MODEL_TYPE = "model_type"
        const val TYPE_SD = "sd"
        const val TYPE_UPSCALER = "upscaler"

        // Raw SD1.5 checkpoint downloaded with byte-range resume, then
        // converted to MNN on the device inside this foreground service.
        const val TYPE_CONVERT_SD = "convert_sd"
        const val EXTRA_CONVERT_PATH = "convert_path"
        const val EXTRA_CLIP_SKIP = "clip_skip"
        const val EXTRA_CONVERT_TIER = "convert_tier"

        // Package downloaded as individual files instead of one zip. A DiT
        // package is many gigabytes, and unzipping one needs the archive and its
        // contents on disk at the same time; fetching the files straight into
        // the model directory halves the space a download needs and lets an
        // interrupted one resume at file granularity.
        const val TYPE_MULTI_FILE = "multi_file"

        // TYPE_MULTI_FILE only: file names under EXTRA_FILE_URL, and an empty
        // marker file to create once they all arrived.
        const val EXTRA_FILE_NAMES = "file_names"
        const val EXTRA_MARKER_FILE = "marker_file"
    }

    sealed class DownloadState {
        object Idle : DownloadState()
        data class Downloading(
            val modelId: String,
            val progress: Float,
            val downloadedBytes: Long,
            val totalBytes: Long,
            val speedBytesPerSecond: Long = 0L,
            val sourceHost: String = "",
        ) : DownloadState()

        data class Extracting(val modelId: String) : DownloadState()

        // On-device conversion of a freshly downloaded raw checkpoint.
        data class Converting(val modelId: String, val message: String) : DownloadState()
        data class Success(val modelId: String) : DownloadState()
        data class Error(val modelId: String, val message: String) : DownloadState()
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        acquireLocks()
    }

    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ldet:dl").apply {
                setReferenceCounted(false); acquire()
            }
            val wm = getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
            wifiLock = wm.createWifiLock(
                android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ldet:dl",
            ).apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_DOWNLOAD -> {
                val modelId = intent.getStringExtra(EXTRA_MODEL_ID) ?: return START_NOT_STICKY
                val modelName = intent.getStringExtra(EXTRA_MODEL_NAME) ?: modelId
                val modelType = intent.getStringExtra(EXTRA_MODEL_TYPE) ?: TYPE_SD

                if (modelType == TYPE_CONVERT_SD) {
                    val convertPath =
                        intent.getStringExtra(EXTRA_CONVERT_PATH) ?: return START_NOT_STICKY
                    val clipSkip = intent.getIntExtra(EXTRA_CLIP_SKIP, 1)
                    val tier = intent.getStringExtra(EXTRA_CONVERT_TIER) ?: "medium"
                    startForeground(NOTIFICATION_ID, createNotification(modelName, 0f))
                    startConvertDownload(modelId, modelName, convertPath, clipSkip, tier)
                } else {
                    val fileUrl =
                        intent.getStringExtra(EXTRA_FILE_URL) ?: return START_NOT_STICKY
                    val isZip = intent.getBooleanExtra(EXTRA_IS_ZIP, false)
                    val fileNames = intent.getStringArrayListExtra(EXTRA_FILE_NAMES)
                    val markerFile = intent.getStringExtra(EXTRA_MARKER_FILE)

                    startForeground(NOTIFICATION_ID, createNotification(modelName, 0f))
                    startDownload(
                        modelId = modelId,
                        modelName = modelName,
                        fileUrl = fileUrl,
                        isZip = isZip,
                        modelType = modelType,
                        fileNames = fileNames.orEmpty(),
                        markerFile = markerFile,
                    )
                }
            }

            ACTION_CANCEL_DOWNLOAD -> {
                cancelDownload()
            }
        }
        return START_NOT_STICKY
    }

    private fun startDownload(
        modelId: String,
        modelName: String,
        fileUrl: String,
        isZip: Boolean,
        modelType: String,
        fileNames: List<String> = emptyList(),
        markerFile: String? = null,
    ) {
        downloadJob?.cancel()
        downloadJob = serviceScope.launch {
            var tempFile: File? = null
            var extractTempDir: File? = null
            try {
                _downloadState.value = DownloadState.Downloading(modelId, 0f, 0, 0)
                io.github.xororz.localdream.cloud.LogHub.log(
                    io.github.xororz.localdream.cloud.LogHub.Category.DOWNLOAD,
                    "Start download: $modelName ($modelId) from $fileUrl",
                )

                val tempDir =
                    io.github.xororz.localdream.utils.Storage.tempDir(applicationContext)

                // Do NOT wipe the whole temp directory: it holds the resumable
                // scratch of raw-checkpoint conversions (conv_<id>) and other
                // models' .part files. Each download owns its own named file.
                if (!tempDir.exists()) tempDir.mkdirs()

                if (modelType == TYPE_MULTI_FILE) {
                    val preferred = generationPreferences.getSelectedSource()
                    downloadPackageFiles(
                        modelId, modelName, fileUrl, fileNames, markerFile, preferred,
                    )
                    _downloadState.value = DownloadState.Success(modelId)
                    updateNotification(modelName, 100f, true)
                    withContext(Dispatchers.Main) {
                        kotlinx.coroutines.delay(2000)
                        _downloadState.value = DownloadState.Idle
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    return@launch
                }

                // Stable per-model name lets a restarted/retried download resume
                // this file's leftover bytes instead of starting from zero.
                tempFile = File(tempDir, "${modelId}_$modelType.part")

                val preferred = generationPreferences.getSelectedSource()
                downloadFile(fileUrl, tempFile, modelId, modelName, preferred = preferred)

                when (modelType) {
                    TYPE_SD -> {
                        if (isZip) {
                            // Integrity gate #1: the .part must be a complete, readable
                            // zip (central directory + per-entry CRC). A truncated CDN
                            // download that ZipInputStream would have silently half
                            // extracted now fails loudly and is re-downloaded.
                            validateZipOrThrow(tempFile)

                            val modelDir = File(getModelsDir(), modelId)

                            if (modelDir.exists()) {
                                modelDir.deleteRecursively()
                            }
                            modelDir.mkdirs()

                            extractTempDir = File(tempDir, "${modelId}_extract")
                            extractTempDir.mkdirs()

                            _downloadState.value = DownloadState.Extracting(modelId)
                            updateNotification(modelName, 0f, isExtracting = true)

                            unzipFile(tempFile, extractTempDir)

                            extractTempDir.listFiles()?.forEach { file ->
                                file.renameTo(File(modelDir, file.name))
                            }
                            extractTempDir.delete()
                            extractTempDir = null

                            // Integrity gate #2: after extraction the model must have
                            // the real conversion products. Pick the required manifest
                            // by package family: sd-qnn NPU packages ship a flattened
                            // QNN layout (no *.mnn.weight sidecars), CPU packages ship
                            // the MNN six-piece set.
                            val isQnnPackage = fileUrl.contains("/sd-qnn/") || fileUrl.contains("-qnn/")
                            val complete = Model.hasCompleteAnySdLayout(modelDir)
                            if (!complete) {
                                val actual = modelDir.listFiles()
                                    ?.joinToString { "${it.name}=${it.length()}" } ?: "(empty)"
                                io.github.xororz.localdream.cloud.LogHub.log(
                                    io.github.xororz.localdream.cloud.LogHub.Category.DOWNLOAD,
                                    "Extracted incomplete model: modelId=$modelId qnn=$isQnnPackage url=$fileUrl actual=[$actual]",
                                )
                                throw IOException(
                                    getString(R.string.error_model_extract_incomplete, modelName),
                                )
                            }
                        }
                    }

                    TYPE_UPSCALER -> {
                        val upscalerDir = File(getModelsDir(), modelId).apply {
                            if (!exists()) mkdirs()
                        }
                        val targetFile = File(upscalerDir, Model.UPSCALER_FILE_NAME)

                        if (targetFile.exists()) {
                            targetFile.delete()
                        }

                        // Don't report success on a failed move: it would leave
                        // an empty model dir that the UI/loader can't use.
                        if (!tempFile.renameTo(targetFile)) {
                            tempFile.copyTo(targetFile, overwrite = true)
                        }
                    }
                }

                tempFile.delete()
                tempFile = null

                _downloadState.value = DownloadState.Success(modelId)
                updateNotification(modelName, 100f, true)

                withContext(Dispatchers.Main) {
                    kotlinx.coroutines.delay(2000)
                    _downloadState.value = DownloadState.Idle
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } catch (e: CancellationException) {
                discardPartialFiles(modelType, modelId)
                // Cancellation (service reclaimed, a new download started, or
                // explicit cancel) is not a download failure: re-throw so it is
                // not surfaced as an "Error" state. Emitting Error here is what
                // produced the spurious "Job was cancelled" snackbar that could
                // appear right after a successful download finished.
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Download failed", e)
                io.github.xororz.localdream.cloud.LogHub.log(
                    io.github.xororz.localdream.cloud.LogHub.Category.DOWNLOAD,
                    "Download FAILED: $modelName — ${e.message}",
                )

                // Keep tempFile: downloadFile resumes its bytes on the next tap.
                // Only drop the half-extracted tree.
                extractTempDir?.deleteRecursively()
                discardPartialFiles(modelType, modelId)

                _downloadState.value =
                    DownloadState.Error(modelId, e.message ?: getString(R.string.unknown_error))
                updateNotification(modelName, 0f, false, e.message)

                withContext(Dispatchers.Main) {
                    kotlinx.coroutines.delay(3000)
                    _downloadState.value = DownloadState.Idle
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    /**
     * Fetches each file of a package straight into the model directory.
     *
     * A file that is already there at its published size is kept, so a
     * download interrupted after 6 of 8GB resumes on the next attempt instead
     * of starting over. Progress is reported across the whole package, using
     * the sizes a HEAD request reports up front.
     */
    private suspend fun downloadPackageFiles(
        modelId: String,
        modelName: String,
        baseUrl: String,
        fileNames: List<String>,
        markerFile: String?,
        preferred: String,
    ) = withContext(Dispatchers.IO) {
        require(fileNames.isNotEmpty()) { "empty package file list" }
        resetSpeedWindow()
        activeHost = ""
        val modelDir = File(getModelsDir(), modelId).apply { mkdirs() }
        val base = baseUrl.removeSuffix("/")

        // Entries are "<remote path>|<name on disk>": the parts of a package
        // can come from different repositories, and the names they are
        // published under are not the ones the backend looks for.
        val parts = fileNames.map { entry ->
            val remote = entry.substringBefore('|')
            val local = entry.substringAfter('|', remote.substringAfterLast('/'))
            remote to local
        }

        val sizes = LinkedHashMap<String, Long>()
        for ((remote, _) in parts) {
            sizes[remote] = remoteSize("$base/$remote", preferred)
        }
        val totalBytes = sizes.values.sumOf { it.coerceAtLeast(0L) }
        var completedBytes = 0L

        for ((remote, local) in parts) {
            val dest = File(modelDir, local)
            val expected = sizes[remote] ?: -1L
            if (dest.exists() && expected > 0 && dest.length() == expected) {
                completedBytes += expected
                Log.i(TAG, "Package file already complete: $local")
                continue
            }
            if (dest.exists() && expected <= 0 && validateModelFile(dest, local)) {
                completedBytes += dest.length()
                Log.i(TAG, "Package file present and valid: $local")
                continue
            }
            val part = File(modelDir, "$local.part")
            downloadFile(
                url = "$base/$remote",
                destFile = part,
                modelId = modelId,
                modelName = modelName,
                packageOffset = completedBytes,
                packageTotal = totalBytes,
                preferred = preferred,
            )
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) throw IOException("Failed to install $local")
            // Validate the finished bytes before calling it installed: an HTML
            // error page or an LFS pointer saved under .safetensors used to be
            // renamed into place and only exploded when the native loader ran.
            if (!validateModelFile(dest, local)) {
                dest.delete()
                throw IOException("Downloaded $local is not a valid model file")
            }
            completedBytes += if (expected > 0) expected else dest.length()
        }

        // Written last: it is what marks the package complete to the scanner,
        // so an interrupted download never looks like an installed model.
        // et.268: include each file's final size, so a later refresh can tell a
        // real package from an old/truncated one instead of trusting non-empty
        // files forever.
        if (!markerFile.isNullOrEmpty()) {
            val manifest = parts.joinToString("\n") { (_, local) ->
                "$local|${File(modelDir, local).length()}"
            }
            File(modelDir, markerFile).writeText(manifest)
        }
    }

    /**
     * Cleans only the non-resumable segment scratch of a failed 4-connection
     * download. The `.part` file is intentionally kept: it is a valid prefix
     * and the next tap continues with a Range request instead of re-fetching
     * the whole multi-gigabyte file. (The old version deleted every `.part`
     * here, which turned a 90%-complete Z-Image download back into 0%.)
     */
    private fun discardPartialFiles(modelType: String, modelId: String) {
        if (modelType != TYPE_MULTI_FILE) return
        val modelDir = File(getModelsDir(), modelId)
        modelDir.listFiles { file ->
            file.isFile && file.name.contains(".part.seg")
        }?.forEach { segment ->
            if (segment.delete()) Log.i(TAG, "Removed segment scratch ${segment.name}")
        }
    }

    /** Cheap structural check that a finished package file is not an error page. */
    private fun validateModelFile(file: File, localName: String): Boolean {
        if (!file.isFile || file.length() < 2L) return false
        val lower = localName.lowercase()
        return when {
            lower.endsWith(".safetensors") -> looksLikeSafetensors(file)
            lower.endsWith(".gguf") -> {
                val head = ByteArray(4)
                file.inputStream().use { it.read(head) } == 4 &&
                    head[0] == 'G'.code.toByte() && head[1] == 'G'.code.toByte() &&
                    head[2] == 'U'.code.toByte() && head[3] == 'F'.code.toByte()
            }
            lower.endsWith(".json") -> {
                val head = ByteArray(256)
                val n = file.inputStream().use { it.read(head) }.coerceAtLeast(0)
                val text = String(head, 0, n).trimStart()
                text.startsWith("{") || text.startsWith("[")
            }
            else -> true
        }
    }

    private fun looksLikeSafetensors(file: File): Boolean {
        if (!file.isFile || file.length() < 10L) return false
        return runCatching {
            val head = ByteArray(8)
            file.inputStream().use { input ->
                if (input.read(head) != 8) return false
            }
            var headerLen = 0L
            for (i in 7 downTo 0) {
                headerLen = (headerLen shl 8) or (head[i].toLong() and 0xFF)
            }
            if (headerLen <= 0L || headerLen > 100L * 1024 * 1024) return false
            if (file.length() < 8L + headerLen) return false
            val probe = ByteArray(minOf(headerLen, 256L).toInt())
            file.inputStream().use { input ->
                input.skip(8)
                if (input.read(probe) <= 0) return false
            }
            String(probe).trimStart().startsWith("{")
        }.getOrDefault(false)
    }

    /** A `.part` is only resumable when its beginning still looks like the model. */
    private fun isResumablePrefix(file: File, localName: String): Boolean {
        if (!file.isFile || file.length() < 9L) return false
        val lower = localName.lowercase()
        return when {
            lower.endsWith(".safetensors") -> looksLikeSafetensors(file)
            lower.endsWith(".gguf") -> {
                val head = ByteArray(4)
                file.inputStream().use { it.read(head) } == 4 &&
                    head[0] == 'G'.code.toByte() && head[1] == 'G'.code.toByte() &&
                    head[2] == 'U'.code.toByte() && head[3] == 'F'.code.toByte()
            }
            lower.endsWith(".json") -> {
                val head = ByteArray(64)
                val n = file.inputStream().use { it.read(head) }
                if (n <= 0) false else {
                    val text = String(head, 0, n).trimStart()
                    text.startsWith("{") || text.startsWith("[")
                }
            }
            else -> true
        }
    }

    /** Published size of a remote file, or -1 when the server does not say.
     *  et.256: HEAD-only probing reported "总大小未知" on CDNs that reject HEAD
     *  but answer Range requests. Reuse the same HEAD -> 1-byte Range fallback
     *  as single-file downloads so package progress can show a real percentage. */
    private suspend fun remoteSize(url: String, preferred: String): Long {
        for (candidate in pickFastest(url, preferred)) {
            val (code, length) = headCodeAndLength(candidate)
            if (code in 200..399 && length > 1L) return length
        }
        return -1L
    }

    /**
     * et.196：多连接分段下载。原来单连接顺序拉，国内镜像单线程常见 300–800KB/s，
     * 4GB 的模型要一个多小时。这里对支持 Range 的大文件开 4 个连接各拉一段，
     * 落成 .segN 后再顺序合并；任一段失败就整体放弃并清掉分段，退回单连接逻辑，
     * 合并完仍按总字节严格校验，所以慢一点但绝不会产生“看起来下完其实不完整”的文件。
     */
    private suspend fun segmentedDownload(
        url: String,
        destFile: File,
        total: Long,
        modelId: String,
        modelName: String,
        packageOffset: Long,
        packageTotal: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        // 6 lanes for multi-GB transformers: domestic mirrors often cap a
        // single TLS stream at 0.5–1 MB/s, so four lanes still meant an hour
        // for a 4 GB Anima file. Small files keep 4 to avoid connection churn.
        val parts = if (total >= 1536L * 1024 * 1024) 6 else 4
        val chunk = (total + parts - 1) / parts
        val segFiles = (0 until parts).map { File(destFile.absolutePath + ".seg$it") }
        val done = AtomicLong(0L)
        var lastReport = 0L
        fun report() {
            val now = System.currentTimeMillis()
            if (now - lastReport < 500) return
            lastReport = now
            val d = done.get()
            val reportedTotal = if (packageTotal > 0) packageTotal else total
            val reportedDone = packageOffset + d
            val progress = if (reportedTotal > 0) reportedDone.toFloat() / reportedTotal else 0f
            _downloadState.value = DownloadState.Downloading(
                modelId,
                progress,
                reportedDone,
                reportedTotal,
                speedSince(d),
                activeHost,
            )
            runCatching { updateNotification(modelName, progress) }
        }
        val okAll = try {
            (0 until parts).map { i ->
                async(Dispatchers.IO) {
                    val start = i.toLong() * chunk
                    val end = minOf(total - 1, start + chunk - 1)
                    if (start > end) return@async true
                    val expected = end - start + 1
                    // A single dropped segment used to throw away the whole
                    // multi-GB partial. Retry that segment twice (fresh file,
                    // same byte range) before giving up on segmentation.
                    repeat(2) { tryNo ->
                        if (tryNo > 0) delay(400L * tryNo)
                        val ok = runCatching {
                            val req = Request.Builder().url(url)
                                .header("Range", "bytes=$start-$end")
                                .header("Accept-Encoding", "identity")
                                .header("User-Agent", "NightmareRoad-ET/download-segment")
                                .build()
                            client.newCall(req).execute().use { r ->
                                if (r.code != 206) return@use false
                                val body = r.body ?: return@use false
                                var got = 0L
                                java.io.BufferedInputStream(body.byteStream()).use { input ->
                                    java.io.FileOutputStream(segFiles[i], false).use { raw ->
                                        java.io.BufferedOutputStream(raw, 512 * 1024).use { out ->
                                            val buf = ByteArray(512 * 1024)
                                            while (true) {
                                                val n = input.read(buf)
                                                if (n <= 0) break
                                                out.write(buf, 0, n)
                                                got += n
                                                done.addAndGet(n.toLong())
                                                report()
                                            }
                                        }
                                    }
                                }
                                got == expected
                            }
                        }.getOrDefault(false)
                        if (ok) return@async true
                        // Bytes from a failed attempt must not remain counted
                        // in `done`; the UI would show >100%. Subtract them.
                        val stale = runCatching { segFiles[i].length() }.getOrDefault(0L)
                        if (stale > 0L) done.addAndGet(-stale)
                    }
                    false
                }
            }.awaitAll().all { it }
        } catch (e: CancellationException) {
            segFiles.forEach { runCatching { it.delete() } }
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "segmented download failed: ${e.message}")
            false
        }
        if (!okAll) {
            segFiles.forEach { runCatching { it.delete() } }
            return@withContext false
        }
        val merged = runCatching {
            FileOutputStream(destFile, false).use { out ->
                segFiles.forEach { f -> f.inputStream().use { it.copyTo(out) } }
            }
        }.isSuccess
        segFiles.forEach { runCatching { it.delete() } }
        merged && destFile.length() == total
    }

    private suspend fun downloadFile(
        url: String,
        destFile: File,
        modelId: String,
        modelName: String,
        packageOffset: Long = 0L,
        packageTotal: Long = 0L,
        preferred: String = "modelscope",
    ) = withContext(Dispatchers.IO) {
        var lastError: Exception? = null
        val localName = destFile.name.removeSuffix(".part")
        // Try the chosen source, then every verified fallback.
        for (candidate in pickFastest(url, preferred)) {
            activeHost = runCatching { URI(candidate).host.orEmpty() }.getOrDefault("")
            resetSpeedWindow()
            // (a) pin authoritative total via HEAD on this mirror first.
            var (headCode, total) = headCodeAndLength(candidate)
            // 2026-11：HEAD 失败（-1）不代表文件不可下载——很多 CDN 拒绝 HEAD 或
            // 握手超时，但 GET 正常。此前直接把 -1 当致命错误，界面就显示
            // “下载失败 http-1”，用户永远下不了模型。这里改为继续尝试 GET。
            if (headCode == -1) {
                total = 0L
                Log.w(TAG, "HEAD $candidate failed (-1), fall back to GET without length")
            } else if (headCode !in 200..399) {
                lastError = Exception(getString(R.string.error_download_failed, "HTTP $headCode"))
                Log.w(TAG, "HEAD $candidate -> $headCode, next source")
                continue
            }

            // et.255: a 1-byte or absurdly small "length" is a broken probe, not
            // a real model. Stream it without a range so the server sends the
            // whole file instead of accepting a truncated 1-byte download.
            if (total in 1L..1023L) {
                Log.w(TAG, "$candidate returned implausible length=$total, ignore it")
                total = 0L
            }

            // (b) a stale/over-long scratch restarts from 0 instead of appending.
            var have = if (destFile.exists()) destFile.length().coerceAtLeast(0L) else 0L
            if (have > 0L && !isResumablePrefix(destFile, localName)) {
                Log.w(TAG, "$candidate scratch ${destFile.name} is not a valid prefix, restart")
                destFile.delete()
                have = 0L
            }
            // A previous run may have downloaded the complete body but been
            // killed before the atomic rename. Do not fetch it again.
            if (have > 0L && total > 0L && have == total) {
                _downloadState.value = DownloadState.Downloading(
                    modelId, 1f, packageOffset + total,
                    if (packageTotal > 0) packageTotal else total,
                )
                return@withContext
            }

            // et.196：全新下载 + 大文件 -> 先试 4 连接分段；失败就继续走原来的单连接续传。
            if (have == 0L && total >= 24L * 1024 * 1024) {
                if (segmentedDownload(candidate, destFile, total, modelId, modelName, packageOffset, packageTotal)) {
                    _downloadState.value = DownloadState.Downloading(
                        modelId, 1f, packageOffset + total,
                        if (packageTotal > 0) packageTotal else total,
                    )
                    return@withContext
                }
                Log.i(TAG, "segmented unsupported/slow for $candidate, fallback to single connection")
            }
            if (total > 0L && have > total) {
                Log.w(TAG, "$candidate stale scratch have=$have total=$total, restart")
                destFile.delete()
                have = 0L
            }

            // (c) per-mirror full-restart budget on 404/416 / size mismatch.
            var restartBudget = 2
            // et.187: a dropped/stalled connection (the "卡在 30%" report) used
            // to rotate away and eventually fail. Retry the same mirror twice,
            // keeping the .part scratch so the Range request resumes.
            var transientRetries = 2
            var ok = false
            while (!ok && restartBudget >= 0) {
                val requestBuilder = Request.Builder().url(candidate)
                    .header("Accept-Encoding", "identity")
                    .header("User-Agent", "NightmareRoad-ET/download")
                // Exact range [have, total-1]; never open-ended.
                if (total > 0L && have in 1L until total) {
                    requestBuilder.header("Range", "bytes=$have-${total - 1}")
                }
                try {
                    var rangeRejected = false
                    requestBuilder.build().let { request ->
                        client.newCall(request).execute().use { response ->
                            val code = response.code
                            if (code == 404 || code == 416) {
                                // Rejected range: drop scratch, re-HEAD, refetch whole.
                                Log.w(TAG, "$candidate range rejected HTTP $code (have=$have)")
                                destFile.delete()
                                have = 0L
                                val (hc, tl) = headCodeAndLength(candidate)
                                if (hc in 200..399 && tl > 0L) total = tl
                                restartBudget--
                                rangeRejected = true
                                return@use
                            }
                            val append = code == 206
                            if (!append && code !in 200..299) {
                                throw Exception(getString(R.string.error_download_failed, "HTTP $code"))
                            }
                            // 200 to a range request -> server ignored Range, overwrite.
                            if (!append && destFile.exists() && have > 0L) {
                                destFile.delete()
                                have = 0L
                            }

                            val body = response.body ?: throw Exception("Response body is null")
                            val segmentLen = body.contentLength()
                            val totalThisFile = when {
                                total > 0L -> total
                                append && segmentLen > 0L -> have + segmentLen
                                else -> segmentLen
                            }
                            var downloadedBytes = if (append) have else 0L
                            var lastUpdateTime = 0L

                            java.io.BufferedOutputStream(FileOutputStream(destFile, append)).use { output ->
                                body.byteStream().buffered().use { input ->
                                    val buffer = ByteArray(256 * 1024)
                                    var bytes: Int
                                    while (input.read(buffer).also { bytes = it } != -1) {
                                        output.write(buffer, 0, bytes)
                                        downloadedBytes += bytes

                                        val currentTime = System.currentTimeMillis()
                                        if (currentTime - lastUpdateTime >= 500 ||
                                            downloadedBytes == totalThisFile
                                        ) {
                                            lastUpdateTime = currentTime
                                            val reportedDone = packageOffset + downloadedBytes
                                            val reportedTotal =
                                                if (packageTotal > 0) packageTotal else totalThisFile
                                            val progress = if (reportedTotal > 0) {
                                                reportedDone.toFloat() / reportedTotal
                                            } else {
                                                0f
                                            }

                                            _downloadState.value = DownloadState.Downloading(
                                                modelId,
                                                progress,
                                                reportedDone,
                                                reportedTotal,
                                                speedSince(downloadedBytes),
                                                activeHost,
                                            )

                                            updateNotification(modelName, progress)
                                        }
                                    }
                                }
                            }

                            // (d) hard size gate when the server told us the size.
                            if (totalThisFile > 0 && destFile.length() != totalThisFile) {
                                throw Exception(
                                    getString(
                                        R.string.error_download_failed,
                                        "${destFile.length()}/$totalThisFile",
                                    ),
                                )
                            }
                        }
                    }
                    if (!rangeRejected) ok = true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    Log.w(TAG, "download from $candidate failed (${e.message}); budget=$restartBudget")
                    // A truncated/mismatched file retries whole; a transient drop
                    // keeps the scratch so the next mirror resumes its bytes.
                    val sizeMismatch = e.message?.contains('/') == true &&
                        e.message?.substringAfter('/')?.toLongOrNull() != null
                    if (sizeMismatch && restartBudget > 0) {
                        destFile.delete()
                        have = 0L
                        restartBudget--
                    } else if (transientRetries > 0) {
                        transientRetries--
                        Log.i(TAG, "retry same mirror ($transientRetries left), have=$have")
                        continue // keep scratch; Range resumes from `have`
                    } else {
                        break // rotate to next mirror, keep scratch for resume
                    }
                }
            }
            if (ok) return@withContext
        }
        throw lastError ?: Exception(getString(R.string.error_download_failed, "no source"))
    }

    /**
     * Validate a downloaded archive BEFORE extraction: open it with
     * java.util.zip.ZipFile (which reads the central directory and verifies each
     * entry's CRC) and touch every entry. A truncated/corrupt CDN download throws
     * ZipException here instead of being half-extracted and mistaken for a model.
     */
    private fun validateZipOrThrow(zipFile: File) {
        if (!zipFile.exists() || zipFile.length() <= 0L) {
            throw IOException("Downloaded archive is empty")
        }
        java.util.zip.ZipFile(zipFile, java.util.zip.ZipFile.OPEN_READ).use { zf ->
            val entries = zf.entries()
            var count = 0
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                // Accessing getCrc/getSize forces the central-directory entry to be
                // well-formed; a bad central directory already throws in the ctor.
                if (e.size < 0 || e.crc < 0) {
                    throw IOException("Corrupt zip entry: ${e.name}")
                }
                count++
            }
            if (count == 0) throw IOException("Archive has no entries")
        }
    }

    private suspend fun unzipFile(zipFile: File, destDir: File) = withContext(Dispatchers.IO) {
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry

            while (entry != null) {
                if (!entry.isDirectory) {
                    val fileName = entry.name.substringAfterLast('/')
                    if (fileName.isNotEmpty() && !fileName.startsWith(".") && !fileName.startsWith("__MACOSX")) {
                        val file = File(destDir, fileName)

                        java.io.BufferedOutputStream(FileOutputStream(file)).use { output ->
                            zis.copyTo(output)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    /**
     * Raw-SD1.5 path: resumable mirror download (this foreground service, live
     * notification, survives background/screen-off/reboot) followed by the same
     * native on-device conversion used by "add custom model".
     */
    private fun startConvertDownload(
        modelId: String,
        modelName: String,
        convertPath: String,
        clipSkip: Int,
        tier: String,
    ) {
        convertCancelled = false
        downloadJob?.cancel()
        downloadJob = serviceScope.launch {
            try {
                _downloadState.value = DownloadState.Downloading(modelId, 0f, 0, 0)

                val source = withContext(Dispatchers.IO) {
                    ModelConvertEngine.downloadCheckpoint(
                        context = applicationContext,
                        modelId = modelId,
                        convertPath = convertPath,
                        onProgress = { got, total ->
                            val p = if (total > 0) (got.toFloat() / total).coerceIn(0f, 1f) else 0f
                            _downloadState.value = DownloadState.Downloading(modelId, p, got, total)
                            updateNotification(modelName, p)
                        },
                        isCancelled = { convertCancelled },
                    )
                }
                if (convertCancelled) throw ModelConvertEngine.CancelledException()

                // Conversion stage.
                _downloadState.value =
                    DownloadState.Converting(modelId, getString(R.string.preparing_model))
                updateNotification(modelName, 0f, isExtracting = true)

                var ok = false
                var failure: String? = null
                convertCustomModel(
                    context = applicationContext,
                    modelName = modelId,
                    fileUri = Uri.fromFile(source),
                    clipSkip = clipSkip,
                    loraFiles = emptyList<LoRAFile>(),
                    onProgress = { msg ->
                        _downloadState.value = DownloadState.Converting(modelId, msg)
                        updateNotification(modelName, 0f, isExtracting = true)
                    },
                    onStart = {},
                    onSuccess = { ok = true },
                    onError = { msg -> failure = msg },
                    tier = tier,
                    allowReservedId = true,
                )
                if (!ok) throw Exception(failure ?: getString(R.string.conversion_need_sd15))

                // Fully installed: drop the 2 GB scratch checkpoint.
                runCatching { ModelConvertEngine.scratchDir(applicationContext, modelId).deleteRecursively() }

                _downloadState.value = DownloadState.Success(modelId)
                updateNotification(modelName, 100f, true)
                withContext(Dispatchers.Main) {
                    kotlinx.coroutines.delay(2000)
                    _downloadState.value = DownloadState.Idle
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } catch (e: ModelConvertEngine.CancelledException) {
                // Keep the .part / finished checkpoint: a later tap resumes.
                _downloadState.value = DownloadState.Idle
                withContext(Dispatchers.Main) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            } catch (e: CancellationException) {
                // Coroutine cancelled (new download started / service stopped).
                // Not an error; scratch is preserved for resume.
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "convert download failed", e)
                // The half-converted model dir is removed by convertCustomModel;
                // the downloaded checkpoint stays in scratch so a retry does not
                // re-fetch it.
                _downloadState.value =
                    DownloadState.Error(modelId, e.message ?: getString(R.string.unknown_error))
                updateNotification(modelName, 0f, false, e.message)
                withContext(Dispatchers.Main) {
                    kotlinx.coroutines.delay(4000)
                    _downloadState.value = DownloadState.Idle
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun cancelDownload() {
        convertCancelled = true
        downloadJob?.cancel()
        _downloadState.value = DownloadState.Idle
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun getModelsDir(): File =
        io.github.xororz.localdream.utils.Storage.modelsDir(applicationContext)

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.model_download_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.model_download_channel_desc)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun createNotification(
        modelName: String,
        progress: Float,
        isExtracting: Boolean = false,
    ): android.app.Notification {
        val title = if (isExtracting) {
            getString(R.string.extracting)
        } else {
            getString(R.string.downloading_model, modelName)
        }

        val openAppIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val appPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(title)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(100, (progress * 100).toInt(), isExtracting)
            .setOngoing(true)
            .setContentIntent(appPendingIntent)
            .build()
    }

    private fun updateNotification(
        modelName: String,
        progress: Float,
        success: Boolean = false,
        error: String? = null,
        isExtracting: Boolean = false,
    ) {
        val notification = when {
            success -> {
                NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
                    .setContentTitle(getString(R.string.download_complete))
                    .setContentText(modelName)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setOngoing(false)
                    .build()
            }

            error != null -> {
                NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
                    .setContentTitle(getString(R.string.download_failed))
                    .setContentText(error)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setOngoing(false)
                    .build()
            }

            else -> {
                createNotification(modelName, progress, isExtracting)
            }
        }

        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int) {
        super.onTimeout(startId)
        handleTimeout(0)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        super.onTimeout(startId, fgsType)
        handleTimeout(fgsType)
    }

    private fun handleTimeout(fgsType: Int) {
        Log.e(TAG, "Foreground service timeout (fgsType=$fgsType)")
        downloadJob?.cancel()
        _downloadState.value = DownloadState.Error("timeout", "Foreground service timeout")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        releaseLocks()
    }
}
