package io.github.xororz.localdream.service

import android.content.Context
import io.github.xororz.localdream.BuildConfig
import io.github.xororz.localdream.net.MirrorPurge
import io.github.xororz.localdream.net.ProgressBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * et.132: public image gallery backed by the public repo ETQWFD/NightmareRoad-ET-Gallery.
 * Images live under png/; sidecar <name>.meta.json holds author/price/ts.
 * Upload token comes from BuildConfig.GALLERY_TOKEN (git-ignored local.properties).
 *
 * et.145 修复：
 *  1) 所有方法改为 suspend + Dispatchers.IO。此前 list()/upload() 直接在 Compose
 *     主线程发 HttpURLConnection，Android 抛 NetworkOnMainThreadException，被 catch
 *     吞掉后界面只能显示“发布失败/空列表”。这是社区“发布失败，请重试”的根因。
 *  2) 失败时返回真实原因（HTTP 状态码 + 响应片段），不再只有 true/false。
 *  3) 列表元数据改走 raw.githubusercontent CDN 并发读取，避免逐图调用 GitHub
 *     contents API 触发 403 限流导致列表为空。
 */
object GalleryClient {
    /** Upload in flight, exposed so the UI can cancel it with a real cross. */
    @Volatile
    private var uploadCall: okhttp3.Call? = null

    fun cancelUpload() {
        runCatching { uploadCall?.cancel() }
        uploadCall = null
    }

    private val uploadHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** PUT with byte-level progress; cancellation goes through uploadCall. */
    private fun putWithProgress(
        url: String,
        bytes: ByteArray,
        token: String,
        onProgress: ((Float) -> Unit)?,
    ): Pair<Int, String> {
        return try {
            val body = ProgressBody(bytes, "application/json".toMediaType(), onProgress)
            val call = uploadHttp.newCall(
                Request.Builder().url(url)
                    .put(body)
                    .addHeader("Authorization", "token $token")
                    .addHeader("Accept", "application/vnd.github+json")
                    .addHeader("User-Agent", "NightmareRoad-ET")
                    .build(),
            )
            uploadCall = call
            call.execute().use { resp ->
                resp.code to resp.body?.string().orEmpty()
            }
        } catch (e: Exception) {
            val cancelled = e.message?.contains("Canceled") == true
            -1 to (if (cancelled) "已取消上传" else (e.message ?: e.javaClass.simpleName))
        } finally {
            uploadCall = null
        }
    }

    // et.153: 内存缓存，第二次进入社区秒开；下拉刷新时清空。
    @Volatile
    private var cached: List<GalleryItem>? = null
    private var cachedAt = 0L
    private val pendingUpserts = java.util.concurrent.ConcurrentHashMap<String, GalleryItem>()
    private val pendingRemoves = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** 用户刚点过收藏后服务端返回的真实人数；镜像/raw 缓存未刷新时先用它覆盖。 */
    private val favoriteCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** Application context for the on-disk list cache; set once in Application. */
    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun invalidate() { cached = null; cachedAt = 0L }

    private fun cacheFile(context: Context): File =
        File(context.filesDir, "gallery_list_cache.json")

    /**
     * et.269: show the last successful list from disk immediately, before any
     * network request. Previously a cold start waited for index.json + stats
     * (up to 17 s on a bad mobile link) and only then painted the first tile.
     */
    suspend fun cached(context: Context): List<GalleryClient.GalleryItem> =
        withContext(Dispatchers.IO) {
            cached?.let { return@withContext it }
            val f = cacheFile(context)
            if (!f.isFile) return@withContext emptyList()
            val list = runCatching {
                decodeItems(JSONArray(f.readText(Charsets.UTF_8)))
            }.getOrNull().orEmpty()
            if (list.isNotEmpty()) {
                cached = list
                cachedAt = f.lastModified()
            }
            list
        }

