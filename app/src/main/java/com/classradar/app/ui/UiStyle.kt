package com.classradar.app.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.Window
import androidx.core.view.WindowCompat
import com.classradar.app.R

object UiStyle {
    const val BRAUN_YELLOW = 0xFFF2B300.toInt()
    const val BRAUN_INK = 0xFF222221.toInt()
    const val BRAUN_WINDOW_LIGHT = 0xFF262624.toInt()
    const val BRAUN_WINDOW_DARK = 0xFF0F0F0E.toInt()
    const val BRAUN_LED_GREEN = 0xFF3C8F5A.toInt()

    fun isBraun(context: Context): Boolean = context.getString(R.string.ui_style) == "braun"

    fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    fun applyNavigationBarContrast(window: Window) {
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.O) {
            window.navigationBarColor = BRAUN_INK
        } else {
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = !isNight(window.context)
        }
    }

    fun braunWindowColor(context: Context): Int =
        if (isNight(context)) BRAUN_WINDOW_DARK else BRAUN_WINDOW_LIGHT
}
