package io.github.xororz.localdream.data

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import io.github.xororz.localdream.ui.theme.ThemePreset

enum class DarkModePreference { SYSTEM, LIGHT, DARK }

data class ThemeState(
    // et.285: 用户要求默认主题改为蓝色/浅蓝色：关闭壁纸动态取色，默认 OCEAN。
    val dynamicColor: Boolean = false,
    val preset: ThemePreset = ThemePreset.OCEAN,
    val darkMode: DarkModePreference = DarkModePreference.SYSTEM,
)

class ThemePreferences(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(): ThemeState {
        val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val darkMode = prefs.getString(KEY_DARK_MODE, null)
            ?.let { name -> runCatching { DarkModePreference.valueOf(name) }.getOrNull() }
            ?: DarkModePreference.SYSTEM
        // et.285: 老版本默认是动态取色 + TANGERINE。升级到本版时一次性迁移到
        // 蓝色 OCEAN（尊重深色/浅色/跟随系统设置）；之后用户在设置里改主题会
        // 写入 KEY_BLUE_DEFAULT，不再覆盖用户选择。
        if (!prefs.getBoolean(KEY_BLUE_DEFAULT, false)) {
            val migrated = ThemeState(
                dynamicColor = false,
                preset = ThemePreset.OCEAN,
                darkMode = darkMode,
            )
            write(migrated)
            return migrated
        }
        val dynamic = supportsDynamic && prefs.getBoolean(KEY_DYNAMIC, false)
        val preset = prefs.getString(KEY_PRESET, null)
            ?.let { name -> runCatching { ThemePreset.valueOf(name) }.getOrNull() }
            ?: ThemePreset.OCEAN
        return ThemeState(dynamic, preset, darkMode)
    }

    fun write(state: ThemeState) {
        prefs.edit {
            putBoolean(KEY_DYNAMIC, state.dynamicColor)
            putString(KEY_PRESET, state.preset.name)
            putString(KEY_DARK_MODE, state.darkMode.name)
            putBoolean(KEY_BLUE_DEFAULT, true)
        }
    }

    companion object {
        private const val PREFS_NAME = "theme_prefs"
        private const val KEY_DYNAMIC = "dynamic_color"
        private const val KEY_PRESET = "preset"
        private const val KEY_DARK_MODE = "dark_mode"
        private const val KEY_BLUE_DEFAULT = "blue_default_v2"
    }
}
