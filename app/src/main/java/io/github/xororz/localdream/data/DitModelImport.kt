package io.github.xororz.localdream.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Bring-your-own DiT checkpoint.
 *
 * The engines for Z-Image / FLUX.2 Klein / Qwen Image / Anima all take one
 * transformer file plus a shared set of support files (text encoder, VAE,
 * tokenizer). Those support files are already present after the official
 * package is installed, so an imported checkpoint only has to copy the
 * transformer and hard-link the shared parts instead of making the user
 * download another 1.5 GB.
 *
 * Anima accepts both .safetensors and .gguf. A Q4/Q8 GGUF produced elsewhere
 * can be imported as-is; this screen does not re-quantize a checkpoint on the
 * phone (the native converter only handles SD1.5 -> MNN).
 */
object DitModelImport {

    enum class Family(
        val key: String,
        val label: String,
        val marker: String,
        /** Installed catalog package whose support files we reuse. */
        val supportModelId: String,
        val supportFiles: List<String>,
        val defaultPrompt: String,
        val defaultNegative: String,
        val note: String,
    ) {
        ANIMA(
            key = "anima",
            label = "Anima 2B / 2.9B（动漫 DiT）",
            marker = "ANIMA_DIT",
            supportModelId = "anima_turbo_1_1",
            supportFiles = listOf("llm.safetensors", "vae.safetensors", "tokenizer.json"),
            defaultPrompt = "masterpiece, best quality, 1girl, solo, " +
                "detailed eyes, cinematic lighting, ",
            defaultNegative = "lowres, bad anatomy, bad hands, extra fingers, " +
                "worst quality, jpeg artifacts, watermark",
            note = "支持 .safetensors / .gguf。先下载 Anima Turbo 1.1 以复用内置 " +
                "Qwen3-0.6B 文本编码器、Qwen-Image VAE 和 tokenizer。",
        ),
        ZIMAGE(
            key = "zimage",
            label = "Z-Image（6B DiT）",
            marker = "ZIMAGE",
            supportModelId = "z_image_turbo",
            supportFiles = listOf("llm.gguf", "vae.safetensors", "tokenizer.json"),
            defaultPrompt = "masterpiece, best quality, highly detailed, ",
            defaultNegative = "lowres, bad anatomy, worst quality, jpeg artifacts",
            note = "支持 .safetensors / .gguf。先下载 Z-Image Turbo 以复用文本编码器与 VAE。",
        ),
        KLEIN(
            key = "klein",
            label = "FLUX.2 Klein（4B DiT）",
            marker = "KLEIN",
            supportModelId = "flux2_klein_4b",
            supportFiles = listOf("llm.gguf", "vae.safetensors", "tokenizer.json"),
            defaultPrompt = "masterpiece, best quality, highly detailed, ",
            defaultNegative = "lowres, bad anatomy, worst quality, jpeg artifacts",
            note = "支持 .safetensors / .gguf。先下载 FLUX.2 Klein 4B 以复用文本编码器与 VAE。",
        ),
        QWEN(
            key = "qwen21",
            label = "Qwen Image 2.1（GGUF DiT）",
            marker = "QWEN_IMAGE_2_1",
            supportModelId = "qwen_image_2_1",
            supportFiles = listOf(
                "llm.gguf", "llm_vision.gguf", "vae.safetensors", "tokenizer.json",
            ),
            defaultPrompt = "masterpiece, best quality, highly detailed, ",
            defaultNegative = "lowres, bad anatomy, worst quality, jpeg artifacts",
            note = "建议导入 Q4/Q8 GGUF。先下载 Qwen Image 2.1 以复用 8B 文本编码器、" +
                "视觉投影和 VAE。",
        ),
    }

    data class Progress(val fraction: Float, val message: String)

    data class SupportStatus(
        val ready: Boolean,
        val sourceDir: File?,
        val missing: List<String>,
    )

    fun supportStatus(context: Context, family: Family): SupportStatus {
        val dir = File(Model.getModelsDir(context), family.supportModelId)
        val missing = family.supportFiles.filter { !File(dir, it).isFile }
        val hasTransformer = File(dir, "dit.safetensors").isFile ||
            File(dir, "dit.gguf").isFile
        return SupportStatus(
            ready = missing.isEmpty() && hasTransformer,
            sourceDir = dir.takeIf { it.isDirectory },
            missing = missing + if (hasTransformer) emptyList() else listOf("dit 权重"),
        )
    }

