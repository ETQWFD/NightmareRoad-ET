package io.github.xororz.localdream.utils

import android.graphics.BitmapFactory

/**
 * Upload-time safety check for the image community.
 *
 * The community policy forbids pornographic/nude/underage/illegal images. A
 * full CLIP/NSFW model is not bundled (APK size + device cost), so this gate
 * combines the local blocked-word filter with a conservative skin-tone area
 * check. It is intentionally strict: a false positive asks the uploader to
 * choose another image, while a missed image is still covered by the manual
 * report/takedown path and the upload confirmation the user must accept.
 */
object ImageSafety {
    data class Result(val allowed: Boolean, val reason: String? = null)

    fun check(bytes: ByteArray, title: String? = null): Result {
        val word = ContentFilter.containsBlocked(title)
        if (word != null) {
            return Result(false, "标题包含违规词“$word”，请修改后再发布")
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return Result(false, "图片无法解码，请换一张")
        }
        // Sample at roughly 96px on the long edge; enough for area statistics
        // without allocating a full-resolution bitmap.
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 96) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: return Result(false, "图片无法解码，请换一张")
        var skin = 0
        var total = 0
        try {
            val step = maxOf(1, minOf(bmp.width, bmp.height) / 96)
            var y = 0
            while (y < bmp.height) {
                var x = 0
                while (x < bmp.width) {
                    val c = bmp.getPixel(x, y)
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    if (isSkin(r, g, b)) skin++
                    total++
                    x += step
                }
                y += step
            }
        } finally {
            bmp.recycle()
        }
        if (total == 0) return Result(false, "图片内容为空，请换一张")
        val ratio = skin.toDouble() / total
        return if (ratio >= 0.52) {
            Result(false, "检测到大面积肤色/裸露内容（${(ratio * 100).toInt()}%），已拦截；请更换图片")
        } else {
            Result(true)
        }
    }

    /** RGB + YCbCr skin-tone heuristic; deliberately conservative. */
    private fun isSkin(r: Int, g: Int, b: Int): Boolean {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        if (max < 50 || max - min < 10) return false
        val cb = 128 - 0.168736 * r - 0.331264 * g + 0.5 * b
        val cr = 128 + 0.5 * r - 0.418688 * g - 0.081312 * b
        return r > 60 && g > 30 && b > 15 && cb in 77.0..135.0 && cr in 130.0..180.0
    }
}
