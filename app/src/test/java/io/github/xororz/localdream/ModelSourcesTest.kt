package io.github.xororz.localdream

import io.github.xororz.localdream.service.ModelSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSourcesTest {

    private val zImageDit =
        "https://hf-mirror.com/Kijai/Z-Image_comfy_fp8_scaled/resolve/main/" +
            "z-image-turbo_fp8_scaled_e4m3fn_KJ.safetensors"

    @Test
    fun hfMirrorPathMapsToModelScopeApiFirst() {
        val urls = ModelSources.candidates(zImageDit, "modelscope")
        assertEquals(
            "https://modelscope.cn/api/v1/models/Kijai/Z-Image_comfy_fp8_scaled/repo" +
                "?Revision=master&FilePath=z-image-turbo_fp8_scaled_e4m3fn_KJ.safetensors",
            urls.first(),
        )
        assertTrue(urls.any { it.contains("hf-mirror.com/Kijai/") })
        assertTrue(urls.any { it.contains("huggingface.co/Kijai/") })
        assertEquals(4, urls.size)
    }

    @Test
    fun modelScopeApiAndPrettyUrlsParseBack() {
        val api = "https://modelscope.cn/api/v1/models/Kijai/Z-Image_comfy_fp8_scaled/repo" +
            "?Revision=master&FilePath=split_files%2Fvae%2Fae.safetensors"
        assertEquals("split_files/vae/ae.safetensors", ModelSources.parse(api)?.file)
        assertEquals("Kijai/Z-Image_comfy_fp8_scaled", ModelSources.parse(api)?.repo)

        val pretty = "https://modelscope.cn/models/Kijai/Z-Image_comfy_fp8_scaled/" +
            "resolve/master/split_files/vae/ae.safetensors"
        assertEquals("split_files/vae/ae.safetensors", ModelSources.parse(pretty)?.file)
    }

    @Test
    fun missingAdrenoCompanionFilesAreReplacedButOldSourceStillFallback() {
        val oldLlm = "https://hf-mirror.com/zhiyuanasad/z_image_turbo_adreno/resolve/main/llm.gguf"
        val urls = ModelSources.candidates(oldLlm, "modelscope")
        assertTrue(urls.first().contains("unsloth/Qwen3-4B-GGUF"))
        assertTrue(urls.any { it.contains("zhiyuanasad/z_image_turbo_adreno") })
    }

    @Test
    fun renamedUncensoredRepoUsesCurrentHome() {
        val old = "https://hf-mirror.com/abenzerps/Qwen-Image-2.1-Uncensored-GGUF/" +
            "resolve/main/qwen-image-2.1-UC-Q4_0.gguf"
        val urls = ModelSources.candidates(old, "modelscope")
        assertTrue(urls.any { it.contains("sdadfas/Qwen-Image-2.1-Uncensored-GGUF") })
    }

    @Test
    fun huggingFacePreferenceStillKeepsAllFallbacks() {
        val urls = ModelSources.candidates(zImageDit, "huggingface")
        assertTrue(urls.first().startsWith("https://huggingface.co/"))
        assertTrue(urls.any { it.contains("hf-mirror.com") })
        assertTrue(urls.any { it.contains("modelscope.cn") })
    }
}
