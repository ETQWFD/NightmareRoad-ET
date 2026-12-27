package io.github.xororz.localdream.utils

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import io.github.xororz.localdream.data.DitEngine

/**
 * Central place for "can this phone actually run this model" decisions.
 *
 * The APK ships two native stacks:
 *   - SD 1.5 engine (libstable_diffusion_core.so) in BOTH arm64-v8a and
 *     armeabi-v7a  -> runs on every device, including 32-bit-only phones.
 *   - large DiT / SDXL-QNN engine (libdit_engine.so, QNN .so) in arm64-v8a
 *     ONLY, and the DiT path additionally needs a Snapdragon 8 Elite-class
 *     SoC (SM8750+) and Android 12+.
 *
 * A 32-bit ROM on an otherwise capable SoC still cannot load the arm64-only
 * engine, so ABI is checked explicitly rather than trusting the SoC string.
 */
object DeviceCapabilities {

    /** True when this process can load arm64-v8a native libraries. */
    fun is64Bit(): Boolean =
        Build.SUPPORTED_ABIS?.any { it.equals("arm64-v8a", ignoreCase = true) } == true

    /**
     * SD1.5 QNN NPU (Hexagon) runtime is only useful on arm64-v8a Qualcomm
     * Snapdragon SoCs. On 32-bit ROMs, Kirin/MediaTek/Exynos/Tensor, or when
     * the SoC part is below the QNN lib set we ship, we must never attempt to
     * prepare or launch qnnlibs — instead fall back to CPU/GPU.
     */
    fun hasQnnNpu(): Boolean {
        if (!is64Bit()) return false
        val info = socInfo
        if (info.vendor != SocVendor.QUALCOMM) return false
        val part = info.snapdragonPart ?: return false
        // 官方兼容表：Hexagon V68 或更新（含骁龙 7 Gen 1 / 8s Gen 3 这类
        // 非旗舰）。V68 起点约 SM7450，旧 6 系 v66 会直接崩，不放行。
        return part >= 7350
    }

    /**
     * et.281：设备对应的 Hexagon HTP 架构号（68/69/73/75/79/81/85），与
     * Nightmare 官方 DeviceProbe.SOC_TO_ARCH 表一致。用于只部署该机型需要的
     * QNN stub/skel/so（官方同样按架构部署），既省约 160MB 存储和首启复制
     * 时间，也避免把别的架构文件混进运行目录。未知芯片返回 null，调用方
     * 会退回部署全部架构，由 QNN 自己按硬件分派（官方对未知芯片的做法）。
     */
    fun qnnHtpArch(): Int? {
        if (!is64Bit() || socInfo.vendor != SocVendor.QUALCOMM) return null
        return when (snapdragonPart()) {
            8350 -> 68
            8450, 8475 -> 69
            8550, 8635, 7675, 8735 -> 73
            8650 -> 75
            8750 -> 79
            8845, 8850 -> 81
            8975 -> 85
            else -> null
        }
    }

    // ---- Robust SoC / GPU identification ---------------------------------
    // Build.SOC_MODEL alone is unreliable: some ROMs (incl. certain Huawei /
    // custom Android 16 builds) leave it blank, and users then see a generic
    // "unsupported" message. We combine Build fields, hidden system properties
    // and /proc/cpuinfo, and read the GL renderer through a tiny EGL context.
    enum class SocVendor { QUALCOMM, KIRIN, MEDIATEK, SAMSUNG, GOOGLE, UNKNOWN }

    data class SocInfo(
        val vendor: SocVendor,
        /** Snapdragon SM part number, e.g. 8750 for SM8750, or null. */
        val snapdragonPart: Int?,
        val raw: String,
    )

    @Volatile
    private var socCache: SocInfo? = null
    val socInfo: SocInfo
        get() = socCache ?: detectSoc().also { socCache = it }

    /**
     * et.245：Build.SOC_MODEL / SOC_MANUFACTURER 是 API 31（Android 12）才有的
     * 静态字段。在 Android 8~11 上哪怕只是"引用"这个字段，ART 解析时会直接抛
     * java.lang.NoSuchFieldError，把界面渲染整个带崩（et.244 真实崩溃栈：
     * detectSoc → vendorLabel → ModelListScreen）。所以一律走反射，
     * 拿不到就返回空串，交给下面的 ro.soc.model 系统属性兜底。
     */
    private fun buildStringField(name: String): String = try {
        if (Build.VERSION.SDK_INT < 31) "" else {
            (Build::class.java.getField(name).get(null) as? String).orEmpty()
        }
    } catch (_: Throwable) {
        ""
    }

