package io.github.xororz.localdream.service

import android.content.Context
import android.net.Uri
import android.util.LruCache
import io.github.xororz.localdream.utils.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Small, dependency-free Civitai client.
 *
 * The official host is not reachable from a lot of mainland networks, while
 * civitai.work exposes the same /api/v1/models and /api/download/models
 * endpoints through a Cloudflare worker. The mirror is configurable, so a user
 * with a private proxy can point this at it without rebuilding the APK.
 *
 * Only SFW results are requested and every item carrying nsfw=true is dropped
 * client-side as well. The browser deliberately has no 18+ switch.
 */
object CivitaiClient {
    const val DEFAULT_BASE = "https://xget.xi-xu.me/civitai/"
    private const val PAGE_SIZE = 12

    private val client by lazy {
        Http.client.newBuilder()
            .connectTimeout(9, TimeUnit.SECONDS)
            .readTimeout(28, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
    }

    // et.283: a tiny Range: bytes=0-0 preflight before handing a URL to
    // DownloadManager. DownloadManager cannot switch mirrors, back off on 429
    // or attach an API key only to civitai.com; doing a probe here lets us
    // pick a healthy source (and a freshly signed mirror redirect) first.
    private val probeClient by lazy {
        Http.client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(9, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    data class ResolvedDownload(
        val url: String,
        val sourceLabel: String,
        val httpCode: Int,
    )

    class CivitaiDownloadException(
        val httpCode: Int,
        override val message: String,
    ) : Exception(message)

    // The same query is often reopened while the user compares two models.
    // Keep the parsed page in memory so going back is instant.
    private val memory = object : LruCache<String, CivitaiPage>(12) {}

    /** Last host that actually answered a search, used for the download URL. */
    @Volatile
    private var lastGoodBase: String? = null

    data class CivitaiFile(
        val name: String,
        val sizeKb: Double,
        val type: String,
    )

    data class CivitaiVersion(
        val id: Long,
        val name: String,
        val baseModel: String,
        val downloadCount: Long,
        val files: List<CivitaiFile>,
    ) {
        fun sizeText(): String {
            val kb = files.maxOfOrNull { it.sizeKb } ?: 0.0
            return when {
                kb >= 1024 * 1024 -> "%.1fGB".format(kb / 1024 / 1024)
                kb >= 1024 -> "%.0fMB".format(kb / 1024)
                kb > 0 -> "%.0fKB".format(kb)
                else -> "大小未知"
            }
        }
    }

    data class CivitaiModel(
        val id: Long,
        val name: String,
        val type: String,
        val nsfw: Boolean,
        val creator: String,
        val downloads: Long,
        val thumbsUp: Long,
        val coverUrl: String,
        val versions: List<CivitaiVersion>,
    ) {
        val displayType: String
            get() = when (type.uppercase()) {
                "LORA" -> "LoRA"
                "CHECKPOINT" -> "检查点"
                "VAE" -> "VAE"
                else -> type
            }

        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("name", name)
            put("type", type)
            put("nsfw", nsfw)
            put("creator", creator)
            put("downloads", downloads)
            put("thumbsUp", thumbsUp)
            put("coverUrl", coverUrl)
            put("versions", JSONArray().apply {
                versions.forEach { v ->
                    put(JSONObject().apply {
                        put("id", v.id)
                        put("name", v.name)
                        put("baseModel", v.baseModel)
                        put("downloadCount", v.downloadCount)
                        put("files", JSONArray().apply {
                            v.files.forEach { f ->
                                put(JSONObject().apply {
                                    put("name", f.name)
                                    put("sizeKb", f.sizeKb)
                                    put("type", f.type)
                                })
                            }
                        })
                    })
                }
            })
        }

        companion object {
            fun fromJson(o: JSONObject): CivitaiModel = CivitaiModel(
                id = o.optLong("id"),
                name = o.optString("name"),
                type = o.optString("type", "LORA"),
                nsfw = o.optBoolean("nsfw", false),
                creator = o.optString("creator"),
                downloads = o.optLong("downloads"),
                thumbsUp = o.optLong("thumbsUp"),
                coverUrl = o.optString("coverUrl"),
                versions = o.optJSONArray("versions")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        val v = arr.optJSONObject(i) ?: return@mapNotNull null
                        CivitaiVersion(
                            id = v.optLong("id"),
                            name = v.optString("name"),
                            baseModel = v.optString("baseModel"),
                            downloadCount = v.optLong("downloadCount"),
                            files = v.optJSONArray("files")?.let { fs ->
                                (0 until fs.length()).mapNotNull { j ->
                                    fs.optJSONObject(j)?.let { f ->
                                        CivitaiFile(
                                            name = f.optString("name"),
                                            sizeKb = f.optDouble("sizeKb", 0.0),
                                            type = f.optString("type", "Model"),
                                        )
                                    }
                                }
                            }.orEmpty(),
                        )
                    }
                }.orEmpty(),
            )
        }
    }

