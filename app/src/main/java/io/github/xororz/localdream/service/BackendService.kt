package io.github.xororz.localdream.service

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import io.github.xororz.localdream.BuildConfig
import io.github.xororz.localdream.R
import io.github.xororz.localdream.data.DitEngine
import io.github.xororz.localdream.data.DitResolution
import io.github.xororz.localdream.data.Model
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class BackendService : Service() {
    @Volatile
    private var process: Process? = null

    // Set true around an intentional teardown (and reset just before a new
    // start) so the monitor thread doesn't surface the resulting process exit
    // as a backend Error. backendState is a process-wide StateFlow shared
    // across Service instances, so a stale Error would otherwise be read by
    // the next model's health check and shown as "backend start failed".
    @Volatile
    private var stopping = false

    // Desired-state reconciliation. `desired` is the config the screen wants
    // running (null = nothing); `serving` is what the live process was actually
    // started for. Both are touched only on the single backend thread via
    // reconcile(), so no extra locking is needed. idleStopJob is the pending
    // grace-period teardown scheduled by a stop request.
    private var desired: BackendConfig? = null
    private var serving: BackendConfig? = null
    private var idleStopJob: Job? = null
    private lateinit var runtimeDir: File

    @Volatile
    private var runtimeDirReady = false

    // et.33: QNN NPU 库是否真正就绪（设备支持且资产复制成功）。
    // 复制失败时为 false，sd15npu 会因此回退到 CPU/GPU，绝不致命崩溃。
    @Volatile
    private var qnnLibsReady = false

    // All backend process management (asset copies, exec, destroy/waitFor)
    // runs on this single thread: jobs stay ordered relative to each other
    // and the main thread never blocks on waitFor() or large file copies.
    private val backendDispatcher =
        Executors.newSingleThreadExecutor { r -> Thread(r, "backend-control") }
            .asCoroutineDispatcher()
    private val serviceScope = CoroutineScope(SupervisorJob() + backendDispatcher)

    companion object {
        private const val TAG = "BackendService"
        private const val EXECUTABLE_NAME = "libstable_diffusion_core.so"
        // et.181/et.280: Nightmare fork backend (same HTTP protocol, extra QNN/DiT
        // pipelines), compiled from AbrahamPaulJ/nightmare-mobile latest backend
        // source. Only packaged for arm64-v8a; 32-bit/x86 fall back to the
        // built-in core below.
        private const val NIGHTMARE_EXECUTABLE_NAME = "libstable_diffusion_core_nm.so"
        const val PREF_NIGHTMARE_ENGINE = "generation_engine_nightmare"
        const val RUNTIME_DIR = "runtime_libs"
        // et.280: Nightmare's backend is built against QAIRT 2.49 headers and
        // runs with the all-in-one QAIRT 2.51 runtime; 2.51 skels match the ABI
        // 111 DiT engine. Bumping the stamp wipes the old 2.50 runtime once.
        private const val RUNTIME_VERSION = "qnn_2_51_0_260929_dit_abi111_arch3"
        // Legacy DiT skels (v79/v81) for the old ABI 5 engine kept in
        // nativeLibraryDir for our local Anima-DiT (animadit) pipeline.
        private const val LEGACY_SKELS_DIR = "dit_legacy_skels"
        private const val RUNTIME_VERSION_FILE = ".runtime_version"
        private const val NOTIFICATION_ID = 2
        private const val CHANNEL_ID = "backend_service_channel"

        // Grace window before a stop request actually tears the backend down.
        // A re-entry within this window (same or different model) cancels the
        // teardown and reconciles in-place, so quick back-then-reopen reuses
        // the live process and model switches stay on one Service instance
        // (single-threaded, no cross-instance start/stop race). Affects only
        // reuse/latency, never correctness: a slower re-entry just starts fresh.
        private const val IDLE_GRACE_MS = 1500L

        const val ACTION_STOP = "io.github.xororz.localdream.STOP_GENERATION"
        const val ACTION_RESTART = "io.github.xororz.localdream.RESTART_BACKEND"

        // et.53: generation-in-flight guard. While BackgroundGenerationService has a
        // /generate request to the live engine, NO thread may close the engine stdout
        // pipe or destroy/kill the process. Real log evidence (Adreno 830 NPU):
        // "Req Rcvd ... S:8 ..." then "monitor error: read interrupted by close() on
        // another thread" then "engine exited code=143" 6-20s after start — the App
        // itself SIGTERM'd the healthy engine. Any stop/restart requested during
        // generation is deferred until generation ends.
        @Volatile
        var generating = false
            private set
        @Volatile
        private var stopDeferred = false
        @Volatile
        private var instance: BackendService? = null

        fun notifyGenerationStarted() { generating = true; stopDeferred = false }

        // Called by BackgroundGenerationService when the /generate request completes
        // (success / error / cancel). Releases the guard and flushes any teardown
        // that was blocked mid-generation.
        fun notifyGenerationEnded() {
            generating = false
            val svc = instance
            if (stopDeferred) {
                stopDeferred = false
                if (svc != null) {
                    svc.serviceScope.launch {
                        if (svc.desired == null) svc.stopBackend()
                    }
                }
            }
        }

        // Brings the service up as a foreground service without touching any
        // backend process. Sent when host mode starts (while the app is still
        // in the foreground) so later remote /select commands are plain
        // startService() deliveries to an already-foreground service instead
        // of new-FGS starts, which Android 12+ blocks from the background.
        const val ACTION_STANDBY = "io.github.xororz.localdream.STANDBY_BACKEND"

        // Pseudo backend type: native process in --upscaler_mode (no model
        // dir). Used by host mode so a controller's standalone upscale page
        // can run on this device's NPU.
        const val BACKEND_TYPE_UPSCALER = "upscaler"

        // --type values served by the Nightmare DiT engine (ABI 111).
        // "animadit" is intentionally absent: Nightmare's current DiT engine has
        // no Anima kind, so our local Anima-DiT pipeline stays on the built-in
        // ABI 5 core + engine and keeps working instead of failing launch.
        fun isDitBackend(backendType: String): Boolean = backendType == "zimage" ||
            backendType == "klein" || backendType == "qwen21" ||
            backendType == "animadit"

        fun isNightmareDitBackend(backendType: String): Boolean = backendType == "zimage" ||
            backendType == "klein" || backendType == "qwen21"

        // One reused dir, stamped with the SDK it holds. Per-file copying only
        // refreshes libs whose size changed, so an SDK bump would otherwise
        // leave same-size stale libs and libs the new SDK dropped behind;
        // wiping on a stamp mismatch keeps the dir exactly one version's worth.
        fun prepareRuntimeDirRoot(filesDir: File): File {
            val runtimeDir = File(filesDir, RUNTIME_DIR)
            val stamp = File(runtimeDir, RUNTIME_VERSION_FILE)
            if (runtimeDir.exists() &&
                runCatching { stamp.readText() }.getOrNull() != RUNTIME_VERSION
            ) {
                Log.i(TAG, "Runtime dir holds another SDK version, wiping")
                runtimeDir.deleteRecursively()
            }
            if (!runtimeDir.exists()) runtimeDir.mkdirs()
            runCatching { stamp.writeText(RUNTIME_VERSION) }
                .onFailure { Log.w(TAG, "Write runtime version stamp failed", it) }
            return runtimeDir
        }

        private object StateHolder {
            val _backendState = MutableStateFlow<BackendState>(BackendState.Idle)

            // modelId the live process is serving (null when none). Process-wide
            // so a screen can tell whether 8081 is already serving *its* model
            // vs. a previous model still alive in the stop grace window.
            val _servingModelId = MutableStateFlow<String?>(null)

            // Resolution the live process was started for. Reported through
            // host mode's /status so a controller only declares Ready once the
            // backend matches its full config, not just the model id.
            val _servingResolution = MutableStateFlow<Pair<Int, Int>?>(null)
        }

        val backendState: StateFlow<BackendState> = StateHolder._backendState

        val servingModelId: StateFlow<String?> = StateHolder._servingModelId

        val servingResolution: StateFlow<Pair<Int, Int>?> = StateHolder._servingResolution

        private fun updateState(state: BackendState) {
            StateHolder._backendState.value = state
        }

        private fun updateServing(config: BackendConfig?) {
            StateHolder._servingModelId.value = config?.modelId
            StateHolder._servingResolution.value = config?.let { Pair(it.width, it.height) }
        }
    }

    sealed class BackendState {
        object Idle : BackendState()
        object Starting : BackendState()
        object Running : BackendState()

        // modelId is the model this failure pertains to, or null for a failure
        // that affects any model (e.g. runtime preparation). Lets a screen
        // ignore an error left over from a *different* model's process (a crash
        // in the stop grace window) instead of mistaking it for its own.
        data class Error(val message: String, val modelId: String? = null) : BackendState()
    }

    // What a backend process is (or should be) running for. Equality drives
    // reconcile()'s "already serving this exact config" decision. listenOnAll
    // is part of the config on purpose: entering/exiting host mode changes the
    // required bind address, and reusing a live process across that boundary
    // would either leave the port unreachable for the controller or leave it
    // exposed after host mode ends.
    private data class BackendConfig(
        val modelId: String,
        val backendType: String,
        val width: Int,
        val height: Int,
        val listenOnAll: Boolean,
        val safetyChecker: Boolean = true,
    )

    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        // et.28: the engine holds a native child process; keep CPU/WiFi alive
        // for the whole engine lifetime so screen-off does not stall inference.
        runCatching {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "ldet:backend").apply {
                setReferenceCounted(false); acquire()
            }
            val wm = getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager
            wifiLock = wm.createWifiLock(
                android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ldet:backend",
            ).apply { setReferenceCounted(false); acquire() }
        }
        serviceScope.launch { prepareRuntimeDir() }
    }

    override fun onBind(intent: Intent): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "service command: ${intent?.action}")
        try {
            startForeground(
                NOTIFICATION_ID,
                createNotification(this.getString(R.string.backend_notify)),
            )
        } catch (e: Exception) {
            // Android 12+ can reject foreground promotion when the command
            // arrived with the app in the background (e.g. the service was
            // reclaimed and re-created by a remote host-mode command).
            // Continue as a background service rather than crash: the backend
            // process still works, the system may just reclaim it sooner.
            Log.w(TAG, "startForeground rejected: ${e.message}")
        }

        // Commands only declare intent; the single backend thread converges the
        // actual process to it via reconcile(). This keeps every start/stop
        // ordered and race-free regardless of how fast the screen comes and goes.
        when (intent?.action) {
            ACTION_STOP -> serviceScope.launch { requestStop(startId) }

            // Foreground promotion only; no backend change.
            ACTION_STANDBY -> {}

            else -> {
                val forceRestart = intent?.action == ACTION_RESTART
                val config = parseConfig(intent)
                serviceScope.launch { requestStart(config, forceRestart) }
            }
        }

        return START_NOT_STICKY
    }

    private fun parseConfig(intent: Intent?): BackendConfig? {
        val modelId = intent?.getStringExtra("modelId") ?: return null
        // Backend type is decided by the caller (it already has the Model);
        // re-deriving it here would require a full model-directory scan.
        val backendType = intent.getStringExtra("backendType") ?: return null
        val requestedWidth = intent.getIntExtra("width", 512)
        val requestedHeight = intent.getIntExtra("height", 512)
        val width = if (isDitBackend(backendType)) DitResolution.snap(requestedWidth) else requestedWidth
        val height = if (isDitBackend(backendType)) DitResolution.snap(requestedHeight) else requestedHeight
        if (width != requestedWidth || height != requestedHeight) {
            Log.w(
                TAG,
                "unsupported DiT resolution ${requestedWidth}x$requestedHeight; using ${width}x$height",
            )
        }
        // Host mode is read from RemoteHostService's in-process state, not a
        // persisted flag: a crash can never leave a stale "expose the port"
        // bit behind, and a config-equality check below forces a restart when
        // the bind address requirement changes.
        val listenOnAll = getSharedPreferences("app_prefs", MODE_PRIVATE)
            .getBoolean("listen_on_all_addresses", false) ||
            RemoteHostService.isRunning.value
        val safetyChecker = getSharedPreferences("app_prefs", MODE_PRIVATE)
            .getBoolean("content_restricted", true)
        return BackendConfig(modelId, backendType, width, height, listenOnAll, safetyChecker)
    }

    // Declares the desired backend and converges to it. Cancels any pending
    // idle teardown first so a quick re-entry keeps the live process.
    private fun requestStart(config: BackendConfig?, forceRestart: Boolean) {
        if (config == null) {
            updateState(BackendState.Error("Model not found"))
            return
        }
        idleStopJob?.cancel()
        idleStopJob = null
        desired = config
        reconcile(forceRestart)
    }

    // Declares that nothing should run, but only tears down after a grace
    // window. A re-entry within the window cancels this job and reconciles in
    // place; otherwise the process is stopped and the Service stops itself.
    private fun requestStop(startId: Int) {
        desired = null
        idleStopJob?.cancel()
        idleStopJob = serviceScope.launch {
            delay(IDLE_GRACE_MS)
            // et.44: never tear down the resident engine while the LAN "API
            // connection" service (LanImageService) is live — external chat clients
            // depend on it. It stops the backend explicitly when the user stops it.
            if (io.github.xororz.localdream.service.LanImageService.isRunning.value) {
                Log.i(TAG, "idle stop skipped: LanImageService active")
                return@launch
            }
            // A re-entry during the delay normally cancels us. The startId guard
            // closes the remaining edge where a new command's onStartCommand
            // raced in just as the grace fired: stopSelfResult() refuses to stop
            // when a newer start exists, leaving the (re)started service alive
            // with its foreground notification intact.
            if (desired == null) {
                stopBackend()
                // While host mode is active the service must survive with its
                // foreground status: remote /select commands arrive over the
                // network with no visible activity, and Android 12+ blocks
                // promoting a freshly started service to the foreground from
                // that state. Keeping this one alive makes those commands
                // plain startService() deliveries to a live FGS.
                if (!RemoteHostService.isRunning.value && stopSelfResult(startId)) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
            }
        }
    }

    // Converges the actual process to `desired`. Runs only on the single
    // backend thread, so reading current state and any start/stop are atomic
    // with respect to other commands.
    private fun reconcile(forceRestart: Boolean) {
        val want = desired ?: return
        // prepareRuntimeDir runs earlier on this same thread and publishes its
        // own error on failure; if it didn't finish ready, leave that state.
        if (!runtimeDirReady) {
            return
        }
        val alreadyServing = process?.isAlive == true && serving == want
        if (alreadyServing && !forceRestart) {
            Log.i(TAG, "backend already serving ${want.modelId} ${want.width}x${want.height}")
            updateServing(want)
            updateState(BackendState.Running)
            return
        }
        // et.54: protection starts at ENGINE STARTUP (model/QNN loading), not only
        // after the HTTP /generate request. Spawning the process + QNN VAE/UNET init
        // can take 10-12s and previously had NO guard, so an onTrimMemory / idle teardown
        // could close the pipe mid-load ("加载中" then a 10% failure). Mark in-flight
        // now; the guard is cleared when the generation finishes (BackgroundGenerationService
        // finally) or on a real stop.
        notifyGenerationStarted()
        stopBackend()
        // et.60: after a bad_alloc / resolution downgrade the old QNN process must be
        // fully gone before we exec a fresh one. QNN graphs do NOT support hot resize
        // ("model buffer has been released, can't resize session"); racing a new exec
        // while the old pipe/HTP pool is still tearing down produced SIGSEGV(139).
        runCatching { Thread.sleep(500) }
        if (startBackend(want)) {
            serving = want
            updateServing(want)
            updateState(BackendState.Running)
        } else {
            serving = null
            updateServing(null)
            // et.48: never a generic English/OOM string. The real reason (missing weight
            // files, pre-flight failure, or native crash) is already surfaced by the
            // start-backend / monitor error state; if none was set, report plainly.
            val current = backendState.value
            val msg = (current as? BackendState.Error)?.message?.takeIf { it.isNotBlank() }
                ?: "引擎启动失败（请查看日志末行真因）"
            updateState(BackendState.Error(msg, want.modelId))
        }
    }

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
        updateState(BackendState.Error("Service timeout", servingModelId.value))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        serviceScope.launch {
            desired = null
            idleStopJob?.cancel()
            try {
                stopBackend()
            } catch (e: Exception) {
                Log.e(TAG, "stopBackend on timeout failed", e)
            }
        }
    }

    private fun createNotificationChannel() {
        val name = "Backend Service"
        val descriptionText = "Backend service for image generation"
        val importance = NotificationManager.IMPORTANCE_LOW
        val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
            description = descriptionText
        }
        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.createNotificationChannel(channel)
    }

    private fun createNotification(contentText: String): Notification {
        val openAppIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(this.getString(R.string.backend_notify_title))
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun prepareRuntimeDir() {
        try {
            runtimeDir = prepareRuntimeDirRoot(filesDir)

            // et.33: QNN 是“可选加速器”，它的资源准备永远不能阻断 CPU/GPU 出图。
            // 分别对 QNN 与 DiT 库做独立、尽力而为的复制；任何 IO 失败（磁盘满、
            // 资源缺失、单文件损坏）都只记录日志并把对应加速标记置为不可用，
            // 随后正常完成运行目录准备，由 sd15cpu / GPU 出图。
            prepareQnnLibrariesBestEffort(runtimeDir)
            prepareDitLibrariesBestEffort(runtimeDir)
            // et.281: et.280 的 MNN 未编译 Vulkan 后端，之前把 OpenCL 失败
            // 后的 gpu_backend 写成 vulkan 实际上是无效的，部分设备会一路
            // 被判成 gpu_unstable。新版真实编入 Vulkan，升级后一次性清掉旧
            // 降级标记，让这些机器重新尝试 GPU（失败仍会自动回 CPU）。
            runCatching {
                val sp = getSharedPreferences("app_prefs", MODE_PRIVATE)
                if (sp.getInt("gpu_engine_generation", 0) < 281) {
                    sp.edit()
                        .putBoolean("gpu_unstable", false)
                        .putBoolean("opencl_unstable", false)
                        .remove("gpu_backend")
                        .putInt("gpu_engine_generation", 281)
                        .apply()
                    Log.i(TAG, "Reset legacy GPU fallback state for et.281 (Vulkan backend enabled)")
                }
            }
            // et.280: old ABI 5 skels for the built-in animadit fallback live in
            // their own directory so the new ABI 111 skels cannot be loaded by
            // the old engine (the FastRPC reply formats differ).
            if (Build.SUPPORTED_ABIS?.any { it == "arm64-v8a" } == true &&
                DitEngine.isAnimaSupportedDevice()
            ) {
                copyAssetFilesBestEffort("ditlibs_legacy", File(filesDir, LEGACY_SKELS_DIR))
            }

            // et.258: 不再复制/启用 safety_checker.mnn。filter 变体以前会无条件
            // 把该模型传给后端，导致用户没开内容限制也被 NSFW 检查；审核只能
            // 由软件内的内容限制开关决定，默认关闭。

            runtimeDir.setReadable(true, true)
            runtimeDir.setExecutable(true, true)
            runtimeDirReady = true

            Log.i(TAG, "Runtime directory prepared: ${runtimeDir.absolutePath}")
            Log.i(TAG, "Runtime files: ${runtimeDir.list()?.joinToString()}")
        } catch (e: Exception) {
            Log.e(TAG, "Prepare runtime dir failed", e)
            updateState(BackendState.Error("Prepare runtime dir failed: ${e.message}"))
        }
    }

    /**
     * et.33: 尽力复制高通 QNN Hexagon 库。只有 arm64 + 骁龙 SM8450 及以上才尝试；
     * 任何 IO/磁盘异常都只记录日志并令 [qnnLibsReady]=false，绝不抛出致命错误，
     * 调用方随后正常用 CPU/GPU 出图。
     */
    private fun prepareQnnLibrariesBestEffort(runtimeDir: File) {
        qnnLibsReady = false
        if (!io.github.xororz.localdream.utils.DeviceCapabilities.hasQnnNpu()) {
            Log.i(TAG, "QNN libraries skipped: device is not arm64 Qualcomm Snapdragon >= SM8450")
            runCatching {
                io.github.xororz.localdream.cloud.LogHub.log(
                    io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                    "QNN NPU not supported on this device; using CPU/GPU",
                )
            }
            return
        }
        val qnnAssets = try { assets.list("qnnlibs")?.toList() } catch (e: Exception) {
            Log.w(TAG, "QNN assets missing in APK; falling back to CPU/GPU", e); null
        }
        if (qnnAssets.isNullOrEmpty()) {
            Log.w(TAG, "QNN assets empty; will use CPU/GPU")
            return
        }
        // et.281: Nightmare 官方 QnnPack 只部署共享 pair + 本机 HTP 架构的
        // so/skel/stub 三件套（别家架构的 Skel/Stub 在部分芯片上会导致
        // NPU 初始化直接失败）。这里按同一张 SOC_TO_ARCH 表挑文件；未知
        // 芯片仍部署全部 23 个，让 QNN 运行时自行按硬件分派。
        val arch = io.github.xororz.localdream.utils.DeviceCapabilities.qnnHtpArch()
        val archNames = if (arch != null) listOf(
            "libQnnHtpV$arch.so",
            "libQnnHtpV${arch}Skel.so",
            "libQnnHtpV${arch}Stub.so",
        ) else emptyList()
        val sharedNames = listOf("libQnnHtp.so", "libQnnSystem.so")
        val wanted: List<String> = if (archNames.isNotEmpty() &&
            archNames.all { it in qnnAssets } && sharedNames.all { it in qnnAssets }
        ) {
            sharedNames + archNames
        } else {
            qnnAssets
        }
        Log.i(TAG, "QNN staging: arch=${arch ?: "unknown(all)"} files=${wanted.size}/${qnnAssets.size}: ${wanted.joinToString()}")
        var copied = 0
        try {
            // 清掉运行目录里上一版本/旧 SDK 或非本机架构的 QNN 分派库，
            // 只保留本次要部署的文件。DiT skels 由下一步统一复制。
            val keep = wanted.toSet()
            val archFileRegex = Regex("libQnnHtpV\\d+(?:Skel|Stub)?\\.so")
            runtimeDir.listFiles()?.forEach { f ->
                if (f.isFile && archFileRegex.matches(f.name) && f.name !in keep) {
                    f.delete()
                    Log.i(TAG, "QNN staging removed stale ${f.name}")
                }
            }
            val apkUpdateTime = runCatching {
                packageManager.getPackageInfo(packageName, 0).lastUpdateTime
            }.getOrDefault(0L)
            wanted.forEach { fileName ->
                val targetLib = File(runtimeDir, fileName)
                // et.281: 不再依赖 AssetInputStream.available()（压缩资产上不可靠，
                // 曾导致每次启动都重抄全部库）。APK 更新后 lastUpdateTime 会变；
                // 先写 .part 再原子改名，避免残留半截 .so 被 dlopen 后 SIGSEGV。
                val needsCopy = !targetLib.isFile || targetLib.length() <= 0L ||
                    targetLib.lastModified() < apkUpdateTime
                if (needsCopy) {
                    val part = File(runtimeDir, "$fileName.part")
                    part.delete()
                    assets.open("qnnlibs/$fileName").use { input ->
                        part.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (targetLib.exists()) targetLib.delete()
                    if (!part.renameTo(targetLib)) {
                        part.delete()
                        throw java.io.IOException("cannot rename $fileName.part -> $fileName")
                    }
                    targetLib.setLastModified(System.currentTimeMillis())
                }
                targetLib.setReadable(true, true)
                targetLib.setExecutable(true, true)
                if (targetLib.isFile && targetLib.length() > 0L) {
                    copied++
                }
            }
        } catch (e: Exception) {
            // 磁盘满 / IO 中断 / 单文件损坏：不阻断，回退 CPU/GPU。
            Log.e(TAG, "QNN copy failed ($copied/${wanted.size}); using CPU/GPU", e)
            runCatching {
                io.github.xororz.localdream.cloud.LogHub.log(
                    io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                    "NPU 加速库准备失败，已自动改用 CPU/GPU（可清理存储空间后重试）",
                )
            }
            return
        }
        if (copied == wanted.size) {
            qnnLibsReady = true
            Log.i(TAG, "QNN libraries prepared (arch=${arch ?: "all"}, $copied files)")
        } else {
            Log.w(TAG, "QNN incomplete ($copied/${wanted.size}); using CPU/GPU")
        }
    }

    /**
     * et.280: 复制 Nightmare ABI 111 DiT 引擎与配套的 v69~v85 Hexagon skel。
     * 两者一起放在 runtimeDir，Nightmare 后端用 --lib_dir runtimeDir 同时找到
     * libdit_engine.so 与 libQnnHtp.so，不再传旧版的 --qnn_lib_dir（新后端不认）。
     */
    private fun prepareDitLibrariesBestEffort(runtimeDir: File) {
        if (!Build.SUPPORTED_ABIS.contains("arm64-v8a")) return
        if (!DitEngine.isSupportedDevice()) return
        copyAssetFilesBestEffort("ditengine", runtimeDir)
        copyAssetFilesBestEffort("ditlibs", runtimeDir)
    }

    private fun copyAssetFilesBestEffort(assetDirName: String, targetDir: File) {
        try {
            val names = assets.list(assetDirName).orEmpty()
            if (names.isEmpty()) {
                Log.w(TAG, "Asset dir missing/empty: $assetDirName")
                return
            }
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                Log.e(TAG, "Cannot create runtime subdir ${targetDir.absolutePath}")
                return
            }
            val apkUpdateTime = runCatching {
                packageManager.getPackageInfo(packageName, 0).lastUpdateTime
            }.getOrDefault(0L)
            names.forEach { fileName ->
                val target = File(targetDir, fileName)
                val assetSize = assets.open("$assetDirName/$fileName").use { it.available().toLong() }
                if (!target.exists() || target.length() != assetSize ||
                    target.lastModified() < apkUpdateTime
                ) {
                    assets.open("$assetDirName/$fileName").use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                target.setReadable(true, true)
                target.setExecutable(true, true)
            }
            Log.i(TAG, "Prepared $assetDirName -> ${targetDir.absolutePath} (${names.size} files)")
        } catch (e: Exception) {
            // Disk full / interrupted copy: keep the rest of the runtime usable;
            // callers surface a clear engine-missing error instead of crashing.
            Log.e(TAG, "Asset copy failed for $assetDirName -> ${targetDir.absolutePath}", e)
        }
    }

    private fun startBackend(config: BackendConfig): Boolean {
        val modelId = config.modelId
        var backendType = config.backendType
        var width = config.width
        var height = config.height

        // et.241：天玑/麒麟/Exynos 只能走 MNN CPU 出图，它们的 NPU 是
        // NeuroPilot/MDLA 私有栈（NDA 授权 + DLA 预编译模型），第三方 APK 无
        // 法直接调用；既然走 CPU，就必须把画布压到能稳定出图的尺寸，否则
        // 低端机一生成就被 LMK 杀掉（表现为闪退/无法生成）。
        val cpuCanvasCap = io.github.xororz.localdream.utils.DeviceCapabilities
            .nonQualcommCpuCanvasCap(this)
        if ((backendType == "sd15cpu" || backendType == "sdxlmnn") && cpuCanvasCap > 0) {
            // et.283：与 DeviceCapabilities.sd15LongEdgeForRam / 生成请求共用
            // 同一个真实上限，避免日志打印 256 而请求仍跑 384。
            val cap = cpuCanvasCap
            val longEdge = maxOf(width, height)
            if (longEdge > cap) {
                val scale = cap.toDouble() / longEdge.toDouble()
                width = ((width * scale).toInt() / 8 * 8).coerceAtLeast(128)
                height = ((height * scale).toInt() / 8 * 8).coerceAtLeast(128)
                Log.i(TAG, "non-Qualcomm SoC: canvas clamped to ${width}×$height (cap=$cap)")
                runCatching {
                    io.github.xororz.localdream.cloud.LogHub.log(
                        io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                        "non-Qualcomm CPU canvas clamp -> ${width}x$height",
                    )
                }
            }
        }
        Log.i(TAG, "backend start, model: $modelId, resolution: $width×$height")

        // reconcile() has already stopped any previous process; just re-arm
        // crash reporting for the process we are about to start.
        stopping = false
        updateState(BackendState.Starting)

        // et.32/et.33: if the user (or a stale state) asked for sd15npu on a
        // device that cannot run Hexagon (32-bit / non-Qualcomm / older SoC),
        // or the QNN libs failed to prepare (disk full / IO error / assets
        // incomplete), fall back to sd15cpu instead of launching a process that
        // will crash — never a fatal "Prepare QNN libraries" error.
        if (backendType == "sd15npu" &&
            (!io.github.xororz.localdream.utils.DeviceCapabilities.hasQnnNpu() ||
                !qnnLibsReady)
        ) {
            Log.w(TAG, "sd15npu requested but Hexagon NPU unavailable/ready=$qnnLibsReady; falling back to sd15cpu")
            runCatching {
                io.github.xororz.localdream.cloud.LogHub.log(
                    io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                    "sd15npu on unsupported/unready device -> fallback sd15cpu (model=$modelId)",
                )
            }
            backendType = "sd15cpu"
        }

        // et.281: SDXL / Anima 的 QNN 管线没有 CPU 等价回退，QNN 运行库没
        // 准备好（磁盘不足/复制失败）时直接启动只会白白崩一次。这里给出
        // 明确原因，而不是让用户看到“引擎启动后退出”。
        if ((backendType == "sdxl" || backendType == "anima") &&
            (!io.github.xororz.localdream.utils.DeviceCapabilities.hasQnnNpu() || !qnnLibsReady)
        ) {
            Log.w(TAG, "$backendType requested but QNN runtime unavailable/ready=$qnnLibsReady")
            updateState(
                BackendState.Error(
                    "NPU 运行库未就绪（${backendType} 模型依赖骁龙 Hexagon NPU）：请确认使用 64 位骁龙 8 Gen 3 及以上机型，" +
                        "并清理存储空间后重试；也可先改用 SD1.5 CPU/GPU 模型出图。",
                    modelId,
                ),
            )
            return false
        }

        // 2026-11：DiT（Z-Image / FLUX.2 / Qwen Image）只有 arm64 + 8 Elite
        // （SM8750+）能跑。之前没在这里拦，天玑/8 Gen 2/8 Gen 3 点生成会直接
        // exec 进去、native 引擎 SIGABRT，看起来就是“每次生成都崩溃”。
        val unlockModelLimit = getSharedPreferences("app_prefs", MODE_PRIVATE)
            .getBoolean("unlock_model_limit", false)
        if (isDitBackend(backendType) && !unlockModelLimit) {
            val animaDit = backendType == "animadit"
            val supported = if (animaDit) {
                io.github.xororz.localdream.utils.DeviceCapabilities.canRunAnimaDit()
            } else {
                io.github.xororz.localdream.utils.DeviceCapabilities.canRunDit()
            }
            if (!supported) {
                val soc = io.github.xororz.localdream.utils.DeviceCapabilities.socInfo
                val requirement = if (animaDit) {
                    "Anima DiT 需要骁龙 8 Gen2（SM8550）及以上的 Hexagon NPU"
                } else {
                    "Z-Image / FLUX.2 / Qwen Image 需要骁龙 8 至尊版（SM8750）及以上的 Hexagon NPU"
                }
                updateState(
                    BackendState.Error(
                        "当前设备无法运行 DiT 大模型：检测到 " +
                            io.github.xororz.localdream.utils.DeviceCapabilities.vendorLabel() +
                            "（" + soc.raw.take(48) + "）。" + requirement +
                            "，且必须是 64 位、Android 12+、整机内存达标的设备；" +
                            "天玑、麒麟、Exynos 没有 Hexagon，不能用这条后端。" +
                            "请改用 CPU Models 里的 SD1.5 模型。",
                        modelId,
                    ),
                )
                return false
            }
        }

        // et.189: SDXL / QNN-only packages crash the native engine on non-Qualcomm
        // devices (MediaTek/Exynos) or devices below SM8650 - the app then just
        // "闪退". Refuse to exec them instead of letting the engine die.
        if (backendType == "sdxl" && !unlockModelLimit &&
            !io.github.xororz.localdream.utils.DeviceCapabilities.canRunSdxlNpu()
        ) {
            updateState(BackendState.Error(
                "当前设备不支持 SDXL NPU 模型：官方要求骁龙 8 Gen 3（SM8650）及以上，" +
                    "且必须是 64 位系统、Android 12+。天玑（MediaTek）、麒麟、Exynos " +
                    "没有 Hexagon NPU；8 Gen 1/2 也算力不足。" +
                    "请改用 CPU（MNN）模型或 SD1.5，下载页 CPU Models 里的包就是给这类设备用的。"
            ))
            return false
        }

        try {
            val nativeDir = applicationInfo.nativeLibraryDir
            val modelsDir = File(Model.getModelsDir(this), modelId)

            // et.52: aligned with upstream xororz/local-dream — the upstream
            // BackendService has NO sd15cpu/sd15npu preflight gate; it lets the
            // engine launch and the engine itself decides whether the weight set is
            // usable. Our earlier pre-flight (hasConvertedSd15Outputs / hasSd15CpuLayout /
            // hasCompleteSdPackage) wrongly blocked layouts the upstream engine starts
            // fine (AnythingV5 sidecar package, HyperSpireV5 direct-load, etc.). Removed
            // to match upstream: if the weight files are missing the engine now exits and
            // we surface the real exit code + engine log tail (et.48/et.51 classification)
            // instead of a pre-launch "model incomplete" gate.

            val enginePrefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
            // et.280: Nightmare is now the default provider on arm64. Only an
            // explicit user opt-out turns it off.
            val nightmareRequested = if (enginePrefs.contains(PREF_NIGHTMARE_ENGINE)) {
                enginePrefs.getBoolean(PREF_NIGHTMARE_ENGINE, true)
            } else {
                true
            }
            val nightmareFile = File(nativeDir, NIGHTMARE_EXECUTABLE_NAME)
            val arm64 = Build.SUPPORTED_ABIS?.any { it.equals("arm64-v8a", ignoreCase = true) } == true
            // Nightmare's backend handles sd15cpu/sd15npu/sdxl/anima/zimage/
            // klein/qwen21. Two types stay on the built-in local-dream core:
            //  - "animadit": single-file Anima DiT, not a Nightmare type;
            //  - "sdxlmnn": SDXL MNN (CPU/OpenCL GPU, used on MediaTek/Kirin/
            //    Exynos and imported SDXL MNN zips). The packaged Nightmare
            //    binary predates this type, while our built-in arm64 core
            //    advertises and runs sdxlmnn — routing it here fixes imported
            //    SDXL MNN models failing with "Invalid --type: sdxlmnn".
            val useNightmare = nightmareRequested && arm64 && nightmareFile.exists() &&
                backendType != "animadit" && backendType != "sdxlmnn"
            if (nightmareRequested && !nightmareFile.exists()) {
                Log.w(TAG, "Nightmare engine requested but not packaged for this ABI; using built-in core")
            }
            val executableFile = if (useNightmare) nightmareFile else File(nativeDir, EXECUTABLE_NAME)
            if (useNightmare) Log.i(TAG, "Using Nightmare backend: ${executableFile.absolutePath}")
            else if (backendType == "animadit") Log.i(TAG, "animadit uses built-in backend (Nightmare engine has no Anima kind)")
            else if (backendType == "sdxlmnn") Log.i(TAG, "sdxlmnn uses built-in backend (SDXL MNN CPU/GPU)")

            // et.26: x86_64 native core is now packaged. On an x86_64 device the
            // system extracts lib/x86_64 and nativeLibraryDir already points at it,
            // so we exec it directly. Only block when there is NO matching core for
            // this process ABI (executable missing) and no ARM translation layer.
            if (!executableFile.exists() && isPureX86Emulator()) {
                Log.e(TAG, "no x86_64 core packaged and pure x86 emulator; arm engine cannot run")
                updateState(
                    BackendState.Error(
                        "当前设备/模拟器为 x86 架构且无 ARM 兼容层。请使用已内置 x86_64 引擎的版本，或换 arm64 真机/支持 ARM 转译的镜像。",
                        modelId,
                    ),
                )
                return false
            }

            if (!executableFile.exists()) {
                Log.e(TAG, "error: executable does not exist: ${executableFile.absolutePath}")
                return false
            }
            // Native libs are extracted without the execute bit on some
            // 32-bit devices/ROMs; exec-ing then fails instantly and 8081 never
            // opens. Make it explicitly executable (owner + group).
            try {
                executableFile.setReadable(true, false)
                executableFile.setExecutable(true, false)
            } catch (e: Exception) {
                Log.w(TAG, "setExecutable failed: ${e.message}")
            }

            val preferences = this.getSharedPreferences("app_prefs", MODE_PRIVATE)
            // et.282: 精简档位已删除 VAE encoder，加载时必须自动 --no_img2img，
            // 否则引擎会因为缺 vae_encoder 启动失败。
            val modelTier = runCatching {
                File(Model.getModelsDir(this), "$modelId/tier.txt").readText().trim().lowercase()
            }.getOrDefault("")
            val useImg2img = preferences.getBoolean("use_img2img", true) && modelTier != "lite"
            // Part of the config (captured at command time in parseConfig) so
            // reconcile() restarts the process when the bind address
            // requirement changes instead of reusing a mismatched one.
            val listenOnAll = config.listenOnAll

            val command = if (backendType == BACKEND_TYPE_UPSCALER) {
                // Same invocation as the standalone upscale screen's private
                // process; run through this service so host mode gets the
                // usual reconcile/stop-grace lifecycle and --listen_all.
                // et.130追加12: resolved engine port (auto-bumped if occupied).
                val enginePort = io.github.xororz.localdream.utils.EnginePort.enginePort(this)
                mutableListOf(
                    executableFile.absolutePath,
                    "--upscaler_mode",
                    "--lib_dir",
                    runtimeDir.absolutePath,
                    "--port",
                    enginePort.toString(),
                )
            } else {
                val enginePort = io.github.xororz.localdream.utils.EnginePort.enginePort(this)
                mutableListOf(
                    executableFile.absolutePath,
                    "--type",
                    backendType,
                    "--model_dir",
                    modelsDir.absolutePath,
                    "--port",
                    enginePort.toString(),
                )
            }
            // et.280: Nightmare's latest backend has ONE --lib_dir which must hold
            // both libdit_engine.so (ABI 111) and libQnnHtp.so; it no longer
            // knows --qnn_lib_dir. The built-in ABI 5 fallback (animadit / user
            // opt-out) still keeps the old engine in nativeLibraryDir and the
            // QNN runtime in runtimeDir, and still takes --qnn_lib_dir.
            val nightmareDit = useNightmare && isNightmareDitBackend(backendType)
            val builtinDit = !useNightmare && isDitBackend(backendType)
            val usingDit = nightmareDit || builtinDit
            if (nightmareDit) {
                if (!DitEngine.isInstalled(this)) {
                    Log.e(TAG, "Nightmare DiT engine missing at ${DitEngine.dir(this)}")
                    updateState(BackendState.Error(getString(R.string.dit_engine_missing)))
                    return false
                }
                command += listOf("--lib_dir", runtimeDir.absolutePath)
            } else if (builtinDit) {
                val oldEngine = File(nativeDir, DitEngine.ENGINE_LIB)
                if (!oldEngine.exists()) {
                    Log.e(TAG, "Built-in DiT engine missing at $oldEngine")
                    updateState(BackendState.Error(getString(R.string.dit_engine_missing)))
                    return false
                }
                command += listOf("--lib_dir", nativeDir)
                command += listOf("--qnn_lib_dir", runtimeDir.absolutePath)
            } else if (backendType != "sd15cpu" && backendType != "sdxlmnn" &&
                backendType != BACKEND_TYPE_UPSCALER
            ) {
                command += listOf("--lib_dir", runtimeDir.absolutePath)
            }
            if (!useImg2img && backendType != BACKEND_TYPE_UPSCALER) {
                command += "--no_img2img"
            }
            if (backendType == "sd15npu" && (width != 512 || height != 512)) {
                val patchFile = if (width == height) {
                    val squarePatch = File(modelsDir, "$width.patch")
                    if (squarePatch.exists()) {
                        squarePatch
                    } else {
                        File(modelsDir, "${width}x$height.patch")
                    }
                } else {
                    File(modelsDir, "${width}x$height.patch")
                }

                if (patchFile.exists()) {
                    command += listOf("--patch", patchFile.absolutePath)
                    Log.i(TAG, "Using patch file: ${patchFile.name}")
                } else {
                    Log.w(
                        TAG,
                        "Patch file not found: ${patchFile.absolutePath}, falling back to 512×512",
                    )
                }
            }
            if (File(modelsDir, "V_PRED").exists()) {
                command += "--use_v_pred"
            }
            // et.285: 恢复原作者 LocalDream 的图像安全审核语义。设置里的
            // “AI 内容限制”默认开启，底层使用原作者 filter 版的
            // safety_checker.mnn（MNN），由后端逐张检查生成结果；
            // 不再使用自写关键词黑名单拦截提示词。
            if (config.safetyChecker && backendType != BACKEND_TYPE_UPSCALER) {
                val checker = ensureSafetyCheckerFile()
                if (checker != null) {
                    command += listOf("--safety_checker", checker.absolutePath)
                    Log.i(TAG, "Safety checker enabled: ${checker.absolutePath} (${checker.length()} bytes)")
                } else {
                    Log.w(TAG, "Safety checker requested but asset is unavailable; continuing without it")
                }
            }
            // SDXL and Anima are the large formats that benefit from per-stage
            // load/release. They share the same backend --lowram flag but keep
            // separate UI toggles so each can opt in independently.
            //
            // et.185: default ON below 16 GB (Nightmare does the same: "SDXL's
            // low-RAM switch is always on under 16 GB, where without it Android
            // closes your apps"). The pref, when the user has touched the switch,
            // still wins; only an untouched pref falls back to the memory size.
            fun lowRamDefault(): Boolean {
                val am = getSystemService(android.content.Context.ACTIVITY_SERVICE)
                    as? android.app.ActivityManager ?: return true
                val mi = android.app.ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                return mi.totalMem < 16L * 1024 * 1024 * 1024
            }
            val sdxlLowRam = if (preferences.contains("sdxl_lowram")) {
                preferences.getBoolean("sdxl_lowram", true)
            } else {
                lowRamDefault()
            }
            val animaLowRam = if (preferences.contains("anima_lowram")) {
                preferences.getBoolean("anima_lowram", true)
            } else {
                lowRamDefault()
            }
            if ((backendType == "sdxl" || backendType == "sdxlmnn") && sdxlLowRam) {
                command += "--lowram"
            }
            if ((backendType == "anima" || backendType == "animadit") && animaLowRam) {
                command += "--lowram"
                // Aggressive variant: never hold both DiT halves resident at
                // once, so 12GB devices can run Anima low-RAM. Slower per step.
                if (preferences.getBoolean("anima_seq_dit", false)) {
                    command += "--anima_seq_dit"
                }
            }
            if (listenOnAll) {
                command += "--listen_all"
            }
            val env = mutableMapOf<String, String>()

            // Pick the system library namespace matching the process ABI. A
            // 32-bit (armeabi-v7a) process resolves /system/lib and /vendor/lib;
            // pointing it at lib64 prevents the GLES/EGL driver from loading and
            // the native server exits before it can bind 8081.
            val is64Bit = nativeDir.contains("64")
            val sysLib = if (is64Bit) "lib64" else "lib"
            val systemLibPaths = mutableListOf(
                runtimeDir.absolutePath,
                "/system/$sysLib",
                "/vendor/$sysLib",
                "/vendor/$sysLib/egl",
            )
            try {
                val maliSymlink = File("/system/vendor/$sysLib/egl/libGLES_mali.so")
                if (maliSymlink.exists()) {
                    val realPath = maliSymlink.canonicalPath
                    val soc = realPath.split("/").getOrNull(realPath.split("/").size - 2)

                    if (soc != null) {
                        val socPaths = listOf(
                            "/vendor/$sysLib/$soc",
                            "/vendor/$sysLib/egl/$soc",
                        )

                        socPaths.forEach { path ->
                            if (!systemLibPaths.contains(path)) {
                                systemLibPaths.add(path)
                                Log.d("LibPath", "Added SoC path: $path")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("LibPath", "Failed to resolve Mali paths: ${e.message}")
            }
            val systemLibPathsStr = systemLibPaths.joinToString(":")
            env["LD_LIBRARY_PATH"] = systemLibPathsStr
            env["DSP_LIBRARY_PATH"] = runtimeDir.absolutePath
            // et.36: size inference worker threads to the device's real core count but
            // with a cap. On big.LITTLE phones spawning one thread per core makes the
            // big/little cores fight the scheduler and thrashes instead of speeding up.
            // et.42: the engine is a RAYON binary (strings show it reads RAYON_NUM_THREADS)
            // and IGNORES OMP_NUM_THREADS for its own parallelism. So we drive rayon with
            // the DYNAMIC big-core count (read per-cpu max freq from sysfs, not hardcoded
            // indices), and keep OMP_NUM_THREADS for any native BLAS that still honors it.
            val bigCores = io.github.xororz.localdream.utils.DeviceCapabilities.bigCoreCount()
            env["RAYON_NUM_THREADS"] = bigCores.toString()
            env["RAYON_RS_NUM_CPUS"] = bigCores.toString()
            env["OMP_NUM_THREADS"] = bigCores.toString()
            // et.244：MNN 会话线程数之前在后端源码里硬编码 4，8 核天玑/骁龙
            // 只用 4 个小核组，出图明显偏慢。自编译的引擎现在读这个变量。
            // et.283：C++ 端 32 位上限已从 3 放宽到 6；内存极小的 32 位机（≤3.5GB）
            // 仍在 App 侧压到 4 线程，兼顾速度与峰值内存。
            val mnnThreads = if (!is64Bit &&
                io.github.xororz.localdream.utils.DeviceCapabilities.extremeLowRam(this)
            ) minOf(bigCores, 4) else bigCores
            env["SD_NUM_THREADS"] = mnnThreads.toString()

            // et.146: 天玑 9400/9400+（Mali Immortalis 新驱动）上 sd15cpu 引擎
            // 初始化 OpenCL fused projection 时直接退出(exit=0)。检测 MediaTek 平台，
            // 禁用该 OpenCL 优化路径，回退稳定的 CPU/OpenCL 通用内核。
            val isMediaTek = runCatching {
                val cls = Class.forName("android.os.SystemProperties")
                val get = cls.getMethod("get", String::class.java)
                val board = (get.invoke(null, "ro.board.platform") as? String).orEmpty()
                board.startsWith("mt")
            }.getOrDefault(
                android.os.Build.HARDWARE.orEmpty().lowercase().startsWith("mt")
            )
            // et.244：自编译引擎支持 SD_MNN_GPU=opencl|vulkan。高端天玑的 Mali
            // 驱动上 OpenCL 偶发段错误，Vulkan 往往反而是稳的那条路，所以这里
            // 先按偏好选后端，崩溃后再自动切换，而不是直接掉回 CPU。
            runCatching {
                val gpuPref = getSharedPreferences("app_prefs", MODE_PRIVATE)
                    .getString("gpu_backend", null)
                val want = when {
                    gpuPref == "vulkan" || gpuPref == "opencl" -> gpuPref!!
                    io.github.xororz.localdream.utils.DeviceCapabilities
                        .vulkanMajorVersion(this) >= 1 &&
                        getSharedPreferences("app_prefs", MODE_PRIVATE)
                            .getBoolean("opencl_unstable", false) -> "vulkan"
                    else -> "opencl"
                }
                env["SD_MNN_GPU"] = want
                if (gpuPref == "cpu") {
                    // 明确降级到 CPU：即使请求仍带 use_opencl，也不给 MNN 机会再撞坏驱动。
                    env["MNN_FORCE_CPU"] = "1"
                    env["MNN_GPU_POLICY"] = "0"
                }
                Log.i(TAG, "MNN GPU backend = $want (vulkanApi=${io.github.xororz.localdream.utils.DeviceCapabilities.vulkanMajorVersion(this)})")
            }
            if (isMediaTek) {
                env["MNN_OPENCL_FUSED_PROJ_DISABLE"] = "1"
                // et.242：天玑 9000 及以上的高端机（Mali-G710/G715/G720/G925）
                // 保留 OpenCL 路径，用户在设置里选 GPU 时能真实加速出图；
                // 低端天玑/Helio（PowerVR、老 Mali）继续强制 CPU，避免段错误。
                val highEndMtk = io.github.xororz.localdream.utils.DeviceCapabilities
                    .isHighEndMediaTek(this)
                // et.255：中端天玑的 Mali-G615/G57/G68 等也能跑 MNN OpenCL。
                // 之前只认 >=D9000，用户在大众机型上选 GPU 仍被强制 CPU。
                val gpuCapableMtk = io.github.xororz.localdream.utils.DeviceCapabilities
                    .mediatekGpuCapable()
                if (highEndMtk || gpuCapableMtk) {
                    Log.i(TAG, "天玑 GPU 可用（Mali）：允许 OpenCL GPU 后端（失败会自动回退 CPU）")
                } else {
                    env["MNN_FORCE_CPU"] = "1"
                    env["MNN_GPU_POLICY"] = "0"
                    Log.i(TAG, "MediaTek 低端/未知平台：强制 CPU 后端，已禁用 OpenCL fused projection")
                }
            }
            Log.i(TAG, "engine threads: RAYON/OMP=$bigCores of ${Runtime.getRuntime().availableProcessors()} cores (big-core count by max-freq)")
            // et.281: 非 DiT 的 QNN 模型（SD1.5 NPU / SDXL / Anima）除了
            // DSP_LIBRARY_PATH 外也补齐 ADSP_LIBRARY_PATH 和平台默认 skel
            // 搜索路径。部分 ColorOS/OnePlus/荣耀 ROM 只认 ADSP_LIBRARY_PATH；
            // 之前只给 DiT 设置，这些机器上 SD1.5 NPU 会报 NPU 初始化失败。
            if (backendType == "sd15npu" || backendType == "sdxl" || backendType == "anima") {
                val qnnDspPath = listOf(
                    runtimeDir.absolutePath,
                    "/vendor/lib/rfsa/adsp",
                    "/vendor/dsp/cdsp",
                    "/dsp",
                ).joinToString(";")
                env["ADSP_LIBRARY_PATH"] = qnnDspPath
                env["DSP_LIBRARY_PATH"] = qnnDspPath
                Log.i(TAG, "QNN NPU runtime: ADSP/DSP_LIBRARY_PATH=$qnnDspPath")
            }
            if (usingDit) {
                // ggml-hexagon asks FastRPC for its skel by bare name, so both
                // the directory holding the matching skels and the platform
                // defaults have to be on the DSP search path; dropping the
                // defaults would leave the skel unable to resolve the libraries
                // it links against. ABI 111 engine takes the v69..v85 skels in
                // runtimeDir; old ABI 5 takes its v79/v81 skels in legacyDir.
                val skelDir = if (nightmareDit) runtimeDir else File(filesDir, LEGACY_SKELS_DIR)
                val dspPath = listOf(
                    skelDir.absolutePath,
                    "/vendor/lib/rfsa/adsp",
                    "/vendor/dsp/cdsp",
                    "/dsp",
                ).joinToString(";")
                env["ADSP_LIBRARY_PATH"] = dspPath
                env["DSP_LIBRARY_PATH"] = dspPath
                // Let Nightmare's DiT engine use the same big-core thread count
                // as the MNN/SD pipelines (new in its backend: NM_DIT_THREADS).
                env["NM_DIT_THREADS"] = bigCores.toString()
                // The engine detects the HTP version over FastRPC itself, so
                // GGML_HEXAGON_ARCH stays unset: pinning it here would have to
                // be revisited for every new part, and an override that
                // disagrees with the hardware loads the wrong skel.
                Log.i(TAG, "DiT engine: ADSP_LIBRARY_PATH=$dspPath")
            }

            Log.d(TAG, "COMMAND: ${command.joinToString(" ")}")
            Log.d(TAG, "DIR: $runtimeDir")
            Log.d(TAG, "LD_LIBRARY_PATH=${env["LD_LIBRARY_PATH"]}")
            Log.d(TAG, "DSP_LIBRARY_PATH=${env["DSP_LIBRARY_PATH"]}")

            // et.284: 统一走 EngineExec：32 位 ROM 的 nativeLibraryDir 可能没有执行位，
            // 且只读目录上 setExecutable() 会失败；必要时复制到应用可写目录再启动，
            // 首次 exec 报 Permission denied 时也会自动重试一次。
            val proc = io.github.xororz.localdream.utils.EngineExec.start(
                this,
                command,
                File(nativeDir),
                env,
            )
            // et.30: clear stale exit code before starting a new engine so the
            // next crash is not confused with a previous 137.
            io.github.xororz.localdream.utils.EngineExitInfo.clear()
            process = proc
            // et.30: track the engine child process's peak RSS for diagnostics.
            runCatching {
                val pid = proc.javaClass.getMethod("pid").invoke(proc) as Int
                io.github.xororz.localdream.utils.EngineMemoryStats.attach(pid)
            }
            io.github.xororz.localdream.cloud.LogHub.log(
                io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                "Engine start: $modelId pid=${proc.hashCode()}",
            )

            startMonitorThread(proc, config.modelId, command, systemLibPathsStr)

            return true
        } catch (e: Exception) {
            Log.e(TAG, "backend start failed", e)
            io.github.xororz.localdream.cloud.LogHub.log(
                io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                "Engine start FAILED: ${e.message}",
            )
            // et.69: 给出可操作的中文原因，而不是笼统“无法连接8081”。
            val causeHint = when {
                e.message?.contains("Permission") == true -> "引擎无执行权限（已尝试复制到应用目录仍失败），请检查 32 位 ROM 是否限制应用目录执行"
                e.message?.contains("Cannot run") == true || e.message?.contains("exec") == true -> "当前CPU/架构无法运行该引擎(SO缺失或架构不匹配)"
                else -> "引擎未能在8081启动：模型可能未下载完整、SO缺失或架构不匹配，请检查模型文件"
            }
            updateState(BackendState.Error("引擎启动失败：$causeHint（${e.message}）", config.modelId))
            return false
        }
    }

    /**
     * et.285: copy the upstream author's safety_checker.mnn asset into filesDir
     * once. Returns null when the APK variant carries no checker asset.
     */
    private fun ensureSafetyCheckerFile(): File? {
        val out = File(filesDir, "safety_checker.mnn")
        if (out.exists() && out.length() > 1_000_000L) return out
        return runCatching {
            val size = assets.openFd("safety_checker.mnn").length
            if (size <= 1_000_000L) return null
            assets.open("safety_checker.mnn").use { input ->
                out.outputStream().use { output -> input.copyTo(output) }
            }
            out.setReadable(true, true)
            if (out.length() > 1_000_000L) out else null
        }.onFailure { Log.w(TAG, "copy safety_checker.mnn failed", it) }.getOrNull()
    }

    private fun startMonitorThread(
        proc: Process,
        modelId: String,
        command: List<String>,
        ldLibraryPath: String,
    ) {
        Thread {
            // et.131: drain stderr on its own thread. If the engine writes a lot
            // to stderr and nobody reads it, the 64KB pipe buffer fills and the
            // engine blocks on write() -> appears hung / gets SIGTERM (code=143).
            // Keep the last native log lines (stdout + stderr) so a startup crash
            // reports the real reason instead of a bare "connection refused".
            val tail = java.util.concurrent.ConcurrentLinkedDeque<String>()
            val logLock = Any()
            var engineLogRef: java.io.File? = null
            fun rememberLine(line: String) {
                tail.addLast(line)
                while (tail.size > 60) tail.pollFirst()
            }
            val stderrDrainer = Thread {
                runCatching {
                    proc.errorStream.bufferedReader().use { r ->
                        var line: String?
                        while (r.readLine().also { line = it } != null) {
                            val text = line ?: continue
                            Log.w(TAG, "Backend stderr: $text")
                            synchronized(logLock) {
                                rememberLine("stderr: $text")
                                runCatching { engineLogRef?.appendText("stderr: $text\n") }
                            }
                            runCatching { io.github.xororz.localdream.cloud.LogHub.log(
                                io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                                "stderr: ${text.take(300)}",
                            ) }
                        }
                    }
                }
            }.apply { isDaemon = true; name = "engine-stderr" }
            stderrDrainer.start()

            // Persist the engine run to filesDir so the diagnostic exporter can
            // attach it later. Every line + exit code are flushed; failures here
            // must never crash the monitor.
            val engineLog = runCatching {
                val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
                    .format(java.util.Date())
                File(filesDir, "engine_${modelId}_$ts.log").apply {
                    printWriter().use { w ->
                        w.println("== engine run: $modelId ==")
                        w.println("command: ${command.joinToString(" ")}")
                        w.println("abi: ${java.util.Arrays.toString(android.os.Build.SUPPORTED_ABIS)}")
                        w.println("ld_library_path: $ldLibraryPath")
                        w.println("---- native output ----")
                    }
                }
            }.getOrNull()
            engineLogRef = engineLog

            fun appendEngine(line: String) = runCatching {
                synchronized(logLock) { engineLog?.appendText(line + "\n") }
            }

            val exitCode = try {
                proc.inputStream.bufferedReader().use { reader ->
                    var line: String?
                    var n = 0
                    while (reader.readLine().also { line = it } != null) {
                        Log.i(TAG, "Backend: $line")
                        line?.let {
                            appendEngine(it)
                            rememberLine(it)
                        }
                        if (++n % 20 == 0) {
                            runCatching { io.github.xororz.localdream.utils.EngineMemoryStats.sample() }
                        }
                    }
                }
                runCatching { io.github.xororz.localdream.utils.EngineMemoryStats.sample() }
                proc.waitFor()
            } catch (e: Exception) {
                Log.e(TAG, "monitor error", e)
                appendEngine("monitor error: ${e.message}")
                if (isLiveCrash(proc)) {
                    updateState(BackendState.Error("monitor error: ${e.message}", servingModelId.value))
                }
                return@Thread
            }
            runCatching {
                engineLog?.appendText("---- engine exited, code=$exitCode ----\n")
            }
            Log.i(TAG, "Backend process exited with code: $exitCode")
            io.github.xororz.localdream.cloud.LogHub.log(
                io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                "Engine exit: $modelId code=$exitCode",
            )
            // Only surface as an error when this is still the active process and
            // we didn't intentionally stop it; a torn-down or superseded process
            // exiting is expected and must not poison the shared backendState.
            if (isLiveCrash(proc)) {
                io.github.xororz.localdream.utils.EngineExitInfo.record(exitCode, modelId)
                val detail = tail.joinToString(" / ").takeLast(600)
                // et.242：高端天玑走 OpenCL 时，个别 Mali 驱动仍会 SIGSEGV(139)。
                // 记一次 gpu_unstable，后续生成自动回 CPU，用户不用卸载重装。
                if (exitCode == 139 &&
                    io.github.xororz.localdream.utils.DeviceCapabilities.socInfo.vendor ==
                    io.github.xororz.localdream.utils.DeviceCapabilities.SocVendor.MEDIATEK
                ) {
                    val sp = getSharedPreferences("app_prefs", MODE_PRIVATE)
                    val cur = sp.getString("gpu_backend", "opencl")
                    val vkOk = io.github.xororz.localdream.utils.DeviceCapabilities
                        .vulkanMajorVersion(this) >= 1
                    when {
                        // OpenCL 崩了、Vulkan 还没试过：先换 Vulkan，仍然走 GPU。
                        cur != "vulkan" && vkOk && !sp.getBoolean("gpu_unstable", false) -> {
                            sp.edit().putString("gpu_backend", "vulkan").apply()
                            Log.w(TAG, "MediaTek SIGSEGV on OpenCL -> switch to Vulkan GPU")
                        }
                        // Vulkan 也崩：整条 GPU 路径判死，回 CPU 保证能出图。
                        else -> {
                            sp.edit().putBoolean("gpu_unstable", true)
                                .putString("gpu_backend", "cpu").apply()
                            Log.w(TAG, "MediaTek GPU unstable: next run uses CPU")
                        }
                    }
                }
                val reason = when (exitCode) {
                    137 -> "被系统内存不足终止(SIGKILL/OOM)"
                    134 -> "原生崩溃(SIGABRT)"
                    139 -> "原生非法访问(SIGSEGV)"
                    else -> "进程异常退出"
                }
                val msg = if (detail.isBlank()) {
                    "引擎启动后退出 code=$exitCode（$reason），未见日志输出"
                } else {
                    "引擎异常退出 code=$exitCode（$reason）；日志末行：$detail"
                }
                updateState(BackendState.Error(msg, servingModelId.value))
            } else {
                Log.i(TAG, "backend exit ($exitCode) was intentional/stale, not reporting")
            }
        }.apply {
            isDaemon = true
            start()
        }
    }

    // True when proc is still the tracked process and no intentional stop is in
    // progress, i.e. its exit really is an unexpected crash worth reporting.
    private fun isLiveCrash(proc: Process): Boolean = !stopping && process === proc

    // et.25: a pure x86/x86_64 emulator (ranchu/goldfish/generic) whose ABI list
    // contains no ARM code cannot load our arm .so. Emulators that do expose an
    // arm64 translation layer DO list arm64-v8a and are allowed through.
    private fun isPureX86Emulator(): Boolean {
        val hw = (android.os.Build.HARDWARE ?: "").lowercase()
        val product = (android.os.Build.PRODUCT ?: "").lowercase()
        val isEmulator = hw.contains("ranchu") || hw.contains("goldfish") ||
            hw.contains("sdk") || product.startsWith("sdk") ||
            product.startsWith("google_sdk") || product.contains("emulator") ||
            product == "generic"
        if (!isEmulator) return false
        val abis = android.os.Build.SUPPORTED_ABIS.joinToString(",").lowercase()
        return !abis.contains("arm")
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        // The scope is never cancelled, so this job still runs after
        // onDestroy returns; closing the dispatcher afterwards lets its
        // thread wind down once the backend process has exited.
        serviceScope.launch {
            idleStopJob?.cancel()
            stopBackend()
            backendDispatcher.close()
        }
    }

    private fun stopBackend() {
        Log.i(TAG, "to stop backend")
        // et.53: never destroy the engine while a generation request is in flight.
        // If a stop/restart lands mid-generation, mark it deferred and bail — the
        // teardown runs after notifyGenerationEnded().
        if (generating && process?.isAlive == true) {
            Log.w(TAG, "stopBackend deferred: generation in flight")
            stopDeferred = true
            return
        }
        // Mark the upcoming exit as intentional before destroy() so the monitor
        // thread (which wakes the instant the process dies) won't race ahead and
        // report it as a crash.
        stopping = true
        process?.let { proc ->
            try {
                proc.destroy()

                if (!proc.waitFor(5, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                }

                Log.i(TAG, "process end, code: ${proc.exitValue()}")
                runCatching {
                    // et.285: intentional stops must NOT overwrite EngineExitInfo;
                    // otherwise the next request sees a stale 143 and blames it for
                    // its own timeout. Only a live crash in the monitor records here.
                    io.github.xororz.localdream.cloud.LogHub.log(
                        io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                        "Engine stopped intentionally: " +
                            io.github.xororz.localdream.utils.EngineExitInfo.describe(proc.exitValue()),
                    )
                }
                runCatching {
                    io.github.xororz.localdream.utils.EngineMemoryStats.sample()
                    val hwm = io.github.xororz.localdream.utils.EngineMemoryStats.lastVmHwmKb
                    val thr = io.github.xororz.localdream.utils.EngineMemoryStats.lastThreads
                    // et.41: after the process is destroyed /proc/<pid>/status is gone, so
                    // live samples may not have populated these. Don't print misleading
                    // "0kB/0" — say unavailable instead.
                    val hwmStr = if (hwm > 0) "${hwm}kB" else "unavailable"
                    val thrStr = if (thr > 0) thr.toString() else "unavailable"
                    io.github.xororz.localdream.cloud.LogHub.log(
                        io.github.xororz.localdream.cloud.LogHub.Category.ENGINE,
                        "Engine peak VmHWM=$hwmStr threads=$thrStr",
                    )
                }
                updateState(BackendState.Idle)
            } catch (e: Exception) {
                Log.e(TAG, "error", e)
                updateState(BackendState.Error("error: ${e.message}"))
            } finally {
                process = null
            }
        }
        serving = null
        updateServing(null)
    }
}
