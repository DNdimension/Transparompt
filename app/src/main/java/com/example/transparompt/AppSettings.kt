package com.example.transparompt

import android.content.Context
import android.content.SharedPreferences

/**
 * Shared preferences for the teleprompter. Both the settings activity and the
 * overlay service read/write through this object so changes apply live.
 */
object AppSettings {

    private const val PREFS_NAME = "transparompt_prefs"

    const val KEY_CONTENT = "content"
    const val KEY_FONT_SIZE = "font_size"
    const val KEY_TEXT_COLOR = "text_color"
    const val KEY_BG_OPACITY = "bg_opacity"
    const val KEY_SPEED = "scroll_speed"
    const val KEY_MIRROR = "mirror"
    const val KEY_AUTO_MINIMIZE = "auto_minimize"
    const val KEY_POS_X = "overlay_pos_x"
    const val KEY_POS_Y = "overlay_pos_y"

    const val DEFAULT_FONT_SIZE = 30
    const val DEFAULT_BG_OPACITY = 35
    const val DEFAULT_SPEED = 25
    const val DEFAULT_TEXT_COLOR = 0xFFFFFFFF.toInt()

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Slider value (0..100) mapped to scrolling speed, in dp per second. */
    fun speedDpPerSecond(speed: Int): Float = speed.coerceIn(0, 100) * 1.8f
}