    /** 安全的芯片型号读取（任何 API 级别都不会抛）。 */
    fun socModel(): String =
        buildStringField("SOC_MODEL").ifBlank { sysprop("ro.soc.model") }

    fun socManufacturer(): String =
        buildStringField("SOC_MANUFACTURER").ifBlank { sysprop("ro.soc.manufacturer") }

    private fun sysprop(name: String): String = try {
        val clz = Class.forName("android.os.SystemProperties")
        val m = clz.getMethod("get", String::class.java)
        (m.invoke(null, name) as? String).orEmpty()
    } catch (_: Throwable) {
        ""
    }

    private fun cpuInfoField(key: String): String = try {
        java.io.File("/proc/cpuinfo").bufferedReader().useLines { seq ->
            seq.mapNotNull { line ->
                val p = line.split(":", limit = 2)
                if (p.size == 2 && p[0].trim().equals(key, ignoreCase = true)) {
                    p[1].trim().takeIf { it.isNotBlank() }
                } else null
            }.firstOrNull()
        }.orEmpty()
    } catch (_: Throwable) {
        ""
    }

    private fun detectSoc(): SocInfo = try {
        detectSocInner()
    } catch (_: Throwable) {
        // 探测芯片属于"锦上添花"，任何 ROM 上的异常都不该让 App 闪退。
        SocInfo(SocVendor.UNKNOWN, null, "")
    }

    private fun detectSocInner(): SocInfo {
        val hay = listOf(
            socModel(),
            socManufacturer(),
            Build.HARDWARE,
            Build.BOARD,
            sysprop("ro.soc.model"),
            sysprop("ro.soc.manufacturer"),
            sysprop("ro.hardware"),
            cpuInfoField("Hardware"),
        ).joinToString(" ") { it.orEmpty() }.lowercase()

        // SM8750 / SM8750-AB / qcom sm8650 / QCS8550 / QCM8550 (原作者
        // alpha.10 4268815：QCS/QCM 也是 SM8550 同代 v73 HTP，之前正则只认 SM)。
        var part = Regex("(?:sm|qcs|qcm)\\D{0,2}(\\d{4})").find(hay)?.groupValues?.get(1)?.toIntOrNull()

        // Honor / OPPO / realme 等 ROM 经常把 Build.SOC_MODEL 留空，只在
        // ro.board.platform 里暴露高通内部代号（pineapple/sun/kalama/taro…）。
        // 之前只认 "sm8650" 这种字符串，这些机器就被误判成“不支持 NPU”。
        if (part == null) {
            val codename = listOf(
                sysprop("ro.board.platform"), Build.BOARD, Build.HARDWARE,
                sysprop("ro.hardware"),
            ).joinToString(" ").lowercase()
            val map = mapOf(
                "taro" to 8450, "kalama" to 8550, "pineapple" to 8650,
                "sun" to 8750, "volcano" to 8850, "cape" to 8550,
                "parrot" to 7450, "shima" to 7325, "yupik" to 7325,
                "holi" to 6375, "blair" to 4450, "khaje" to 6225,
                "bengal" to 6115,
            )
            part = map.entries.firstOrNull { codename.contains(it.key) }?.value
        }

        val vendor = when {
            hay.contains("kirin") || hay.contains("hisilicon") ||
                hay.contains("hisi") || hay.contains("麒麟") -> SocVendor.KIRIN
            part != null || hay.contains("qualcomm") || hay.contains("qcom") ||
                hay.contains("snapdragon") || hay.contains("adreno") -> SocVendor.QUALCOMM
            hay.contains("mediatek") || hay.contains("dimensity") ||
                hay.contains("helio") || hay.contains("mt6") || hay.contains("mt8") ->
                SocVendor.MEDIATEK
            hay.contains("exynos") || hay.contains("s5e") -> SocVendor.SAMSUNG
            hay.contains("tensor") || hay.contains("zuma") ||
                hay.contains("gs101") || hay.contains("gs201") -> SocVendor.GOOGLE
            else -> SocVendor.UNKNOWN
        }
        return SocInfo(vendor, part, hay.ifBlank { "unknown" })
    }