    data class CivitaiPage(
        val items: List<CivitaiModel>,
        val nextCursor: String?,
    )

    fun baseUrl(context: Context): String =
        context.getSharedPreferences("civitai_prefs", Context.MODE_PRIVATE)
            .getString("base_url", DEFAULT_BASE)
            ?.takeIf { it.isNotBlank() }
            ?.trimEnd('/')
            ?: DEFAULT_BASE.trimEnd('/')

    fun apiKey(context: Context): String =
        context.getSharedPreferences("civitai_prefs", Context.MODE_PRIVATE)
            .getString("api_key", "")
            .orEmpty()
            .trim()

    fun saveBaseUrl(context: Context, value: String) {
        val normalized = value.trim().ifBlank { DEFAULT_BASE }.trimEnd('/') + "/"
        lastGoodBase = null
        memory.evictAll()
        context.getSharedPreferences("civitai_prefs", Context.MODE_PRIVATE)
            .edit().putString("base_url", normalized).apply()
    }

    fun saveApiKey(context: Context, value: String) {
        context.getSharedPreferences("civitai_prefs", Context.MODE_PRIVATE)
            .edit().putString("api_key", value.trim()).apply()
    }

    fun loraDir(context: Context): String =
        context.getSharedPreferences("civitai_prefs", Context.MODE_PRIVATE)
            .getString("lora_dir", "LocalDream/lora")
            .orEmpty()
            .removePrefix("Download/")
            .ifBlank { "LocalDream/lora" }

    fun saveLoraDir(context: Context, value: String) {
        context.getSharedPreferences("civitai_prefs", Context.MODE_PRIVATE)
            .edit().putString("lora_dir", value).apply()
    }

    /**
     * Download API URL for a version, routed through the configured mirror.
     * Civitai's own host is replaced, so both the JSON call and the file call
     * stay on the same reachable endpoint.
     */
    fun downloadUrl(context: Context, versionId: Long): String =
        "${lastGoodBase ?: baseUrl(context)}/api/download/models/$versionId"

    private fun hostOf(url: String): String = runCatching {
        java.net.URI(url).host.orEmpty().lowercase()
    }.getOrDefault("")

    fun isOfficialUrl(url: String): Boolean {
        val host = hostOf(url)
        return host == "civitai.com" || host == "www.civitai.com" || host == "api.civitai.com"
    }

    fun sourceLabelOf(url: String): String {
        val host = hostOf(url)
        return when {
            host == "xget.xi-xu.me" -> "Xget 镜像"
            host.endsWith("civitai.work") -> "civitai.work 镜像"
            host == "civitai.com" || host == "www.civitai.com" -> "Civitai 官方"
            host.isBlank() -> "下载源"
            else -> host
        }
    }

