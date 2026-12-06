package io.github.xororz.localdream.utils

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * 应用图标切换：清单里为每个图标声明一个 activity-alias（桌面入口），
 * 切换时只启用目标别名、禁用其余别名，保证桌面始终只有一个入口。
 */
object LauncherIconManager {

    const val PREFS = "app_prefs"
    const val KEY = "launcher_icon_style"
    const val DEFAULT_ID = "ngtm"

    data class Style(
        val id: String,
        val alias: String,
        val label: String,
        val desc: String,
    )

    val styles = listOf(
        Style("ngtm", ".IconNgtm", "NIGTM 字标", "白底，完整简称"),
        Style("et", ".IconEt", "经典 ET", "et.261 及更早"),
        Style("n", ".IconMinimalN", "极简 N", "et.262 单线 N"),
    )

    private fun component(ctx: Context, style: Style): ComponentName =
        ComponentName(ctx.packageName, ctx.packageName + style.alias)

    /** 当前选中的图标 id；没手动选过时以清单默认值为准。 */
    fun selected(ctx: Context): String {
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        if (saved != null && styles.any { it.id == saved }) return saved
        return currentEnabled(ctx)
    }

    fun currentEnabled(ctx: Context): String {
        val pm = ctx.packageManager
        for (s in styles) {
            val state = pm.getComponentEnabledSetting(component(ctx, s))
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return s.id
        }
        return DEFAULT_ID
    }

    /** 先启用目标再禁用其它，任何时刻都不会出现「一个入口都没有」。 */
    fun apply(ctx: Context, id: String): Boolean {
        val target = styles.firstOrNull { it.id == id } ?: return false
        val pm = ctx.packageManager
        return try {
            pm.setComponentEnabledSetting(
                component(ctx, target),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            styles.filter { it.id != id }.forEach {
                pm.setComponentEnabledSetting(
                    component(ctx, it),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, id).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 覆盖安装后，已选图标的状态一般会保留；但早期版本升级上来时可能出现
     * 默认入口与已选入口同时启用（桌面出现两个图标），启动时校正一次。
     */
    fun ensureApplied(ctx: Context) {
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return
        val target = styles.firstOrNull { it.id == saved } ?: return
        val pm = ctx.packageManager
        val enabledCount = styles.count {
            val state = pm.getComponentEnabledSetting(component(ctx, it))
            state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && it.id == DEFAULT_ID)
        }
        val targetOn = pm.getComponentEnabledSetting(component(ctx, target)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        if (enabledCount != 1 || !targetOn) apply(ctx, saved)
    }

    /**
     * 部分桌面（MIUI/ColorOS/老华为）会缓存旧图标，只发 PACKAGE_CHANGED 不刷新。
     * 用户确认后彻底重启进程，让桌面重新读取 activity-alias。
     */
    fun relaunch(ctx: Context) {
        val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = android.app.PendingIntent.getActivity(
            ctx, 0x1C0, intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        runCatching {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
            am.set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 600L, pending)
        }
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
