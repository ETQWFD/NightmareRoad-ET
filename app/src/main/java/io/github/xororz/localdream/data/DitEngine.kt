package io.github.xororz.localdream.data

import android.content.Context
import android.os.Build
import java.io.File

/**
 * The DiT engine (libdit_engine.so) that runs Z-Image Turbo, FLUX.2/Klein and
 * Qwen Image 2.1.
 *
 * It ships inside the APK alongside the backend executable, so it lands in
 * nativeLibraryDir and the core dlopens it from there. Its FastRPC skels are
 * APK assets copied to the shared runtime directory by BackendService.
 */
object DitEngine {
    const val ENGINE_LIB = "libdit_engine.so"

    // The optimized FP8 path has been validated from SM8750 onward. Comparing
    // the numeric part also admits newer SM-series chips without maintaining a
    // hard-coded allowlist; suffixes such as SM8750P naturally map to 8750.
    private const val FIRST_SUPPORTED_PART_NUMBER = 8750
    // Anima is a 2B transformer + 0.6B Qwen3 encoder, not the 6B/8B FP8
    // monsters. Its Q8/safetensors path was validated from Snapdragon 8 Gen 2
    // (SM8550, Hexagon V73) upward; TurnipDream exposes the same floor.
    private const val FIRST_ANIMA_PART_NUMBER = 8550

    private fun partNumber(): Int? =
        // Use the central detector: it also maps Qualcomm board codenames
        // (kalama/pineapple/sun) when Build.SOC_MODEL is blank, which is
        // common on Honor/OPPO ROMs. Reading only SOC_MODEL made those devices
        // see "unsupported" even though DeviceCapabilities could identify them.
        io.github.xororz.localdream.utils.DeviceCapabilities.snapdragonPart()

    fun isSupportedDevice(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        // The DiT runtime is compiled for arm64-v8a only. A 32-bit ROM on an
        // otherwise elite SoC still cannot dlopen it, so require the ABI too.
        val hasArm64 = Build.SUPPORTED_ABIS?.any { it == "arm64-v8a" } == true
        if (!hasArm64) return false
        // et.245：不直接引用 Build.SOC_MODEL（API 31+ 字段，低版本引用即
        // NoSuchFieldError），统一走 DeviceCapabilities 的反射安全读取。
        val partNumber = partNumber() ?: return false
        return partNumber >= FIRST_SUPPORTED_PART_NUMBER
    }

    /**
     * Anima has its own lower floor: SM8550 (8 Gen 2) and newer. Keeping this
     * separate means adding the anime model does not silently unlock the
     * 6B/8B FP8 packages on phones that cannot hold them.
     */
    fun isAnimaSupportedDevice(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val hasArm64 = Build.SUPPORTED_ABIS?.any { it == "arm64-v8a" } == true
        if (!hasArm64) return false
        val partNumber = partNumber() ?: return false
        return partNumber >= FIRST_ANIMA_PART_NUMBER
    }

    /**
     * Directory holding the Nightmare latest DiT engine (ABI 111).
     *
     * et.280: the engine now lives in the shared runtime directory beside the
     * QNN 2.51 libraries and Hexagon skels, matching Nightmare's own layout.
     * The old ABI 5 engine stays in nativeLibraryDir only as the fallback for
     * our local Anima-DiT pipeline, which Nightmare's video-oriented engine no
     * longer carries.
     */
    fun dir(context: Context): File =
        File(context.filesDir, io.github.xororz.localdream.service.BackendService.RUNTIME_DIR)

    fun isInstalled(context: Context): Boolean = File(dir(context), ENGINE_LIB).exists()
}