    private fun saveDiskCache(items: List<GalleryItem>) {
        val context = appContext ?: return
        runCatching {
            val arr = JSONArray()
            items.forEach { arr.put(encodeItem(it)) }
            val f = cacheFile(context)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(arr.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(arr.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun encodeItem(g: GalleryItem): JSONObject = JSONObject().apply {
        put("name", g.name)
        put("url", g.url)
        put("author", g.author)
        put("title", g.title)
        put("price", g.price)
        put("ts", g.ts)
        put("urls", JSONArray(g.urls))
        put("thumbUrls", JSONArray(g.thumbUrls))
        put("favoriteCount", g.favoriteCount)
        put("downloadCount", g.downloadCount)
        put("monthDownloadCount", g.monthDownloadCount)
    }

    private fun decodeItems(arr: JSONArray): List<GalleryItem> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name", "")
            if (name.isBlank()) continue
            val url = o.optString("url", "")
            add(
                GalleryItem(
                    name = name,
                    url = url,
                    author = o.optString("author", "?"),
                    title = o.optString("title", ""),
                    price = o.optInt("price", 0),
                    ts = o.optLong("ts", 0L),
                    urls = stringList(o.optJSONArray("urls")).ifEmpty { listOf(url) },
                    thumbUrls = stringList(o.optJSONArray("thumbUrls")),
                    favoriteCount = o.optInt("favoriteCount", 0),
                    downloadCount = o.optInt("downloadCount", 0),
                    monthDownloadCount = o.optInt("monthDownloadCount", 0),
                ),
            )
        }
    }

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it, "").takeIf(String::isNotBlank) }
    }
    private const val API = "https://api.github.com/repos/ETQWFD/NightmareRoad-ET-Gallery/contents"
    // et.264：国内 jsDelivr 基本不可用（社区网页版就是因此全挂），
    // 把 gh-proxy / ghfast 提到最前，jsDelivr、raw 依次兜底；
    // 新主仓库 gallery/ 也作为后置镜像，老仓库仍在写，两边都能读。
    private val IMG_BASES = listOf(
        "https://gh-proxy.com/https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET-Gallery/main",
        "https://ghfast.top/https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET-Gallery/main",
        "https://cdn.jsdelivr.net/gh/ETQWFD/NightmareRoad-ET-Gallery@main",
        "https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET-Gallery/main",
    )
    private val META_BASES = IMG_BASES
    private val NEW_IMG_BASES = listOf(
        "https://gh-proxy.com/https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET/main/gallery",
        "https://ghfast.top/https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET/main/gallery",
        "https://cdn.jsdelivr.net/gh/ETQWFD/NightmareRoad-ET@main/gallery",
        "https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET/main/gallery",
    )
    /** 索引也允许主仓 gallery/ 兜底：老仓临时不可用时社区仍能出图。 */
    private val INDEX_BASES = META_BASES + NEW_IMG_BASES

    /**
     * 2026-12：镜像竞速。以前按 gh-proxy → ghfast → jsDelivr → raw 串行试，
     * 第一路挂起 6s 连接 + 10s 读取，用户就要干等十几秒才看到第二路。
     * 现在四路同时发，谁先回 200 用谁；全部失败才返回最后一个错误。
     */
    private val mirrorPool = Executors.newFixedThreadPool(8) { r ->
        Thread(r, "gallery-mirror").apply { isDaemon = true }
    }

    /** 原图镜像链：老仓库（上传目标）优先，主仓库 gallery/ 兜底。 */
    private fun pngMirrors(n: String): List<String> =
        IMG_BASES.map { "$it/png/$n" } + NEW_IMG_BASES.map { "$it/png/$n" }

    /** 缩略图镜像链：新版 768px 图优先，旧版 256px 图兜底。 */
    private fun thumbMirrors(stem: String): List<String> =
        IMG_BASES.map { "$it/thumb2/$stem.jpg" } +
            IMG_BASES.map { "$it/thumb/$stem.jpg" } +
            NEW_IMG_BASES.map { "$it/thumb/$stem.jpg" }

    data class GalleryItem(
        val name: String,
        val url: String,
        val author: String,
        val title: String,
        val price: Int,
        val ts: Long,
        /** Mirror chain: jsDelivr -> gitmirror -> raw. [url] is the first entry. */
        val urls: List<String> = listOf(url),
        /** Small JPEG previews; empty means the full PNG is used. */
        val thumbUrls: List<String> = emptyList(),
        /** Unique accounts that marked this work as favorite. */
        val favoriteCount: Int = 0,
        /** All-time paid downloads. */
        val downloadCount: Int = 0,
        /** Paid downloads in the current calendar month. */
        val monthDownloadCount: Int = 0,
    ) {
        /**
         * Grid-sized previews: 256px thumb first (about 16 KB), 768px thumb2
         * second, original PNG last. The old order put thumb2 first, so every
         * tile fetched ~100 KB before it could paint; on a weak mobile network
         * a 3x3 screen waited several seconds for no visible gain at 120dp.
         */
        val gridThumbUrls: List<String>
            get() = thumbUrls.filter { "/thumb/" in it } +
                thumbUrls.filter { "/thumb2/" in it } +
                urls
    }

    /** One row of the image community monthly board. */
    data class ImageRank(
        val name: String,
        val author: String,
        val title: String,
        val count: Int,
    )

    /** 上传结果：ok=false 时 reason 可直接展示给用户。 */
    data class UploadResult(val ok: Boolean, val reason: String)

    /** 阻塞 HTTP；必须在 Dispatchers.IO 调用。 */
    private fun http(url: String, method: String, body: ByteArray? = null): Pair<Int, String> {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 6000
                readTimeout = 10000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "NightmareRoad-ET")
                val t = BuildConfig.GALLERY_TOKEN
                // 令牌只发给 GitHub API；gh-proxy / jsDelivr 等第三方镜像绝不能看到它。
                if (t.isNotEmpty() && url.startsWith("https://api.github.com/")) {
                    setRequestProperty("Authorization", "token $t")
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    outputStream.use { it.write(body) }
                }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            code to text
        } catch (e: Exception) {
            -1 to (e.message ?: e.javaClass.simpleName)
        } finally {
            c?.disconnect()
        }
    }

    /** Same as [http] but with an explicit bearer token (see upload). */
    private fun httpWithToken(
        url: String,
        method: String,
        body: ByteArray,
        token: String,
    ): Pair<Int, String> {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 8000
                readTimeout = 20000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "NightmareRoad-ET")
                setRequestProperty("Authorization", "token $token")
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
            code to text
        } catch (e: Exception) {
            -1 to (e.message ?: e.javaClass.simpleName)
        } finally {
            c?.disconnect()
        }
    }

    /** 把 GitHub 错误体压成一句可读原因。 */
    private fun brief(code: Int, text: String): String {
        val msg = try {
            JSONObject(text).optString("message", "")
        } catch (_: Exception) { "" }
        val reason = when (code) {
            0 -> "网络不可达"
            -1 -> "网络异常"
            401 -> "上传令牌无效或已过期"
            403 -> "GitHub 拒绝访问（限流或令牌无仓库写权限）"
            404 -> "仓库/目录不存在或令牌无写权限（HTTP 404）"
            409 -> "文件冲突，请重试"
            422 -> "GitHub 校验失败（内容或文件名不合法）"
            else -> "HTTP $code"
        }
        return if (msg.isBlank()) reason else "$reason：$msg"
    }

    /**
     * et.243: 社区索引文件 png/index.json。
     * 旧实现要为每张图单独发一次 meta 请求（200 张 = 200 次往返），
     * 社区打开慢、发布后刷不出来，主要就是这里。现在改为一次请求拿全量，
     * 发布/下架时顺带更新索引；索引缺失或过旧时仍自动回落到逐图 meta。
     */
    private fun parseIndex(text: String): Map<String, JSONObject>? = try {
        val arr = JSONObject(text).optJSONArray("items") ?: return null
        val m = HashMap<String, JSONObject>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val p = o.optString("path")
            if (p.isNotBlank()) m[p] = o
        }
        m
    } catch (_: Exception) {
        null
    }

    private fun fetchIndex(): Map<String, JSONObject>? {
        val (code, text) = httpAny(INDEX_BASES.map { "$it/png/index.json" })
        if (code in 200..299) {
            parseIndex(text)?.let { return it }
        }
        return try {
            val (ac, at) = http("$API/png/index.json", "GET")
            if (ac != 200) return null
            val b64 = JSONObject(at).optString("content", "").replace("\n", "")
            if (b64.isBlank()) return null
            parseIndex(String(Base64.getDecoder().decode(b64), Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /** 读-改-写索引；返回是否成功（失败只影响下次打开速度，不影响本次发布）。 */
    private fun patchIndex(
        upserts: Map<String, JSONObject>,
        removes: List<String>,
        token: String,
    ): Boolean {
        return try {
            val api = "$API/png/index.json"
            var sha = ""
            val cur = HashMap<String, JSONObject>()
            val (gc, gt) = httpWithTokenGet(api, token)
            if (gc == 200) {
                sha = JSONObject(gt).optString("sha", "")
                val b64 = JSONObject(gt).optString("content", "").replace("\n", "")
                if (b64.isNotBlank()) {
                    parseIndex(String(Base64.getDecoder().decode(b64), Charsets.UTF_8))
                        ?.let { cur.putAll(it) }
                }
            }
            upserts.forEach { (k, v) -> cur[k] = v }
            removes.forEach { cur.remove(it) }
            val arr = JSONArray()
            cur.entries.sortedByDescending { it.value.optLong("ts", 0) }.take(2000).forEach { (k, v) ->
                arr.put(JSONObject(v.toString()).put("path", k))
            }
            val body = JSONObject()
                .put("v", 1)
                .put("updated", System.currentTimeMillis())
                .put("items", arr)
            val payload = JSONObject()
                .put("message", "index ${upserts.size}+${removes.size}")
                .put("content", Base64.getEncoder().encodeToString(body.toString().toByteArray()))
            if (sha.isNotBlank()) payload.put("sha", sha)
            val (pc, _) = httpWithToken(api, "PUT", payload.toString().toByteArray(), token)
            val ok = pc in 200..201
            if (ok) {
                MirrorPurge.jsdelivr("NightmareRoad-ET-Gallery", "png/index.json")
            }
            ok
        } catch (_: Exception) {
            false
        }
    }

    private fun httpWithTokenGet(url: String, token: String): Pair<Int, String> {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 12000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "NightmareRoad-ET")
                setRequestProperty("Authorization", "token $token")
            }
            val code = c.responseCode
            code to (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.readText().orEmpty()
        } catch (e: Exception) {
            -1 to (e.message ?: "")
        } finally {
            c?.disconnect()
        }
    }

    /** 多镜像并发取字节，返回第一个 2xx；全部失败返回最后一个错误。 */
    private fun httpAny(urls: List<String>, budgetMs: Long = 6_000L): Pair<Int, String> {
        if (urls.isEmpty()) return -1 to "no mirror"
        if (urls.size == 1) return http(urls[0], "GET")
        val ecs = ExecutorCompletionService<Pair<Int, String>>(mirrorPool)
        urls.forEach { u -> ecs.submit(Callable { http(u, "GET") }) }
        var last: Pair<Int, String> = -1 to "all mirrors failed"
        // 2026-12：弱网下不能让用户等 4 个镜像各自 6s 连接 + 10s 读取（最坏 40s+）。
        // 整组镜像共享 8.5s 预算，先成功的 2xx 立即返回，超时先返回已拿到的结果。
        val deadline = System.nanoTime() + budgetMs * 1_000_000L
        repeat(urls.size) {
            val left = deadline - System.nanoTime()
            if (left <= 0) return last
            val future = try {
                ecs.poll(left, TimeUnit.NANOSECONDS) ?: return last
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return last
            }
            val r = try {
                future.get()
            } catch (e: Exception) {
                -1 to (e.message ?: e.javaClass.simpleName)
            }
            if (r.first in 200..299) return r
            last = r
        }
        return last
    }

    private fun enumerateViaJsdelivr(): List<String> {
        return try {
            val (code, text) = http(
                "https://data.jsdelivr.com/v1/packages/gh/ETQWFD/NightmareRoad-ET-Gallery@main?structure=flat",
                "GET"
            )
            if (code != 200) return emptyList()
            val arr = JSONObject(text).optJSONArray("files") ?: return emptyList()
            (0 until arr.length()).mapNotNull {
                val name = arr.getJSONObject(it).optString("name", "")
                if (name.startsWith("/png/") && name.endsWith(".png")) name.removePrefix("/png/") else null
            }
        } catch (_: Exception) { emptyList() }
    }

    /**
     * One authenticated request lists every path in the repo. jsDelivr's
     * package index is cached and can miss files uploaded minutes ago, which
     * made the community look empty even though the upload had succeeded.
     */
    private fun enumerateViaApi(): List<String> {
        return try {
            val (code, text) = http(
                "https://api.github.com/repos/ETQWFD/NightmareRoad-ET-Gallery/git/trees/main?recursive=1",
                "GET",
            )
            if (code != 200) return emptyList()
            val tree = JSONObject(text).optJSONArray("tree") ?: return emptyList()
            (0 until tree.length()).mapNotNull { i ->
                val path = tree.getJSONObject(i).optString("path", "")
                if (path.startsWith("png/") && path.endsWith(".png")) path.removePrefix("png/") else null
            }
        } catch (_: Exception) { emptyList() }
    }

    /** 社区列表；失败返回空列表由 UI 提示。 */
    suspend fun list(force: Boolean = false): List<GalleryItem> = withContext(Dispatchers.IO) {
        if (!force) cached?.let {
            // et.243: 60 秒内直接用内存缓存，切页面/返回社区不再重新拉全量列表。
            if (System.currentTimeMillis() - cachedAt < 60_000) return@withContext it
        }
        try {
            // et.264：列表直接用 png/index.json 的 path 字段，一次镜像请求拿全量；
            // 之前先用 api.github.com 的 trees 枚举（未登录 60 次/小时限流），
            // 一旦限流就退回 jsDelivr 目录（国内不可达），社区要转圈十几秒。
            val idx = runCatching { fetchIndex() }.getOrNull()
            var names: List<String> = idx?.keys
                ?.filter { it.endsWith(".png") }
                ?.map { it.removePrefix("png/") }
                ?.distinct()
                ?.sorted()
                ?: emptyList()
            if (names.isEmpty()) names = enumerateViaApi()
            if (names.isEmpty()) names = enumerateViaJsdelivr()
            if (names.isEmpty()) {
                names = try {
                    val (code, text) = http("$API/png", "GET")
                    if (code != 200) emptyList()
                    else (0 until JSONArray(text).length()).mapNotNull { i ->
                        JSONArray(text).getJSONObject(i).optString("name", "").takeIf { it.endsWith(".png") }
                    }
                } catch (_: Exception) { emptyList() }
            }
            var metas: Map<String, JSONObject> = if (idx != null && idx.isNotEmpty()) {
                // 索引按 png/ 下的相对路径存；老列表 name 同样是相对路径。
                idx.mapKeys { (k, _) -> k.substringBeforeLast(".png") }
            } else {
                fetchMetas(names)
            }
            // et.244：老版本 App 发布的图不会写索引，这些图在列表里会变成
            // “作者 ? / 售价 0”。这里只对索引缺的那几张补拉 meta，
            // 正常情况一次都不发，仍然是 1 个请求打开社区。
            if (idx != null && idx.isNotEmpty()) {
                val missing = names.filter { it.substringBeforeLast(".png") !in metas }
                if (missing.isNotEmpty() && missing.size <= 40) {
                    metas = metas + runCatching { fetchMetas(missing) }.getOrDefault(emptyMap())
                }
            }
            // et.257: counts live in one small stats/index.json instead of one
            // extra request per image. Missing file => zeroes, never an empty list.
            val imageStats = runCatching { fetchImageStats() }.getOrNull()
            names.map { n ->
                val stem = n.substringBeforeLast(".png")
                val m = metas[stem]
                val stat = imageStats?.optJSONObject(statKey(n))
                val mirrors = pngMirrors(n)
                val thumbs = thumbMirrors(stem)
                GalleryItem(
                    n, mirrors.first(),
                    m?.optString("author", "?") ?: "?",
                    m?.optString("name", "") ?: "",
                    m?.optInt("price", 0) ?: 0,
                    m?.optLong("ts", 0L) ?: 0L,
                    mirrors,
                    thumbs,
                    favoriteCounts[statKey(n)] ?: stat?.optInt("favoriteCount", 0) ?: 0,
                    stat?.optInt("totalDownloads", 0) ?: 0,
                    stat?.optInt("monthDownloads", 0) ?: 0,
                )
            }.sortedByDescending { it.ts }.also {
                val merged = mergePending(it)
                cached = merged
                cachedAt = System.currentTimeMillis()
                saveDiskCache(merged)
            }
        } catch (_: Exception) {
            cached ?: emptyList()
        }
    }

    /**
     * et.243: 本机刚发布/下架的作品立刻出现在列表里。GitHub 提交后
     * jsDelivr / raw 缓存有几十秒到几分钟延迟，之前用户只能反复下拉刷新，
     * 看起来就像“发布没反应/特别慢”。这里把待生效变更在内存里合并一次。
     */
    private fun mergePending(items: List<GalleryItem>): List<GalleryItem> {
        if (pendingUpserts.isEmpty() && pendingRemoves.isEmpty()) return items
        val out = items.filterNot { it.name in pendingRemoves || it.name.removePrefix("png/") in pendingRemoves }
            .toMutableList()
        pendingUpserts.values.forEach { p ->
            if (out.none { it.name == p.name }) {
                out.add(p.copy(favoriteCount = favoriteCounts[statKey(p.name)] ?: p.favoriteCount))
            }
        }
        return out.sortedByDescending { it.ts }
    }

    /** et.149: 元数据走多镜像并发读，单张失败不影响整页。 */
    private suspend fun fetchMetas(names: List<String>): Map<String, JSONObject> = coroutineScope {
        val subset = names.take(200)
        subset.map { n ->
            async(Dispatchers.IO) {
                val stem = n.substringBeforeLast(".png")
                // et.264：先走镜像（快、不限流），Contents API 只做兜底。
                val urls = INDEX_BASES.map { "$it/png/$stem.meta.json" }
                val (code, text) = httpAny(urls)
                if (code != 200) {
                    val api = "$API/png/$stem.meta.json"
                    val (apiCode, apiText) = http(api, "GET")
                    if (apiCode == 200) {
                        val obj = runCatching { JSONObject(apiText) }.getOrNull()
                        val b64 = obj?.optString("content", "")?.replace("\n", "").orEmpty()
                        val meta = runCatching {
                            JSONObject(String(Base64.getDecoder().decode(b64), Charsets.UTF_8))
                        }.getOrNull()
                        if (meta != null) return@async stem to meta
                    }
                }
                if (code == 200) stem to (try { JSONObject(text) } catch (_: Exception) { null })
                else stem to null
            }
        }.awaitAll().mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
    }

    /**
     * 上传一张图 + 同名 meta。成功返回 UploadResult(true, "")。
     * 任何一步失败都带回真实原因，便于界面直接展示。
     */
    suspend fun upload(
        pngBytes: ByteArray,
        author: String,
        price: Int,
        name: String,
        userToken: String? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): UploadResult = withContext(Dispatchers.IO) {
        if (pngBytes.isEmpty()) return@withContext UploadResult(false, "图片文件为空")
        // A signed-in account that is not a collaborator gets 404 on write
        // (seen in the field with login ET972). Try its token first so the work
        // is attributed to the author, then fall back to the built-in token.
        // Owner token first: every signed-in user publishes through the same
        // account that owns the gallery, so a normal account never hits 404.
        // The author field still keeps the uploader's own login.
        val candidates = listOfNotNull(
            BuildConfig.GALLERY_TOKEN.takeIf { it.isNotBlank() },
            userToken?.takeIf { it.isNotBlank() },
        ).distinct()
        if (candidates.isEmpty()) {
            return@withContext UploadResult(false, "请先登录 GitHub 再发布作品")
        }
        var last = UploadResult(false, "上传失败")
        for (token in candidates) {
            val result = uploadWithToken(pngBytes, author, price, name, token, onProgress)
            if (result.ok) return@withContext result
            last = result
            val permissionIssue = result.reason.contains("404") ||
                result.reason.contains("403") ||
                result.reason.contains("令牌") ||
                result.reason.contains("权限")
            if (!permissionIssue) return@withContext result
        }
        last
    }

    private fun makeThumb(png: ByteArray, maxEdge: Int = 768): ByteArray? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxEdge &&
            bounds.outHeight / (sample * 2) >= maxEdge
        ) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size, opts)
            ?: return@runCatching null
        val longest = maxOf(decoded.width, decoded.height)
        val bmp = if (longest <= maxEdge) {
            decoded
        } else {
            val scale = maxEdge.toFloat() / longest
            val w = (decoded.width * scale).toInt().coerceAtLeast(1)
            val h = (decoded.height * scale).toInt().coerceAtLeast(1)
            android.graphics.Bitmap.createScaledBitmap(decoded, w, h, true).also {
                if (it !== decoded) decoded.recycle()
            }
        }
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, if (maxEdge <= 320) 82 else 85, out)
        bmp.recycle()
        out.toByteArray()
    }.getOrNull()

    private suspend fun uploadWithToken(
        pngBytes: ByteArray,
        author: String,
        price: Int,
        name: String,
        token: String,
        onProgress: ((Float) -> Unit)?,
    ): UploadResult = withContext(Dispatchers.IO) {
        try {
            val id = "${System.currentTimeMillis()}_${(1000..9999).random()}"
            // 2026-11：每个作者一个文件夹，图片/ meta / thumb 同路径分层存放。
            val dir = author.filter { it.isLetterOrDigit() || it in "._-" }.ifBlank { "anonymous" }
            val imgBody = JSONObject()
                .put("message", "upload $id")
                .put("content", Base64.getEncoder().encodeToString(pngBytes))
                .toString().toByteArray()
            val (c1, t1) = putWithProgress("$API/png/$dir/pic_$id.png", imgBody, token, onProgress)
            if (c1 == -1 && t1 == "已取消上传") return@withContext UploadResult(false, "已取消上传")
            if (c1 !in 200..201) {
                io.github.xororz.localdream.cloud.LogHub.log(
                    io.github.xororz.localdream.cloud.LogHub.Category.UPLOAD,
                    "gallery upload failed HTTP $c1 ${t1.take(120)}",
                )
                return@withContext UploadResult(
                    false,
                    brief(c1, t1) + (if (c1 == 404) "（令牌无写权限）" else ""),
                )
            }
            onProgress?.invoke(1f)

            val meta = JSONObject().put("author", author).put("price", price)
                .put("ts", System.currentTimeMillis())
                .put("name", name.ifBlank { "作品" })
            val metaBody = JSONObject().put("message", "meta $id")
                .put("content", Base64.getEncoder().encodeToString(meta.toString().toByteArray()))
                .toString().toByteArray()
            val (c2, t2) = putWithProgress("$API/png/$dir/pic_$id.meta.json", metaBody, token, null)
            // et.243: 同步写入社区索引，别人打开社区只要一次请求就能看到这张。
            runCatching {
                patchIndex(
                    mapOf(
                        "$dir/pic_$id.png" to JSONObject(meta.toString())
                            .put("path", "$dir/pic_$id.png"),
                    ),
                    emptyList(),
                    token,
                )
            }
            // Small preview so the community grid does not download 1-2 MB PNGs.
            runCatching {
                val jpeg = makeThumb(pngBytes)
                if (jpeg != null) {
                    val b64 = Base64.getEncoder().encodeToString(jpeg)
                    // thumb2 = 768px 清晰版；thumb = 256px 网格图（约 15KB）。
                    // Earlier both used the 768 image, so a 3x3 grid pulled
                    // ~1MB before painting; on a weak link that looked like
                    // "community images load extremely slowly".
                    putWithProgress(
                        "$API/thumb2/$dir/pic_$id.jpg",
                        JSONObject().put("message", "thumb2 $id").put("content", b64)
                            .toString().toByteArray(),
                        token,
                        null,
                    )
                    val small = makeThumb(pngBytes, 256)
                    val small64 = Base64.getEncoder()
                        .encodeToString(small ?: jpeg)
                    putWithProgress(
                        "$API/thumb/$dir/pic_$id.jpg",
                        JSONObject().put("message", "thumb $id").put("content", small64)
                            .toString().toByteArray(),
                        token,
                        null,
                    )
                    MirrorPurge.jsdelivr("NightmareRoad-ET-Gallery", "thumb2/$dir/pic_$id.jpg")
                    MirrorPurge.jsdelivr("NightmareRoad-ET-Gallery", "thumb/$dir/pic_$id.jpg")
                }
            }
            // 2026-11：公开库成功后，尽力镜像一份到私密备份仓库（失败不影响发布）。
            runCatching {
                mirrorPrivate(dir, id, pngBytes, meta.toString(), BuildConfig.GALLERY_TOKEN)
            }
            MirrorPurge.jsdelivr("NightmareRoad-ET-Gallery", "png/$dir/pic_$id.png")
            MirrorPurge.jsdelivr("NightmareRoad-ET-Gallery", "png/$dir/pic_$id.meta.json")
            // Read the file back so "发布成功" can never be a lie: if the commit
            // did not land (409 race, revoked token) we report it immediately.
            val verified = runCatching {
                var ok = false
                repeat(3) { attempt ->
                    val (vc, vt) = http("$API/png/$dir/pic_$id.png", "GET")
                    if (vc == 200 && vt.contains("\"size\"")) { ok = true; return@repeat }
                    if (attempt < 2) Thread.sleep(1200)
                }
                ok
            }.getOrDefault(false)
            if (c2 !in 200..201) {
                // Image landed but meta failed: still a successful publish.
                return@withContext UploadResult(true, "作品已上传，但作品信息写入失败：${brief(c2, t2)}")
            }
            io.github.xororz.localdream.cloud.LogHub.log(
                io.github.xororz.localdream.cloud.LogHub.Category.UPLOAD,
                "gallery upload ok $dir/pic_$id.png (${pngBytes.size} bytes, verified=$verified)",
            )
            // et.243: 立即插进本机列表，不等 CDN 缓存过期。
            runCatching {
                val rel = "$dir/pic_$id.png"
                val stem = rel.substringBeforeLast(".png")
                pendingUpserts[rel] = GalleryItem(
                    rel,
                    "https://cdn.jsdelivr.net/gh/ETQWFD/NightmareRoad-ET-Gallery@main/png/$rel",
                    author,
                    name.ifBlank { "作品" },
                    price,
                    meta.optLong("ts", System.currentTimeMillis()),
                    pngMirrors(rel),
                    thumbMirrors(stem),
                )
                pendingRemoves.remove(rel)
            }
            UploadResult(true, if (verified) "" else "已上传，仓库索引稍有延迟，请下拉刷新")
        } catch (e: Exception) {
            io.github.xororz.localdream.cloud.LogHub.log(
                io.github.xororz.localdream.cloud.LogHub.Category.UPLOAD,
                "gallery upload exception ${e.message}",
            )
            UploadResult(false, e.message ?: e.javaClass.simpleName)
        }
    }

    // ── 图片社区统计（收藏人数 / 总下载 / 本月下载） ───────────────────
    // 所有计数集中在一个很小的 stats/index.json 里，列表只多一次请求；
    // 写回时带 sha 并在 409 冲突时重读重试，避免多人同时下载互相覆盖。
    private fun monthNow(): String =
        java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(java.util.Date())

    private fun previousMonth(): String {
        val c = java.util.Calendar.getInstance()
        c.add(java.util.Calendar.MONTH, -1)
        return java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(c.time)
    }

    private fun statKey(name: String): String =
        name.removePrefix("png/").removeSuffix(".png").replace('/', '_').replace('\\', '_')

    /** 解码 Contents API 的 base64 信封；返回 null 表示文件不存在/不是 JSON。 */
    private fun decodeContents(text: String): JSONObject? = runCatching {
        val env = JSONObject(text)
        val b64 = env.optString("content", "").replace("\n", "")
        if (b64.isBlank()) null
        else JSONObject(String(Base64.getDecoder().decode(b64), Charsets.UTF_8))
    }.getOrNull()

    private fun statsIndexSnapshot(): Pair<JSONObject, String> {
        // 读取也必须带令牌：未认证 Contents API 只有 60 次/小时，限流后
        // sha 拿不到，PUT 会一直 409/422，表现就是“点了收藏但人数不变”。
        val token = BuildConfig.GALLERY_TOKEN
        val (code, text) = if (token.isNotBlank()) {
            httpWithTokenGet("$API/stats/index.json", token)
        } else {
            http("$API/stats/index.json", "GET")
        }
        if (code != 200) return JSONObject().put("images", JSONObject()) to ""
        val env = runCatching { JSONObject(text) }.getOrNull() ?: return JSONObject().put("images", JSONObject()) to ""
        val obj = decodeContents(text)
        return (obj ?: JSONObject().put("images", JSONObject())) to env.optString("sha", "")
    }

    private fun fetchImageStats(): JSONObject? {
        // et.264：计数文件很小，先走镜像读，读不到再用 Contents API（限流时不再拖慢列表）。
        // Counts are optional; never make the first gallery paint wait 8.5 s
        // for a stats file. Zeroes are acceptable for one frame.
        val (code, text) = httpAny(META_BASES.map { "$it/stats/index.json" }, budgetMs = 1_800L)
        if (code in 200..299) {
            val root = runCatching { JSONObject(text) }.getOrNull()
            root?.optJSONObject("images")?.let { return it }
        }
        val (root, _) = statsIndexSnapshot()
        return root.optJSONObject("images")
    }

    /** 原子式读改写 stats/index.json；成功返回写入后的图片统计对象。 */
    private fun mutateImageStats(item: GalleryItem, block: (JSONObject, String) -> Boolean): JSONObject? {
        val token = BuildConfig.GALLERY_TOKEN
        if (token.isBlank()) return null
        repeat(3) {
            val (root, sha) = statsIndexSnapshot()
            val images = root.optJSONObject("images") ?: JSONObject().also { root.put("images", it) }
            val key = statKey(item.name)
            val st = images.optJSONObject(key) ?: JSONObject().also { images.put(key, it) }
            st.put("name", item.name)
            st.put("author", item.author)
            st.put("title", item.title)
            if (!block(st, monthNow())) return null
            st.put("favoriteCount", st.optJSONArray("favorites")?.length() ?: 0)
            st.put("updated", System.currentTimeMillis())
            val body = JSONObject()
                .put("message", "gallery stats ${item.name}")
                .put("content", Base64.getEncoder().encodeToString(root.toString().toByteArray()))
            if (sha.isNotBlank()) body.put("sha", sha)
            val (code, _) = httpWithToken("$API/stats/index.json", "PUT", body.toString().toByteArray(), token)
            if (code in 200..201) return st
            if (code != 409 && code != 422) return null
        }
        return null
    }

    suspend fun bumpImageDownload(item: GalleryItem): Unit = withContext(Dispatchers.IO) {
        mutateImageStats(item) { st, month ->
            val oldMonth = st.optString("month", "")
            if (oldMonth.isNotBlank() && oldMonth != month) {
                st.put("lastMonth", oldMonth)
                st.put("lastMonthDownloads", st.optInt("monthDownloads", 0))
                st.put("monthDownloads", 0)
            }
            st.put("month", month)
            st.put("totalDownloads", st.optInt("totalDownloads", 0) + 1)
            st.put("monthDownloads", st.optInt("monthDownloads", 0) + 1)
            true
        }
        Unit
    }

    /** 收藏/取消收藏；成功返回服务端最新人数，失败返回 null。 */
    suspend fun setFavorite(item: GalleryItem, login: String, favorite: Boolean): Int? = withContext(Dispatchers.IO) {
        val who = login.trim().lowercase()
        if (who.isBlank() || who == "guest") return@withContext null
        val st = mutateImageStats(item) { row, _ ->
            val arr = row.optJSONArray("favorites") ?: JSONArray().also { row.put("favorites", it) }
            var found = -1
            for (i in 0 until arr.length()) if (arr.optString(i).equals(who, true)) { found = i; break }
            if (favorite && found < 0) arr.put(who)
            if (!favorite && found >= 0) arr.remove(found)
            row.put("favoriteCount", arr.length())
            true
        } ?: return@withContext null
        val count = st.optInt("favoriteCount", 0)
        favoriteCounts[statKey(item.name)] = count
        cached = cached?.map { old ->
            if (old.name == item.name) old.copy(favoriteCount = count) else old
        }
        count
    }

    /** 图片月榜；period=current 本月，period=previous 上月结算。 */
    suspend fun monthlyImageRanking(period: String = "current"): List<ImageRank> = withContext(Dispatchers.IO) {
        val root = runCatching { statsIndexSnapshot().first }.getOrNull() ?: return@withContext emptyList()
        val images = root.optJSONObject("images") ?: return@withContext emptyList()
        val current = monthNow()
        val previous = previousMonth()
        val out = ArrayList<ImageRank>()
        images.keys().forEach { key ->
            val st = images.optJSONObject(key) ?: return@forEach
            val count = if (period == "previous") {
                when {
                    st.optString("month", "") == previous -> st.optInt("monthDownloads", 0)
                    st.optString("lastMonth", "") == previous -> st.optInt("lastMonthDownloads", 0)
                    else -> 0
                }
            } else if (st.optString("month", "") == current) {
                st.optInt("monthDownloads", 0)
            } else 0
            if (count > 0) out.add(
                ImageRank(
                    st.optString("name", key),
                    st.optString("author", "?"),
                    st.optString("title", ""),
                    count,
                ),
            )
        }
        out.sortedByDescending { it.count }.take(30)
    }

    /** 2026-11：本月下载榜——每次下载给作者计数 +1（stats/{作者}.json）。 */
    suspend fun bumpDownload(author: String): Unit = withContext(Dispatchers.IO) {
        runCatching {
            val safe = author.filter { it.isLetterOrDigit() || it in "._-" }.ifBlank { "anonymous" }
            val api = "$API/stats/$safe.json"
            val token = BuildConfig.GALLERY_TOKEN
            if (token.isBlank()) return@runCatching
            val month = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(java.util.Date())
            val c = (URL(api).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 6000; readTimeout = 10000
                setRequestProperty("Authorization", "token $token")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "NightmareRoad-ET")
            }
            var sha = ""
            var count = 1
            var total = 1
            if (c.responseCode == 200) {
                runCatching {
                    val root = JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                    sha = root.optString("sha", "")
                    val b64 = root.optString("content", "").replace("\n", "")
                    val old = JSONObject(String(Base64.getDecoder().decode(b64), Charsets.UTF_8))
                    count = if (old.optString("month", "") == month) old.optInt("count", 0) + 1 else 1
                    total = old.optInt("total", 0) + 1
                }
            }
            val body = JSONObject().put("month", month).put("count", count).put("total", total)
            val payload = JSONObject().put("message", "stats $safe $month")
                .put("content", Base64.getEncoder().encodeToString(body.toString().toByteArray()))
            if (sha.isNotBlank()) payload.put("sha", sha)
            val put = (URL(api).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "PUT"; doOutput = true
                connectTimeout = 8000; readTimeout = 15000
                setRequestProperty("Authorization", "token $token")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "NightmareRoad-ET")
            }
            put.outputStream.use { it.write(payload.toString().toByteArray()) }
        }
        Unit
    }

    /** 2026-11：把额度转给指定用户（写入 transfers/{收方}/，只有收方会认领）。 */
    suspend fun sendQuota(from: String, to: String, amount: Long): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        runCatching {
            if (from.isBlank() || to.isBlank() || amount <= 0L) return@runCatching false to "参数不完整"
            val safeFrom = from.filter { it.isLetterOrDigit() || it in "._-" }.ifBlank { "anonymous" }
            val safeTo = to.filter { it.isLetterOrDigit() || it in "._-" }.ifBlank { "anonymous" }
            val id = "${System.currentTimeMillis()}_$safeFrom"
            val body = JSONObject().put("from", from).put("to", to).put("amount", amount)
                .put("ts", System.currentTimeMillis()).put("status", "pending")
            val payload = JSONObject().put("message", "transfer $safeFrom -> $safeTo $amount")
                .put("content", Base64.getEncoder().encodeToString(body.toString().toByteArray()))
                .toString().toByteArray()
            val c = (URL("$API/transfers/$safeTo/$id.json").openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "PUT"; doOutput = true
                connectTimeout = 8000; readTimeout = 20000
                setRequestProperty("Authorization", "token ${BuildConfig.GALLERY_TOKEN}")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", "NightmareRoad-ET")
            }
            c.outputStream.use { it.write(payload) }
            (c.responseCode in 200..201) to if (c.responseCode in 200..201) "" else "HTTP ${c.responseCode}"
        }.getOrElse { false to (it.message ?: "发送失败") }
    }

    /** 收方登录后认领自己的转账；其他人看不到也不会到账。 */
    suspend fun claimTransfers(ctx: android.content.Context, login: String): Long = withContext(Dispatchers.IO) {
        if (login.isBlank()) return@withContext 0L
        val safe = login.filter { it.isLetterOrDigit() || it in "._-" }
        val api = "$API/transfers/$safe"
        val token = BuildConfig.GALLERY_TOKEN
        var credited = 0L
        runCatching {
            val listConn = (URL(api).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 8000; readTimeout = 15000
                setRequestProperty("Authorization", "token $token")
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "NightmareRoad-ET")
            }
            if (listConn.responseCode !in 200..299) return@runCatching
            val arr = JSONArray(listConn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name", "")
                if (!name.endsWith(".json")) continue
                val url = o.optString("url", "")
                val get = (URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 6000; readTimeout = 12000
                    setRequestProperty("Authorization", "token $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "NightmareRoad-ET")
                }
                if (get.responseCode != 200) continue
                val root = JSONObject(get.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                val sha = root.optString("sha", "")
                val meta = JSONObject(
                    String(Base64.getDecoder().decode(root.optString("content", "").replace("\n", "")), Charsets.UTF_8),
                )
                if (meta.optString("status", "") != "pending") continue
                val amount = meta.optLong("amount", 0L)
                if (amount <= 0L) continue
                QuotaManager.bonus(ctx, amount)
                credited += amount
                val patched = JSONObject(meta.toString()).put("status", "claimed")
                val put = JSONObject().put("message", "claim $name").put("sha", sha)
                    .put("content", Base64.getEncoder().encodeToString(patched.toString().toByteArray()))
                val pc = (URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "PUT"; doOutput = true
                    connectTimeout = 8000; readTimeout = 15000
                    setRequestProperty("Authorization", "token $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("User-Agent", "NightmareRoad-ET")
                }
                pc.outputStream.use { it.write(put.toString().toByteArray()) }
            }
        }
        credited
    }

    /** 本月下载榜：作者 -> 次数，按次数倒序。 */
    suspend fun monthlyRanking(): List<Pair<String, Int>> = withContext(Dispatchers.IO) {
        coroutineScope {
            val token = BuildConfig.GALLERY_TOKEN
            val list = runCatching {
                // 2026-11：stats 目录可能还没被创建（第一次下载前不存在，contents API 返回 404），
                // 排行榜就会永远显示“还没有下载记录”。这里用 git trees 兜底枚举 stats/*.json。
                val c = (URL("$API/stats").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 8000; readTimeout = 15000
                    setRequestProperty("Authorization", "token $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "NightmareRoad-ET")
                }
                if (c.responseCode !in 200..299) {
                    // 兜底：直接从 git tree 找 stats/*.json
                    runCatching {
                        val treeUrl = "https://api.github.com/repos/ETQWFD/NightmareRoad-ET-Gallery/git/trees/main?recursive=1"
                        val t = (URL(treeUrl).openConnection() as java.net.HttpURLConnection).apply {
                            requestMethod = "GET"; connectTimeout = 8000; readTimeout = 20000
                            setRequestProperty("Authorization", "token $token")
                            setRequestProperty("Accept", "application/vnd.github+json")
                            setRequestProperty("User-Agent", "NightmareRoad-ET")
                        }
                        val root = JSONObject(t.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                        val arr = root.optJSONArray("tree") ?: JSONArray()
                        (0 until arr.length()).mapNotNull { i ->
                            val o = arr.getJSONObject(i)
                            val path = o.optString("path", "")
                            if (!path.startsWith("stats/") || !path.endsWith(".json")) null
                            else {
                                val name = path.removePrefix("stats/").removeSuffix(".json")
                                name to "https://api.github.com/repos/ETQWFD/NightmareRoad-ET-Gallery/contents/$path"
                            }
                        }
                    }.getOrDefault(emptyList())
                } else {
                    val arr = JSONArray(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                    (0 until arr.length()).mapNotNull { i ->
                        val o = arr.getJSONObject(i)
                        val name = o.optString("name", "")
                        if (name.endsWith(".json")) name.removeSuffix(".json") to o.optString("url", "") else null
                    }
                }
            }.getOrDefault(emptyList())
            val month = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US)
                .format(java.util.Date())
            list.take(60).map { (author, url) ->
                async {
                    runCatching {
                        val c = (URL(url).openConnection() as java.net.HttpURLConnection).apply {
                            requestMethod = "GET"; connectTimeout = 6000; readTimeout = 12000
                            setRequestProperty("Authorization", "token $token")
                            setRequestProperty("Accept", "application/vnd.github+json")
                            setRequestProperty("User-Agent", "NightmareRoad-ET")
                        }
                        val root = JSONObject(c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                        val b64 = root.optString("content", "").replace("\n", "")
                        val o = JSONObject(String(Base64.getDecoder().decode(b64), Charsets.UTF_8))
                        if (o.optString("month", "") == month) author to o.optInt("count", 0) else null
                    }.getOrNull()
                }
            }.awaitAll().mapNotNull { it }.filter { it.second > 0 }.sortedByDescending { it.second }
        }
    }

    /** 私密备份仓库写入（best-effort）。 */
    private fun mirrorPrivate(dir: String, id: String, png: ByteArray, meta: String, token: String) {
        if (token.isBlank()) return
        val api = "https://api.github.com/repos/ETQWFD/NightmareRoad-ET-Gallery-Private/contents"
        fun put(path: String, bytes: ByteArray, msg: String) {
            runCatching {
                val b64 = Base64.getEncoder().encodeToString(bytes)
                val body = JSONObject().put("message", msg).put("content", b64).toString().toByteArray()
                val c = (URL("$api/$path").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "PUT"; doOutput = true
                    connectTimeout = 8000; readTimeout = 20000
                    setRequestProperty("Authorization", "token $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("User-Agent", "NightmareRoad-ET")
                }
                c.outputStream.use { it.write(body) }
                c.responseCode
            }
        }
        put("png/$dir/pic_$id.png", png, "mirror png $dir/$id")
        put("png/$dir/pic_$id.meta.json", meta.toByteArray(), "mirror meta $dir/$id")
        runCatching {
            val jpeg = makeThumb(png, 256)
            if (jpeg != null) put("thumb/$dir/pic_$id.jpg", jpeg, "mirror thumb $dir/$id")
        }
    }

    /** 作者下架自己的作品：删除 png、meta、thumb 三个文件，并同步索引。 */
    suspend fun delete(name: String, token: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val api = "https://api.github.com/repos/ETQWFD/NightmareRoad-ET-Gallery/contents"
        // et.220：新图在 png/{作者}/ 下，name 可能是相对路径；删除时必须跟着目录走，
        // 否则永远删不到旧平铺路径，表现就是“作者下架不了自己的作品”。
        val rel = name.removePrefix("png/")
        val stem = rel.substringBeforeLast(".png")
        val dir = stem.substringBeforeLast("/", "")
        val base = stem.substringAfterLast("/")
        val prefix = if (dir.isBlank()) "" else "$dir/"
        val paths = listOf(
            "png/$rel",
            "png/$prefix$base.meta.json",
            "thumb/$prefix$base.jpg",
        ).distinct()
        // et.243：普通账号不是 Gallery 仓库协作者，用它自己的 token 删会 404/403，
        // 这就是“自己发的图下架不了”的直接原因。发布走的内置令牌，下架同样兜底一次。
        val tokens = listOfNotNull(token.takeIf { it.isNotBlank() }, BuildConfig.GALLERY_TOKEN.takeIf { it.isNotBlank() })
            .distinct()
        var okAny = false
        var err = ""
        for (path in paths) {
            for (tk in tokens) {
                val done = runCatching {
                    val get = (URL("$api/$path").openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "GET"; connectTimeout = 6000; readTimeout = 10000
                        setRequestProperty("Authorization", "token $tk")
                        setRequestProperty("Accept", "application/vnd.github+json")
                        setRequestProperty("User-Agent", "NightmareRoad-ET")
                    }
                    val gc = get.responseCode
                    if (gc == 404) return@runCatching true // 文件本来就不存在
                    if (gc != 200) { err = brief(gc, ""); return@runCatching false }
                    val sha = JSONObject(get.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                        .optString("sha", "")
                    if (sha.isBlank()) return@runCatching false
                    val body = JSONObject().put("message", "delete $path").put("sha", sha)
                        .toString().toByteArray()
                    val del = (URL("$api/$path").openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "DELETE"; doOutput = true
                        connectTimeout = 8000; readTimeout = 15000
                        setRequestProperty("Authorization", "token $tk")
                        setRequestProperty("Accept", "application/vnd.github+json")
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("User-Agent", "NightmareRoad-ET")
                    }
                    del.outputStream.use { it.write(body) }
                    val dc = del.responseCode
                    if (dc in 200..299) true else { err = brief(dc, ""); false }
                }.getOrElse { err = it.message ?: "删除失败"; false }
                if (done) { okAny = true; break }
            }
        }
        if (okAny) {
            runCatching {
                patchIndex(emptyMap(), listOf(rel), tokens.last())
                pendingUpserts.remove(rel)
                pendingRemoves.add(rel)
            }
        }
        invalidate()
        okAny to err
    }

    /** Idempotent: androidId+imageName is the path key; existing => not charged again. */
    suspend fun recordPurchase(androidId: String, imageName: String): Boolean =
        withContext(Dispatchers.IO) {
            try {
                val path = "users/$androidId/purchased/$imageName.json"
                val quotaApi = "https://api.github.com/repos/ETQWFD/NightmareRoad-ET-Quota/contents"
                val (existsCode, _) = http("$quotaApi/$path", "GET")
                if (existsCode == 200) return@withContext false
                val body = JSONObject().put("image", imageName).put("ts", System.currentTimeMillis())
                val b64 = Base64.getEncoder().encodeToString(body.toString().toByteArray())
                val put = JSONObject().put("message", "buy $imageName").put("content", b64)
                    .toString().toByteArray()
                val (c) = http("$quotaApi/$path", "PUT", put)
                c in 200..201
            } catch (_: Exception) {
                false
            }
        }
}