    fun snapdragonPart(): Int? = socInfo.snapdragonPart

    /**
     * et.242: 天玑高端机判定。天玑 9000 起步的 Mali-G710/G715/G720/G925 带
     * 可用的 vendor OpenCL，MNN 的 GPU 后端能在这些机器上真实出图；低端
     * 天玑（Helio/PowerVR）则必须留在 CPU，避免驱动段错误。
     * 平台代号来自 ro.board.platform：mt6983=D9000、mt6985=D9200、
     * mt6989=D9300、mt6991=D9400，mt6895/mt6893 等也按高端处理。
     */
    fun isHighEndMediaTek(context: Context): Boolean {
        if (socInfo.vendor != SocVendor.MEDIATEK) return false
        if (!is64Bit()) return false
        val plat = listOf(
            sysprop("ro.board.platform"), sysprop("ro.soc.model"),
            Build.BOARD, Build.HARDWARE,
        ).joinToString(" ").lowercase()
        val digits = Regex("mt(\\d{4})").find(plat)?.groupValues?.get(1)?.toIntOrNull()
        // et.286: 天玑 9000 是 mt6983，旧阈值 >=6890 把 6983 当成低端，
        // 导致部分天玑 9000 机被强制留在 CPU（GPU/OpenCL 与 512 画布都被降级）。
        val highEnd = digits != null && (digits >= 6890 || digits == 6983)
        if (!highEnd) return false
        val totalGb = totalRamBytes(context) / (1024.0 * 1024.0 * 1024.0)
        return totalGb >= 7.0
    }

    /**
     * et.255：中端天玑（如 G615/G57/G68/G76/G77）的 Mali 驱动带可用
     * OpenCL，之前被 isHighEndMediaTek 一刀切强制成 CPU，用户选了 GPU 仍
     * 以 ~20 秒/步纯 CPU 出图。这里按 GL_RENDERER 的 Mali 型号放行 >=G57
     * 的 Valhall/第四代 GPU；G52/G31 等低端仍强制 CPU，保留防崩护栏。
     */
    fun mediatekGpuCapable(): Boolean {
        if (socInfo.vendor != SocVendor.MEDIATEK) return false
        if (!is64Bit()) return false
        val r = glRenderer()?.lowercase().orEmpty()
        if (r.contains("powervr")) return false
        val digits = Regex("mali-g(\\d{2,4})").find(r)?.groupValues?.get(1)?.toIntOrNull()
            ?: return false
        return digits >= 57
    }

