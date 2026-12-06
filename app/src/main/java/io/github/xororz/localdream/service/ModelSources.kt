package io.github.xororz.localdream.service

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Resolves one Hugging Face repository path to every source that can actually
 * serve the same bytes.
 *
 * Why this exists: the model catalog stores paths in the `owner/repo/resolve/
 * main/file` form, while the app also offers ModelScope as a "fast in China"
 * choice. ModelScope does not understand that path shape directly, so the
 * downloader used to keep hammering `hf-mirror.com` (which in turn redirects
 * large LFS files to a CDN that is frequently unreachable from mobile
 * networks). The result looked like "new models cannot download". Here every
 * path is converted to the ModelScope repository API as well as the two HF
 * hosts, and the downloader probes them before choosing one.
 */
object ModelSources {

    data class Ref(val repo: String, val file: String)

    /**
     * A few companion files used by the DiT packages are no longer published
     * in their original repository (or the original repository was renamed).
     * These are byte-compatible replacements already verified on ModelScope:
     * - Qwen3-4B-GGUF Q4_0: the same text encoder family the Adreno packages
     *   were built from, readable by the llama.cpp/stable-diffusion.cpp loader.
     * - Comfy-Org VAEs: the exact upstream VAE files (same sizes) that the
     *   Adreno packages republished.
     * - sdadfas/...: the current home of the uncensored Qwen Image 2.1 GGUF;
     *   the old abenzerps repository now redirects to a different Turbo repo.
     */
    private val replacements: Map<String, List<Ref>> = mapOf(
        "zhiyuanasad/z_image_turbo_adreno|llm.gguf" to listOf(
            Ref("unsloth/Qwen3-4B-GGUF", "Qwen3-4B-Q4_0.gguf"),
        ),
        "zhiyuanasad/z_image_turbo_adreno|vae.safetensors" to listOf(
            Ref("Comfy-Org/z_image_turbo", "split_files/vae/ae.safetensors"),
        ),
        "zhiyuanasad/flux2_klein_adreno|llm.gguf" to listOf(
            Ref("unsloth/Qwen3-4B-GGUF", "Qwen3-4B-Q4_0.gguf"),
        ),
        "zhiyuanasad/flux2_klein_adreno|vae.safetensors" to listOf(
            Ref("Comfy-Org/flux2-dev", "split_files/vae/flux2-vae.safetensors"),
        ),
        "abenzerps/Qwen-Image-2.1-Uncensored-GGUF|qwen-image-2.1-UC-Q4_0.gguf" to listOf(
            Ref("sdadfas/Qwen-Image-2.1-Uncensored-GGUF", "qwen-image-2.1-UC-Q4_0.gguf"),
        ),
        "abenzerps/Qwen-Image-2.1-Uncensored-GGUF|qwen-image-2.1-UC-Q5_K_M.gguf" to listOf(
            Ref("sdadfas/Qwen-Image-2.1-Uncensored-GGUF", "qwen-image-2.1-UC-Q5_K_M.gguf"),
        ),
    )

    /** Parses any of the URL shapes the app can produce into a repository path. */
    fun parse(url: String): Ref? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.path.orEmpty()
        if (path.isBlank()) return null

        if (host == "modelscope.cn" || host.endsWith(".modelscope.cn")) {
            val seg = path.split('/').filter { it.isNotBlank() }
            // /api/v1/models/<owner>/<repo>/repo?Revision=master&FilePath=...
            if (seg.size >= 5 && seg[0] == "api" && seg[1] == "v1" && seg[2] == "models") {
                val repo = "${seg[3]}/${seg[4]}"
                val file = parseQuery(uri.rawQuery, "FilePath") ?: return null
                return Ref(repo, file)
            }
            // /models/<owner>/<repo>/resolve/<revision>/<file>
            if (seg.size >= 5 && seg[0] == "models") {
                val repo = "${seg[1]}/${seg[2]}"
                val resolveAt = seg.indexOf("resolve")
                if (resolveAt >= 0 && resolveAt + 2 < seg.size) {
                    return Ref(repo, seg.drop(resolveAt + 2).joinToString("/"))
                }
            }
            return null
        }

        val p = path.removePrefix("/")
        val at = p.indexOf("/resolve/")
        if (at <= 0) return null
        val repo = p.substring(0, at)
        val rest = p.substring(at + "/resolve/".length)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val file = rest.substring(slash + 1)
        if (repo.isBlank() || file.isBlank()) return null
        return Ref(repo, file)
    }

    /**
     * Candidate URLs in preference order. The actual order is re-ranked by a
     * ranged speed probe in [ModelDownloadService]; this just guarantees all
     * viable hosts are present and de-duplicated.
     */
    fun candidates(
        url: String,
        preferred: String = "modelscope",
        customBase: String? = null,
    ): List<String> {
        val original = parse(url)
        if (original == null) {
            // An arbitrary direct URL (user import, custom mirror) is used as-is.
            val extra = customBase?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            return if (extra != null && url.startsWith("http")) listOf(url) else listOf(url)
        }
        val refs = buildList {
            replacements["${original.repo}|${original.file}"].orEmpty().forEach { add(it) }
            add(original)
        }
        val out = LinkedHashSet<String>()
        for (ref in refs) {
            val api = modelScopeApi(ref)
            val pretty = modelScopePretty(ref)
            val mirror = "https://hf-mirror.com/${ref.repo}/resolve/main/${escapePath(ref.file)}"
            val official = "https://huggingface.co/${ref.repo}/resolve/main/${escapePath(ref.file)}"
            when (preferred) {
                "huggingface" -> {
                    out += official
                    out += mirror
                    out += api
                    out += pretty
                }
                "hf-mirror" -> {
                    out += mirror
                    out += api
                    out += pretty
                    out += official
                }
                else -> {
                    out += api
                    out += pretty
                    out += mirror
                    out += official
                }
            }
        }
        return out.toList()
    }

    private fun modelScopeApi(ref: Ref): String {
        val file = URLEncoder.encode(ref.file, "UTF-8").replace("+", "%20")
        return "https://modelscope.cn/api/v1/models/${ref.repo}/repo" +
            "?Revision=master&FilePath=$file"
    }

    private fun modelScopePretty(ref: Ref): String =
        "https://modelscope.cn/models/${ref.repo}/resolve/master/${escapePath(ref.file)}"

    private fun escapePath(path: String): String =
        path.split('/').joinToString("/") {
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }

    private fun parseQuery(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val k = pair.substringBefore('=', "")
            if (k == key) {
                return runCatching {
                    URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                }.getOrNull()
            }
        }
        return null
    }
}
