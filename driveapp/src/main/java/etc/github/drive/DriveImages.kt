package etc.github.drive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.util.concurrent.Semaphore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * et.255 网盘取图：一次带鉴权的 raw 请求拿正文 + 磁盘缓存 + 并发上限 4。
 * 旧实现依赖 download_url（私密仓库不带 token）→ 404 → 缩略图永远转圈。
 */
object DriveImages {
    private var ctxRef: Context? = null
    private var mem: LruCache<String, Bitmap>? = null
    private val gate = Semaphore(4)

    fun init(ctx: Context) {
        ctxRef = ctx.applicationContext
        if (mem == null) {
            val kb = (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()
            mem = object : LruCache<String, Bitmap>(kb) {
                override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
            }
        }
    }

    fun cached(key: String): Bitmap? = mem?.get(key)

    private fun cacheFile(key: String): File? {
        val dir = File(ctxRef?.cacheDir ?: return null, "drive_raw")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, key.replace(Regex("[^A-Za-z0-9._-]"), "_"))
    }

    /** 原始字节：先磁盘缓存，再网络；成功写入缓存。 */
    suspend fun raw(path: String, key: String): ByteArray? {
        val f = cacheFile(key)
        if (f != null && f.exists() && f.length() > 0) {
            return withContext(Dispatchers.IO) { runCatching { f.readBytes() }.getOrNull() }
        }
        return withContext(Dispatchers.IO) {
            gate.acquire()
            try {
                val bytes = DriveAccount.rawFile(path) ?: return@withContext null
                if (f != null) runCatching { f.writeBytes(bytes) }
                bytes
            } finally {
                gate.release()
            }
        }
    }

    /** 解码到 [maxSide]；命中内存缓存直接返回。 */
    suspend fun bitmap(path: String, key: String, maxSide: Int): Bitmap? {
        cached(key)?.let { return it }
        val bytes = raw(path, key) ?: return null
        val bmp = decode(bytes, maxSide)
        if (bmp != null) mem?.put(key, bmp)
        return bmp
    }

    private fun decode(bytes: ByteArray, maxSide: Int): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        val longest = maxOf(opts.outWidth, opts.outHeight)
        while (longest / sample > maxSide) sample *= 2
        BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    }.getOrNull()
}
