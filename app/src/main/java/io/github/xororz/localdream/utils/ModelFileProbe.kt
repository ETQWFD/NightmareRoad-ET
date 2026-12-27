package io.github.xororz.localdream.utils

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * et.285: 导入前的真实文件探测。
 *
 * 之前“添加自定义模型”会把 Uri 原样复制成 model.safetensors 后才交给原生
 * 转换器，遇到外部下载的 .ckpt / 网页错误页 / GGUF / DiT / SDXL 权重时，要等
 * 用户复制完几个 GB 才报一句泛化的 CONVERT_FAILED，甚至出现截图里的
 * “Invalid safetensors header length (2420717993848577211 bytes)”。
 * 这里在复制和转换之前验证 8 字节头长度、JSON 结构和关键张量，给出可操作
 * 的中文原因；链接导入和电脑版共用同样的判定思路。
 */
object ModelFileProbe {
    private const val HEADER_CAP = 64L * 1024L * 1024L
    private const val MAX_DETAIL_LEN = 16 * 1024 * 1024

    enum class Kind {
        SD15_CHECKPOINT,
        SDXL_CHECKPOINT,
        DIT_CHECKPOINT,
        LORA,
        GGUF,
        CKPT_ZIP,
        CKPT_PICKLE,
        HTML_OR_TEXT,
        EMPTY,
        INVALID_SAFETENSORS,
    }

    data class Result(
        val kind: Kind,
        val headerLength: Long = -1L,
        val tensorCount: Int = 0,
        val detail: String = "",
    ) {
        val isSd15: Boolean get() = kind == Kind.SD15_CHECKPOINT
    }

    fun messageFor(r: Result, forLora: Boolean = false): String {
        val looksLikeHtml = r.detail.take(200).trimStart().lowercase().let {
            it.startsWith("<!doctype") || it.startsWith("<html") || it.contains("<body")
        }
        return when (r.kind) {
            Kind.SD15_CHECKPOINT -> ""
            Kind.LORA -> if (forLora) "" else
                "这是 LoRA 权重（只含 lora_up/lora_down 层），不是完整的 SD1.5 底模。请在 LoRA 管理里单独添加，再在生成页启用它。"
            Kind.SDXL_CHECKPOINT ->
                "这是 SDXL 底模（检测到 SDXL 的 label_emb/conditioner 张量），不能转换成手机/电脑的 SD1.5 MNN 引擎。请下载 SD1.5 单文件 safetensors（如 AnythingV5、Counterfeit、MeinaMix）。"
            Kind.DIT_CHECKPOINT ->
                "这是 DiT 大模型权重（Qwen Image / FLUX / Z-Image 等），不是 SD1.5 底模。请在“导入 DiT 权重”里添加它（需要与对应文本编码器/VAE 配套）。"
            Kind.GGUF ->
                "这是 GGUF 量化模型，不是 safetensors；请通过“导入 DiT 权重”或对应的 DiT 模型入口使用。"
            Kind.CKPT_ZIP, Kind.CKPT_PICKLE ->
                "这是 .ckpt（PyTorch 权重）文件，手机端不能直接转换。请在电脑上把它另存为单文件 .safetensors（如 sd-scripts 的 convert_to_safetensors）后再导入。"
            Kind.HTML_OR_TEXT ->
                if (looksLikeHtml) "下载到的文件其实是网页/HTML（常见于镜像 403、登录页或网络错误），不是模型权重。请重新下载完整的 .safetensors 文件。"
                else "文件内容是文本/JSON，不是 safetensors 权重。请检查下载链接是否指向了模型页面而不是文件本身。"
            Kind.EMPTY ->
                "文件为空或下载被中断（0 字节）。请重新下载完整模型。"
            Kind.INVALID_SAFETENSORS ->
                "不是有效的 safetensors：文件头声明的长度 ${r.headerLength} 字节超出文件大小或不是合法 JSON（常见于下载不完整、文件损坏、把 .ckpt/分片权重改成后缀）。" +
                    if (r.detail.isNotBlank()) " 原始错误：${r.detail.take(160)}" else ""
        }
    }

