package com.hxlh50k.zuxosmultitaskenhance

import android.content.Context
import android.provider.Settings
import android.util.Log

/**
 * Persists the 3-way recents layout mode using ZUXOS's native Settings.System key.
 * Native ZUXOS treats `1` as 2-row grid and any non-1 value (`0` or `2`) as horizontal,
 * so storing `2` for stacked mode degrades gracefully to single-row if the module is disabled.
 */
internal object OverviewModeStore {
    const val SETTINGS_KEY = "user_overview_show_as_grid"

    const val MODE_SINGLE_ROW = 0
    const val MODE_GRID = 1
    const val MODE_STACKED = 2

    @Volatile
    private var cachedMode: Int = MODE_GRID

    @Volatile
    private var hasCached: Boolean = false

    fun read(context: Context): Int {
        return try {
            val raw = Settings.System.getInt(context.contentResolver, SETTINGS_KEY, MODE_GRID)
            val normalized = when (raw) {
                MODE_SINGLE_ROW, MODE_GRID, MODE_STACKED -> raw
                else -> MODE_SINGLE_ROW
            }
            cachedMode = normalized
            hasCached = true
            normalized
        } catch (t: Throwable) {
            Log.w(HookUtils.TAG, "Failed to read $SETTINGS_KEY", t)
            cachedMode
        }
    }

    fun current(context: Context? = null): Int {
        if (!hasCached && context != null) {
            return read(context)
        }
        return cachedMode
    }

    fun write(context: Context, mode: Int) {
        val normalized = when (mode) {
            MODE_SINGLE_ROW, MODE_GRID, MODE_STACKED -> mode
            else -> MODE_SINGLE_ROW
        }
        cachedMode = normalized
        hasCached = true
        try {
            Settings.System.putInt(context.contentResolver, SETTINGS_KEY, normalized)
        } catch (t: Throwable) {
            Log.w(HookUtils.TAG, "Failed to write $SETTINGS_KEY=$normalized", t)
        }
    }

    fun isHorizontal(mode: Int): Boolean = mode != MODE_GRID

    fun isStacked(mode: Int): Boolean = mode == MODE_STACKED

    fun nextMode(mode: Int): Int = when (mode) {
        MODE_GRID -> MODE_SINGLE_ROW
        MODE_SINGLE_ROW -> MODE_STACKED
        else -> MODE_GRID
    }

    fun modeLabel(mode: Int): String = when (mode) {
        MODE_GRID -> "双行平铺"
        MODE_SINGLE_ROW -> "单行平铺"
        MODE_STACKED -> "堆叠样式"
        else -> "单行平铺"
    }
}