    suspend fun import(
        context: Context,
        family: Family,
        displayName: String,
        sourceUri: Uri,
        onProgress: suspend (Progress) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val modelsDir = Model.getModelsDir(context)
        val status = supportStatus(context, family)
        val srcDir = status.sourceDir
        if (!status.ready || srcDir == null) {
            return@withContext Result.failure(
                IOException(
                    "缺少共用文件：${status.missing.joinToString("、")}。" +
                        "请先下载 ${family.supportModelId} 官方包。",
                ),
            )
        }
        val meta = queryMeta(context, sourceUri)
        val ext = meta.name.substringAfterLast('.', "").lowercase()
        if (ext !in setOf("safetensors", "gguf")) {
            return@withContext Result.failure(
                IOException("只支持 .safetensors 或 .gguf，当前文件是 ${meta.name}"),
            )
        }
        if (meta.size in 1L until 1024L * 1024L) {
            return@withContext Result.failure(IOException("文件太小（${meta.size} 字节），不是模型权重"))
        }
        val free = io.github.xororz.localdream.utils.DeviceCapabilities.freeStorageBytes(context)
        val needed = (meta.size.takeIf { it > 0 } ?: 0L) + 256L * 1024 * 1024
        if (free in 1L until needed) {
            return@withContext Result.failure(
                IOException("存储空间不足：需要约 ${needed / 1024 / 1024} MB，剩余 ${free / 1024 / 1024} MB"),
            )
        }

        val modelId = "custom_${family.key}_${System.currentTimeMillis()}"
        val dir = File(modelsDir, modelId)
        if (!dir.mkdirs()) {
            return@withContext Result.failure(IOException("无法创建模型目录 ${dir.absolutePath}"))
        }
        try {
            // 1) Shared text encoder / VAE / tokenizer. Hard-link when the
            // filesystem allows it, so an imported 4 GB checkpoint does not
            // cost another 1.5 GB.
            onProgress(Progress(0.02f, "复用文本编码器与 VAE…"))
            family.supportFiles.forEach { name ->
                val src = File(srcDir, name)
                val dst = File(dir, name)
                if (!linkOrCopy(src, dst)) throw IOException("复制 $name 失败")
            }

            // 2) Transformer.
            val dest = File(dir, if (ext == "gguf") "dit.gguf" else "dit.safetensors")
            onProgress(Progress(0.08f, "复制 ${meta.name}…"))
            copyWithProgress(context, sourceUri, dest, meta.size) { fraction ->
                onProgress(
                    Progress(
                        0.08f + fraction * 0.86f,
                        "复制 ${meta.name} ${(fraction * 100).toInt()}%",
                    ),
                )
            }
            if (dest.length() <= 0L) throw IOException("复制后的权重为空")
            if (!looksLikeWeight(dest)) {
                throw IOException("文件头不是有效的 safetensors/GGUF，可能下载不完整")
            }

            // 3) Registration files.
            File(dir, "name.txt").writeText(displayName.trim().ifBlank { family.label })
            File(dir, family.marker).writeText("1")
            File(dir, "config.json").writeText(
                JSONObject()
                    .put("default_prompt", family.defaultPrompt)
                    .put("default_negative_prompt", family.defaultNegative)
                    .put("default_steps", 8)
                    .put("default_cfg", 1.0)
                    .put("default_scheduler", "euler")
                    .toString(),
            )
            onProgress(Progress(1f, "导入完成"))
            Result.success(dir)
        } catch (t: Throwable) {
            runCatching { dir.deleteRecursively() }
            Result.failure(t)
        }
    }

    private data class Meta(val name: String, val size: Long)

    private fun queryMeta(context: Context, uri: Uri): Meta {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "imported"
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (c.moveToFirst()) {
                    if (nameIdx >= 0) c.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        return Meta(name, size)
    }

    private fun linkOrCopy(src: File, dst: File): Boolean = runCatching {
        if (!src.isFile) return false
        if (dst.exists() && dst.length() == src.length()) return true
        val linked = runCatching {
            java.nio.file.Files.createLink(dst.toPath(), src.toPath())
        }.isSuccess
        if (!linked) src.copyTo(dst, overwrite = true)
        dst.length() == src.length()
    }.getOrDefault(false)

    private suspend fun copyWithProgress(
        context: Context,
        uri: Uri,
        dest: File,
        knownSize: Long,
        onProgress: suspend (Float) -> Unit,
    ) {
        val tmp = File(dest.absolutePath + ".part")
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("无法读取所选文件")
        input.use { source ->
            java.io.FileOutputStream(tmp).buffered(1024 * 1024).use { out ->
                val buffer = ByteArray(1024 * 1024)
                var copied = 0L
                var last = 0L
                while (true) {
                    val n = source.read(buffer)
                    if (n <= 0) break
                    out.write(buffer, 0, n)
                    copied += n
                    if (knownSize > 0 && copied - last >= 8L * 1024 * 1024) {
                        last = copied
                        onProgress((copied.toFloat() / knownSize).coerceIn(0f, 0.99f))
                    }
                }
                out.flush()
            }
        }
        if (knownSize > 0 && tmp.length() != knownSize) {
            val got = tmp.length()
            tmp.delete()
            throw IOException("文件读取不完整（$got/$knownSize）")
        }
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    private fun looksLikeWeight(file: File): Boolean {
        if (file.length() < 16) return false
        return runCatching {
            file.inputStream().use { input ->
                val head = ByteArray(8)
                val n = input.read(head)
                if (n < 8) return false
                // GGUF magic.
                if (head[0] == 'G'.code.toByte() && head[1] == 'G'.code.toByte() &&
                    head[2] == 'U'.code.toByte() && head[3] == 'F'.code.toByte()
                ) return true
                // safetensors: little-endian u64 JSON header length then '{'.
                var len = 0L
                for (i in 7 downTo 0) len = (len shl 8) or (head[i].toLong() and 0xFF)
                if (len <= 0L || len > 100L * 1024 * 1024 || file.length() < 8L + len) {
                    return false
                }
                val probe = ByteArray(minOf(len, 64L).toInt())
                input.read(probe)
                String(probe).trimStart().startsWith("{")
            }
        }.getOrDefault(false)
    }
}