    /**
     * et.244：本机是否可用 Vulkan（MNN 官方开源后端，不需要任何厂商 NDA）。
     * 返回主版本号（1 表示 1.x），0 表示不可用。天玑 9000+ / 骁龙 8+ 的 Mali、
     * Adreno 都暴露 Vulkan 1.1+，个别 ROM 阉割了 OpenCL 但保留 Vulkan。
     */
    fun vulkanMajorVersion(context: Context): Int = runCatching {
        val pm = context.packageManager
        // 用字符串常量而不是 PackageManager.FEATURE_VULKAN，避免不同 compileSdk
        // 的 stub 缺该字段时编译不过。
        if (!pm.hasSystemFeature("android.hardware.vulkan")) return 0
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            // 反射调用 getSystemFeatureVersionInt(name, default)，返回 major*100+minor。
            val m = pm.javaClass.getMethod(
                "getSystemFeatureVersionInt", String::class.java, Int::class.javaPrimitiveType,
            )
            val v = (m.invoke(pm, "android.hardware.vulkan", 0) as? Int) ?: 0
            return if (v > 0) v / 100 else 1
        }
        1
    }.getOrDefault(0)

    fun supportsVulkan(context: Context): Boolean = vulkanMajorVersion(context) >= 1

    /** Localized short label of the detected chip vendor. */
    fun vendorLabel(): String = runCatching { when (socInfo.vendor) {
        SocVendor.QUALCOMM -> "高通骁龙"
        SocVendor.KIRIN -> "华为麒麟 (Hisilicon)"
        SocVendor.MEDIATEK -> "联发科 (MediaTek)"
        SocVendor.SAMSUNG -> "三星 Exynos"
        SocVendor.GOOGLE -> "Google Tensor"
        SocVendor.UNKNOWN -> "本机"
    } }.getOrDefault("本机")
    /**
     * Whether the device very likely exposes a usable OpenCL implementation for
     * the MNN GPU backend. Read from the GL renderer; the major mobile GPUs
     * (Adreno / Mali / Xclipse / PowerVR) all ship vendor OpenCL. MNN safely
     * falls back to CPU if dlopen(libOpenCL) fails at runtime.
     */
    @Volatile
    private var rendererCache: String? = null
    @Volatile
    private var rendererProbed = false

    @Suppress("DEPRECATION")
    fun glRenderer(): String? {
        if (rendererProbed) return rendererCache
        rendererProbed = true
        rendererCache = try {
            val dpy = (android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY))
                ?: return null
            val versions = IntArray(2)
            if (!android.opengl.EGL14.eglInitialize(dpy, versions, 0, versions, 1)) return null
            val attr = intArrayOf(
                android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_PBUFFER_BIT,
                android.opengl.EGL14.EGL_RENDERABLE_TYPE, 0x0004, // EGL_OPENGL_ES2_BIT
                android.opengl.EGL14.EGL_NONE,
            )
            val configs: Array<android.opengl.EGLConfig?> = arrayOfNulls(1)
            val num = IntArray(1)
            if (!android.opengl.EGL14.eglChooseConfig(dpy, attr, 0, configs, 0, 1, num, 0) ||
                num[0] == 0
            ) {
                android.opengl.EGL14.eglTerminate(dpy); return null
            }
            val pbuffer = android.opengl.EGL14.eglCreatePbufferSurface(
                dpy, configs[0], intArrayOf(
                    android.opengl.EGL14.EGL_WIDTH, 1,
                    android.opengl.EGL14.EGL_HEIGHT, 1,
                    android.opengl.EGL14.EGL_NONE,
                ), 0,
            )
            val cattr = intArrayOf(0x3098, 2, android.opengl.EGL14.EGL_NONE) // EGL_CONTEXT_CLIENT_VERSION
            val ctx = android.opengl.EGL14.eglCreateContext(
                dpy, configs[0], android.opengl.EGL14.EGL_NO_CONTEXT, cattr, 0,
            )
            if (ctx == android.opengl.EGL14.EGL_NO_CONTEXT) {
                android.opengl.EGL14.eglDestroySurface(dpy, pbuffer)
                android.opengl.EGL14.eglTerminate(dpy); return null
            }
            android.opengl.EGL14.eglMakeCurrent(dpy, pbuffer, pbuffer, ctx)
            val r = android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_RENDERER)
            android.opengl.EGL14.eglMakeCurrent(
                dpy, android.opengl.EGL14.EGL_NO_SURFACE,
                android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT,
            )
            android.opengl.EGL14.eglDestroyContext(dpy, ctx)
            android.opengl.EGL14.eglDestroySurface(dpy, pbuffer)
            android.opengl.EGL14.eglTerminate(dpy)
            r
        } catch (_: Throwable) {
            null
        }
        return rendererCache
    }

    /**
     * 2026-11：PowerVR（vivo/OPPO 天玑低端机常见）的 OpenCL 驱动在 MNN
     * 里初始化就崩，SD1.5 选 GPU 会直接闪退。只对 Adreno/Mali/Xclipse
     * 默认开 GPU；PowerVR 一律先走 CPU，用户仍可在设置里手动开。
     */
    fun openclRecommended(): Boolean {
        val r = glRenderer()?.lowercase().orEmpty()
        if (r.contains("powervr")) return false
        return r.contains("adreno") || r.contains("mali") ||
            r.contains("xclipse") ||
            // Fallback when the renderer can't be read: trust known ARM vendors.
            (r.isBlank() && socInfo.vendor in setOf(
                SocVendor.QUALCOMM, SocVendor.KIRIN,
                SocVendor.MEDIATEK, SocVendor.SAMSUNG,
            ))
    }

    // et.30: detailed OpenCL/GPU probe for diagnostics (not gating). Logs once.
    fun openclProbeReport(): String {
        val r = glRenderer().orEmpty()
        val vendor = when {
            r.contains("adreno", true) -> "Adreno"
            r.contains("mali", true) -> "Mali"
            r.contains("xclipse", true) -> "Xclipse"
            r.contains("powervr", true) -> "PowerVR"
            else -> "unknown"
        }
        val paths = listOf(
            "/system/lib/libOpenCL.so", "/system/lib64/libOpenCL.so",
            "/vendor/lib/libOpenCL.so", "/vendor/lib64/libOpenCL.so",
            "/system/vendor/lib/libOpenCL.so", "/system/vendor/lib64/libOpenCL.so",
            "/system/lib/egl/libGLES_mali.so", "/vendor/lib/egl/libGLES_mali.so",
        )
        val present = paths.filter { java.io.File(it).exists() }
        return "GL_RENDERER=$r vendor=$vendor openclPathsPresent=${present.joinToString(",")}"
    }

    /** Big DiT (Z-Image / FLUX.2 Klein / Qwen Image 2.1): arm64 + elite NPU. */
    fun canRunDit(): Boolean {
        if (!is64Bit()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        if (socInfo.vendor != SocVendor.QUALCOMM) return false
        return (snapdragonPart() ?: 0) >= 8750
    }

    /**
     * Anima DiT is the small 2B transformer (plus a 0.6B Qwen3 encoder), so it
     * has a lower floor than the 6B/8B FP8 packages: Snapdragon 8 Gen 2
     * (SM8550 / Hexagon V73) and newer, matching TurnipDream's published
     * compatibility range. Memory/storage are still enforced per model.
     */
    fun canRunAnimaDit(): Boolean {
        if (!is64Bit()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        if (socInfo.vendor != SocVendor.QUALCOMM) return false
        return (snapdragonPart() ?: 0) >= 8550
    }

    /** SDXL over QNN NPU: arm64 and an allowlisted recent Snapdragon. */
    fun canRunSdxlNpu(): Boolean {
        if (!is64Bit()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        if (socInfo.vendor != SocVendor.QUALCOMM) return false
        // SDXL QNN path validated on 8 Gen 3 (SM8650) and newer.
        return (snapdragonPart() ?: 0) >= 8650
    }

    fun totalRamBytes(context: Context): Long = try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
    } catch (_: Exception) {
        0L
    }

    fun availRamBytes(context: Context): Long = try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem
    } catch (_: Exception) {
        0L
    }

    /**
     * et.42: count "big" CPU cores by reading each online cpu's max frequency from
     * sysfs, and taking those at >=95% of the highest max freq found. We do NOT
     * hardcode cpu0-3 — topology varies; on the test device cpu0-3@2.3GHz are the
     * big cores and cpu4-7@1.8GHz the LITTLE ones. Falls back to a safe 4 when the
     * sysfs values are unreadable. Used to set RAYON_NUM_THREADS (the engine is a
     * rayon binary and ignores OMP_NUM_THREADS), avoiding 8-thread big.LITTLE thrash.
     */
    fun bigCoreCount(): Int {
        return runCatching {
            val freqs = mutableListOf<Int>()
            var cpu = 0
            while (cpu < 64) {
                // et.243：标准节点是 cpuinfo_max_freq，联发科/部分厂商只暴露
                // 旧的 cpu_max_freq。之前只读后者，高通/三星/麒麟机型全部读空，
                // bigCoreCount 退回默认 4 线程，8 核旗舰也只跑 4 核 —— 这正是
                // “高配手机生成慢/卡顿”的一个真实原因。
                val f = runCatching {
                    java.io.File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")
                        .readText().trim().toIntOrNull()
                }.getOrNull() ?: runCatching {
                    java.io.File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpu_max_freq")
                        .readText().trim().toIntOrNull()
                }.getOrNull()
                if (f != null && f in 100_000..8_000_000) freqs.add(f)
                cpu++
            }
            if (freqs.size < 2) return@runCatching 4
            val maxF = freqs.maxOrNull() ?: return@runCatching 4
            // et.281：旧阈值 90% 在 8 Elite（2 颗 4.32GHz 超大核 + 6 颗
            // 3.53GHz 性能核）上只数到 2 颗，天玑 9400（1 颗 3.62GHz +
            // 3 颗 3.3GHz）更只剩 1 颗，导致 MNN/DiT 只用 2 线程，CPU/GPU
            // 出图明显偏慢。70% 阈值把真正的性能核都纳入（排除 2GHz 级
            // 能效核），再按“留 2 核给系统、最多 6 线程”封顶，既快又不卡 UI。
            val big = freqs.count { it >= (maxF * 0.70).toInt() }
            val procs = Runtime.getRuntime().availableProcessors().coerceAtLeast(4)
            val cap = minOf(6, (procs - 2).coerceAtLeast(4))
            big.coerceAtLeast(2).coerceAtMost(cap)
        }.getOrDefault(4)
    }

    /**
     * SD1.5 long-edge ceiling adapts to total RAM (64-aligned):
     * ≤6 GB → 512; ≤10 GB → 640; >10 GB → 768. Kept conservative so the
     * MNN fp16 UNet does not OOM on mid-range phones.
     */
    /**
     * et.41: extremely constrained 32-bit device (armeabi-v7a, ~2-3GB RAM, no
     * fp16/dotprod like the PowerVR Rogue GE8320). Even 384 long edge gets SIGKILL'd
     * mid-diffusion (code 137), so we fall to the smallest stable SD1.5 canvas.
     */
    fun extremeLowRam(context: Context): Boolean {
        // 2026-12: 16GB 存储 / 3GB 运存的低配机很多是 64 位系统。以前这里只认
        // 32 位，导致 3GB 的 64 位机仍按 384 长边出图，很容易被 LMK 杀掉后
        // 显示“不可用”。按物理内存判断，3.5GB 以下统一进低内存保护档。
        val total = totalRamBytes(context)
        if (total <= 0L) return false
        return total <= 3500L * 1024 * 1024 // ~3.4GB
    }

    /** 剩余空间紧张的 16GB 存储机型：应缩小图片/HTTP 缓存，避免把空间吃满。 */
    fun lowStorage(context: Context): Boolean {
        val free = freeStorageBytes(context)
        return free in 1L..(4L * 1024 * 1024 * 1024)
    }

    /**
     * et.283：非骁龙低端 CPU 平台的**实际**画布上限。旧代码只在
     * BackendService 启动时打印了这个 clamp，BackgroundGenerationService
     * 发请求时仍用 UI 的 384×384，导致日志写 256、引擎实际跑 384，
     * 32 位低端机（如 MT6762 + PowerVR GE8320）8 步也卡在 95% 很久。
     * 现在 UI 默认、请求构造、后端启动共用同一个上限；0 表示不限制。
     */
    fun nonQualcommCpuCanvasCap(context: Context): Int {
        if (socInfo.vendor == SocVendor.QUALCOMM) return 0
        val highEndMtk = isHighEndMediaTek(context)
        val gpuCapableMtk = mediatekGpuCapable()
        val totalGb = totalRamBytes(context) / (1024.0 * 1024.0 * 1024.0)
        return when {
            highEndMtk || gpuCapableMtk -> 512
            totalGb <= 4.0 -> 256
            else -> 384
        }
    }

    fun sd15LongEdgeForRam(context: Context): Int {
        // et.41: worst tier first — 256 long edge (a multiple of 8, engine-accepted).
        if (extremeLowRam(context)) return 256
        // et.30: 32-bit (armeabi-v7a) address space is ~2-3GB; 512 on a 32-bit
        // device triggers SIGKILL (exit 137) mid-diffusion. Cap 32-bit to 384.
        if (!is64Bit()) return minOf(384, nonQualcommCpuCanvasCap(context).let {
            if (it > 0) it else 384
        })
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        // et.39: low-RAM / isLowRamDevice devices default to the safe 384 long edge
        // (and batch is forced to 1 elsewhere) to avoid code=137 under memory pressure.
        if (am.isLowRamDevice) return minOf(384, nonQualcommCpuCanvasCap(context).let {
            if (it > 0) it else 384
        })
        val total = totalRamBytes(context)
        val gb = total / (1024.0 * 1024.0 * 1024.0)
        val ramBased = when {
            gb <= 4.0 -> 384
            gb <= 6.0 -> 512
            gb <= 10.0 -> 640
            else -> 768
        }
        val capped = nonQualcommCpuCanvasCap(context).let {
            if (it > 0) minOf(ramBased, it) else ramBased
        }
        // 用户在设置里选的引擎档位优先；AUTO 时仍按内存自适应。
        val mode = EngineProfile.selected(context)
        return if (mode == EngineProfile.Mode.AUTO) {
            capped
        } else {
            minOf(capped, EngineProfile.longEdgeCap(context))
        }
    }

    /** Free bytes on the shared external volume where models are stored. */
    fun freeStorageBytes(context: Context): Long = try {
        val root = runCatching { Storage.root(context) }.getOrNull()
        val path = root?.takeIf { it.exists() }?.absolutePath
            ?: Environment.getExternalStorageDirectory().absolutePath
        StatFs(path).availableBytes
    } catch (_: Exception) {
        0L
    }

    /**
     * Whether a model entry should even be listed on this device.
     *
     * et.18: every catalog model is LISTED on every device, including on
     * 32-bit phones. Models the device cannot actually run are rendered with a
     * lock and their download is blocked with a precise reason
     * ([gateReason]), so users can see what exists and what a better device
     * would unlock, instead of the tab silently looking empty/broken.
     */
    fun isListable(
        isDit: Boolean,
        runOnCpu: Boolean,
        isSdxlNpu: Boolean,
    ): Boolean = true

    /**
     * Why a non-CPU model cannot run/download on this device, or null when it
     * is usable. Order: ABI first (32-bit cannot even load the arm64 engine),
     * then NPU/SoC generation, Android version, RAM, then free storage.
     *
     * Returns a machine reason string consumed by the UI's localized message.
     */
    fun gateReason(
        context: Context,
        isDit: Boolean,
        isSdxl: Boolean,
        ramRequiredBytes: Long,
        storageRequiredBytes: Long,
        isAnimaDit: Boolean = false,
    ): String? {
        if (!is64Bit()) return REASON_ABI
        if (isDit || isSdxl) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return REASON_ANDROID
            // The flagship NPU/DiT/SDXL stack is built only on Qualcomm Adreno
            // (QNN). Give Kirin/MediaTek/Exynos users a precise vendor message
            // instead of a generic "model too new" one.
            if (socInfo.vendor != SocVendor.QUALCOMM) return REASON_NPU_VENDOR
            if (isDit && isAnimaDit && !canRunAnimaDit()) return REASON_NPU_ANIMA
            if (isDit && !isAnimaDit && !canRunDit()) return REASON_NPU_DIT
            if (isSdxl && !canRunSdxlNpu()) return REASON_NPU_SDXL
        }
        // et.285: 16GB 手机（以及 12GB 标称机）在 Android 里 totalMem 往往
        // 只有 15.2/11.3GiB，严格按 16GiB/12GiB 比较会把真机误判成“设备受限”；
        // 可用内存也是实时波动值，用户刚清完后台仍被 70% 阈值拦住。改为按
        // 物理总内存留 2GiB 系统/厂商换算余量，且不再用瞬时 availMem 做硬门禁
        //（真 OOM 由后端日志/系统 LMK 决定，界面不再提前吓退）。
        val total = totalRamBytes(context)
        val required = ramRequiredBytes
        if (required > 0) {
            val tolerance = if (required >= 12L * 1024 * 1024 * 1024) {
                2L * 1024 * 1024 * 1024
            } else {
                0L
            }
            if (total > 0 && total < required - tolerance) return REASON_RAM
        }
        if (storageRequiredBytes > 0 &&
            freeStorageBytes(context) < storageRequiredBytes
        ) return REASON_STORAGE
        return null
    }

    const val REASON_ABI = "abi"
    const val REASON_ANDROID = "android"
    const val REASON_NPU_DIT = "npu_dit"
    const val REASON_NPU_ANIMA = "npu_anima"
    const val REASON_NPU_SDXL = "npu_sdxl"
    const val REASON_NPU_VENDOR = "npu_vendor"
    const val REASON_RAM = "ram"
    const val REASON_STORAGE = "storage"
}