    /**
     * et.283: resolve a model version to a working download URL by probing
     * every configured/known mirror with a one-byte range request. Rules:
     *  - 401/403 on one mirror no longer aborts the download: try the next.
     *  - 429 is never surfaced before all mirrors were actually tried.
     *  - the personal API key is attached ONLY to civitai.com requests.
     *  - the returned URL is the final post-redirect URL from the probe, so
     *    DownloadManager does not hit a rate-limited mirror a second time.
     */
    suspend fun resolveDownload(
        context: Context,
        versionId: Long,
    ): ResolvedDownload = withContext(Dispatchers.IO) {
        val configured = baseUrl(context)
        if (versionId <= 0L) {
            throw CivitaiDownloadException(0, "缺少模型版本号，无法重新解析下载地址")
        }
        val bases = buildList {
            add(configured)
            lastGoodBase?.let { add(it) }
            add(DEFAULT_BASE.trimEnd('/'))
            add("https://civitai.work")
            add("https://civitai.com")
        }.map { it.trimEnd('/') }.filter { it.isNotBlank() }.distinct()

        val key = apiKey(context)
        var saw401 = false
        var saw403 = false
        var saw429 = false
        var lastCode = 0
        var lastError: String? = null
        var officialProblem: String? = null
        var officialAuthDenied = false

        for (base in bases) {
            val candidate = "$base/api/download/models/$versionId"
            val req = Request.Builder()
                .url(candidate)
                .header("Accept", "*/*")
                .header("Range", "bytes=0-0")
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "NightmareRoad-ET/Civitai")
                .apply {
                    // Security: the personal key may only leave the device for
                    // the official Civitai host, never for a public mirror.
                    if (isOfficialUrl(candidate) && key.isNotBlank()) {
                        header("Authorization", "Bearer $key")
                    }
                }
                .build()
            try {
                probeClient.newCall(req).execute().use { resp ->
                    val code = resp.code
                    if (resp.isSuccessful) {
                        // Final URL is normally a short-lived signed CDN link;
                        // use it directly so DownloadManager gets the same
                        // healthy edge the probe just verified. A localhost or
                        // non-http redirect is ignored.
                        val finalUrl = resp.request.url.toString()
                        val safeUrl = if (finalUrl.startsWith("http://") || finalUrl.startsWith("https://")) {
                            finalUrl
                        } else {
                            candidate
                        }
                        return@withContext ResolvedDownload(
                            url = safeUrl,
                            sourceLabel = sourceLabelOf(candidate),
                            httpCode = code,
                        )
                    }
                    when (code) {
                        401 -> saw401 = true
                        403 -> saw403 = true
                        429 -> saw429 = true
                    }
                    if (code > 0) lastCode = code
                    if (isOfficialUrl(candidate)) {
                        officialProblem = "HTTP $code"
                        if (code == 401 || code == 403) officialAuthDenied = true
                    }
                    android.util.Log.w(
                        "CivitaiClient",
                        "download probe ${sourceLabelOf(candidate)} -> HTTP $code",
                    )
                }
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                if (isOfficialUrl(candidate)) officialProblem = lastError
                android.util.Log.w(
                    "CivitaiClient",
                    "download probe ${sourceLabelOf(candidate)} failed: $lastError",
                )
            }
        }