    fun probeFile(file: File): Result = try {
        if (!file.exists() || file.length() <= 0L) Result(Kind.EMPTY, detail = "file missing or empty")
        else file.inputStream().buffered().use { probeStream(it, file.length()) }
    } catch (e: Exception) {
        Result(Kind.INVALID_SAFETENSORS, detail = e.message ?: "read error")
    }

    fun probeUri(context: Context, uri: Uri): Result = try {
        val size = querySize(context, uri)
        val input = if (uri.scheme == "file") {
            File(uri.path ?: "").inputStream().buffered()
        } else {
            context.contentResolver.openInputStream(uri)?.buffered()
                ?: return Result(Kind.EMPTY, detail = "cannot open uri")
        }
        input.use { probeStream(it, size) }
    } catch (e: Exception) {
        Result(Kind.INVALID_SAFETENSORS, detail = e.message ?: "read error")
    }

    private fun querySize(context: Context, uri: Uri): Long {
        if (uri.scheme == "file") return runCatching { File(uri.path ?: "").length() }.getOrDefault(-1L)
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { return it.length }
        }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(OpenableColumns.SIZE)
                    if (i >= 0 && !c.isNull(i)) return c.getLong(i)
                }
            }
        }
        return -1L
    }

    fun probeStream(input: InputStream, totalSize: Long): Result {
        val head = readUpTo(input, 16)
        if (head.isEmpty()) return Result(Kind.EMPTY)
        if (totalSize in 0L..15L && head.size.toLong() == totalSize && totalSize < 16L) {
            // tiny files can still be valid-ish JSON but never a diffusion model
            if (!startsWithSafetensorsMagic(head)) return Result(Kind.EMPTY, detail = "tiny file")
        }
        when {
            head.size >= 4 && head[0] == 'G'.code.toByte() && head[1] == 'G'.code.toByte() &&
                head[2] == 'U'.code.toByte() && head[3] == 'F'.code.toByte() ->
                return Result(Kind.GGUF)
            head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() &&
                head[2] == 3.toByte() && head[3] == 4.toByte() ->
                return Result(Kind.CKPT_ZIP, detail = "PK zip container (torch .ckpt)")
            head[0] == 0x80.toByte() -> return Result(Kind.CKPT_PICKLE, detail = "pickle protocol")
            head.size >= 2 && head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() ->
                return Result(Kind.HTML_OR_TEXT, detail = "gzip")
        }
        if (head.size < 8) return Result(Kind.EMPTY, detail = "less than 8 bytes")
        val headerLen = ByteBuffer.wrap(head, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val looksText = runCatching {
            String(head, Charsets.UTF_8).trimStart().let {
                it.startsWith("<!DOCTYPE", true) || it.startsWith("<html", true) ||
                    it.startsWith("{") || it.startsWith("[") || it.startsWith("<?xml", true)
            }
        }.getOrDefault(false)
        if (looksText) return Result(Kind.HTML_OR_TEXT, detail = String(head, Charsets.UTF_8))
        if (headerLen <= 0L || headerLen > HEADER_CAP) {
            return Result(Kind.INVALID_SAFETENSORS, headerLength = headerLen,
                detail = "header length out of range")
        }
        if (totalSize >= 0L && 8L + headerLen >= totalSize) {
            return Result(Kind.INVALID_SAFETENSORS, headerLength = headerLen,
                detail = "header (${8L + headerLen} bytes) >= file size ($totalSize bytes), truncated")
        }
        if (headerLen > MAX_DETAIL_LEN) {
            return Result(Kind.INVALID_SAFETENSORS, headerLength = headerLen, detail = "header too large to parse")
        }
        val headerBytes = readUpTo(input, headerLen.toInt())
        if (headerBytes.size.toLong() != headerLen) {
            return Result(Kind.INVALID_SAFETENSORS, headerLength = headerLen,
                detail = "only ${headerBytes.size} header bytes readable")
        }
        val text = String(headerBytes, Charsets.UTF_8).trim()
        if (!text.startsWith("{")) {
            return Result(Kind.INVALID_SAFETENSORS, headerLength = headerLen,
                detail = "header is not JSON object: ${text.take(60)}")
        }
        val obj = runCatching { JSONObject(text) }.getOrElse {
            return Result(Kind.INVALID_SAFETENSORS, headerLength = headerLen,
                detail = it.message ?: "invalid header JSON")
        }
        val keys = obj.keys().asSequence().filter { it != "__metadata__" }.toSet()
        if (keys.isEmpty()) {
            return Result(Kind.INVALID_SAFETENSORS, headerLength = headerLen, detail = "no tensors in header")
        }
        // Must look like tensor descriptors: {dtype, shape, data_offsets}
        val first = obj.optJSONObject(keys.first())
        if (first == null || !first.has("dtype") || !first.has("shape") || !first.has("data_offsets")) {
            return Result(Kind.INVALID_SAFETENSORS, headerLength = headerLen,
                detail = "header entries are not safetensors tensor descriptors")
        }
        return classify(keys, headerLen)
    }

    private fun startsWithSafetensorsMagic(head: ByteArray): Boolean =
        head.size >= 8 && runCatching {
            val n = ByteBuffer.wrap(head, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
            n in 2L..HEADER_CAP && head[8].toInt().toChar() == '{'
        }.getOrDefault(false)

    private fun classify(keys: Set<String>, headerLen: Long): Result {
        val isLora = keys.any {
            it.contains("lora_up") || it.contains("lora_down") ||
                it.contains("lora_A") || it.contains("lora_B") || it.startsWith("lora_unet_")
        } && keys.none { it.startsWith("model.diffusion_model.input_blocks") }
        if (isLora) return Result(Kind.LORA, headerLen, keys.size)

        val ditMarkers = listOf("double_blocks.", "single_blocks.", "model.diffusion_model.double_blocks",
            "diffusion_model.transformer_blocks.0.attn", "txt_in.", "img_in.", "final_layer.linear")
        val looksDit = keys.any { k -> ditMarkers.any { k.contains(it) } } &&
            !keys.contains("model.diffusion_model.time_embed.0.weight")
        if (looksDit) return Result(Kind.DIT_CHECKPOINT, headerLen, keys.size)

        // SDXL-only markers: the pooled-text label embedding and the dual
        // conditioner. (input_blocks.4.1.attn2 also exists in SD1.5, so never
        // use that key alone.)
        val sdxl = keys.any {
            it == "model.diffusion_model.label_emb.0.0.weight" ||
                it.startsWith("conditioner.embedders")
        }
        if (sdxl) return Result(Kind.SDXL_CHECKPOINT, headerLen, keys.size)
        val hasTimeEmbed = "model.diffusion_model.time_embed.0.weight" in keys
        val hasClip = "cond_stage_model.transformer.text_model.embeddings.token_embedding.weight" in keys
        if (hasTimeEmbed && hasClip) return Result(Kind.SD15_CHECKPOINT, headerLen, keys.size)
        // Some SD1.5 exports fold CLIP separately or use LDM-style names.
        val hasUnet = keys.any { it.startsWith("model.diffusion_model.input_blocks.") } &&
            keys.any { it.startsWith("model.diffusion_model.output_blocks.") }
        val hasVae = keys.any { it.startsWith("first_stage_model.") }
        val hasClipAlt = keys.any { it.contains("text_model.embeddings.token_embedding") }
        if (hasUnet && hasVae && hasClipAlt) return Result(Kind.SD15_CHECKPOINT, headerLen, keys.size)
        return Result(Kind.INVALID_SAFETENSORS, headerLen, keys.size,
            detail = "valid safetensors header, but no SD1.5 UNet/CLIP/VAE tensors (keys sample: ${keys.take(3).joinToString()})")
    }

    private fun readUpTo(input: InputStream, len: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(len, 64 * 1024))
        val buf = ByteArray(16 * 1024)
        var remaining = len
        while (remaining > 0) {
            val r = input.read(buf, 0, minOf(buf.size, remaining))
            if (r < 0) break
            out.write(buf, 0, r)
            remaining -= r
        }
        return out.toByteArray()
    }
}