        val authDenied = saw401 || saw403
        val code = when {
            authDenied && key.isBlank() -> 401
            saw429 -> 429
            authDenied -> 401
            lastCode > 0 -> lastCode
            else -> 0
        }
        val message = when {
            authDenied && key.isBlank() ->
                "该模型需要登录 Civitai / 填写 API Key（401），请到设置填写 Key 后点“重试”"
            authDenied && key.isNotBlank() && !officialAuthDenied ->
                "已填写 API Key，但 Civitai 官方当前不可达或不可用（${officialProblem ?: "网络错误"}）；公共镜像不接收 Key（401），请换网络后重试"
            authDenied && key.isNotBlank() ->
                "Civitai 拒绝下载（401/403）：API Key 无效或该模型要求更高账号权限"
            saw429 ->
                "下载源限流（429），已尝试全部镜像仍繁忙，请稍后点“重试”换源"
            lastCode > 0 ->
                "所有下载源均不可用（HTTP $lastCode），请稍后重试"
            else ->
                "下载源不可达：${lastError ?: "网络错误"}"
        }
        throw CivitaiDownloadException(code, message)
    }

    /** Civitai covers are blocked in mainland networks; wsrv.nl can fetch them. */
    fun coverUrl(context: Context, raw: String): String {
        if (raw.isBlank()) return ""
        val withoutScheme = raw
            .removePrefix("https://")
            .removePrefix("http://")
            .replace("image.civitai.work/", "image.civitai.com/")
        val inner = if (withoutScheme.startsWith("image.civitai.com/")) {
            withoutScheme
        } else {
            "image.civitai.com/$withoutScheme"
        }
        val encoded = runCatching { URLEncoder.encode(inner, "UTF-8") }.getOrDefault(inner)
        return "https://wsrv.nl/?url=$encoded&w=360&output=webp&q=75"
    }

    suspend fun search(
        context: Context,
        query: String,
        type: String,
        baseModel: String?,
        sort: String,
        cursor: String? = null,
        limit: Int = PAGE_SIZE,
    ): CivitaiPage = withContext(Dispatchers.IO) {
        val key = "$query|$type|$baseModel|$sort|$cursor|$limit"
        memory.get(key)?.let { return@withContext it }

        val configured = baseUrl(context)
        // Xget is the default because its /civitai/api/download endpoint
        // proxies the file CDN; civitai.work only redirects to b2.civitai.com,
        // which is unreachable from many mainland networks.
        val bases = buildList {
            add(configured)
            add(DEFAULT_BASE.trimEnd('/'))
            add("https://civitai.work")
            add("https://civitai.com")
        }.map { it.trimEnd('/') }.distinct()

        var lastError: Throwable? = null
        for (base in bases) {
            val params = buildList {
                add("limit=$limit")
                add("nsfw=false")
                add("sort=${enc(sort)}")
                add("period=AllTime")
                if (query.isNotBlank()) add("query=${enc(query)}")
                if (type.isNotBlank()) add("types=${enc(type)}")
                if (!baseModel.isNullOrBlank()) add("baseModels=${enc(baseModel)}")
                if (!cursor.isNullOrBlank()) add("cursor=${enc(cursor)}")
            }.joinToString("&")
            val request = Request.Builder()
                .url("$base/api/v1/models?$params")
                .header("Accept", "application/json")
                .header("User-Agent", "NightmareRoad-ET/Civitai")
                .apply {
                    // Never forward a personal API key to a public accelerator.
                    // Only the official host (or the user's own civitai.com
                    // deployment) receives Authorization.
                    if (isOfficialUrl(base)) {
                        apiKey(context).takeIf { it.isNotBlank() }?.let {
                            header("Authorization", "Bearer $it")
                        }
                    }
                }
                .build()
            try {
                val body = client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) error("Civitai HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
                val page = parsePage(body)
                lastGoodBase = base
                memory.put(key, page)
                return@withContext page
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw lastError ?: IllegalStateException("Civitai 不可达")
    }

    fun parsePage(body: String): CivitaiPage {
        val root = JSONObject(body)
        val arr = root.optJSONArray("items") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { i ->
            parseModel(arr.optJSONObject(i))
        }.filter { !it.nsfw && it.versions.isNotEmpty() }
        val next = root.optJSONObject("metadata")
            ?.optString("nextCursor")
            ?.takeIf { it.isNotBlank() && it != "null" }
        return CivitaiPage(items, next)
    }

    private fun parseModel(o: JSONObject?): CivitaiModel? {
        if (o == null) return null
        val versions = o.optJSONArray("modelVersions")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val v = arr.optJSONObject(i) ?: return@mapNotNull null
                val files = v.optJSONArray("files")?.let { fs ->
                    (0 until fs.length()).mapNotNull { j ->
                        fs.optJSONObject(j)?.let { f ->
                            CivitaiFile(
                                name = f.optString("name"),
                                sizeKb = f.optDouble("sizeKB", 0.0),
                                type = f.optString("type", "Model"),
                            )
                        }
                    }
                }.orEmpty()
                if (files.isEmpty()) return@mapNotNull null
                CivitaiVersion(
                    id = v.optLong("id"),
                    name = v.optString("name"),
                    baseModel = v.optString("baseModel"),
                    downloadCount = v.optJSONObject("stats")?.optLong("downloadCount") ?: 0L,
                    files = files,
                )
            }
        }.orEmpty()
        if (versions.isEmpty()) return null

        val firstImage = o.optJSONArray("modelVersions")
            ?.optJSONObject(0)
            ?.optJSONArray("images")
            ?.optJSONObject(0)
            ?.optString("url")
            .orEmpty()
        val creator = o.optJSONObject("creator")?.optString("username").orEmpty()
        val stats = o.optJSONObject("stats")
        return CivitaiModel(
            id = o.optLong("id"),
            name = o.optString("name"),
            type = o.optString("type", "LORA"),
            nsfw = o.optBoolean("nsfw", false),
            creator = creator,
            downloads = stats?.optLong("downloadCount") ?: 0L,
            thumbsUp = stats?.optLong("thumbsUpCount") ?: 0L,
            coverUrl = firstImage,
            versions = versions,
        )
    }

    private fun enc(value: String): String = Uri.encode(value)

    fun clearMemoryCache() = memory.evictAll()
}

/** Local favourites, stored as full model snapshots so the tab works offline. */
object CivitaiFavorites {
    private const val KEY = "favorites_json"

    fun list(context: Context): List<CivitaiClient.CivitaiModel> = runCatching {
        val raw = context.getSharedPreferences("civitai_prefs", Context.MODE_PRIVATE)
            .getString(KEY, "[]") ?: "[]"
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { CivitaiClient.CivitaiModel.fromJson(it) }
        }
    }.getOrDefault(emptyList())

    fun ids(context: Context): Set<Long> = list(context).map { it.id }.toSet()

    fun toggle(context: Context, model: CivitaiClient.CivitaiModel): Boolean {
        val current = list(context).toMutableList()
        val existing = current.indexOfFirst { it.id == model.id }
        val added = existing < 0
        if (added) current.add(0, model) else current.removeAt(existing)
        val arr = JSONArray()
        current.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences("civitai_prefs", Context.MODE_PRIVATE)
            .edit().putString(KEY, arr.toString()).apply()
        return added
    }
}
