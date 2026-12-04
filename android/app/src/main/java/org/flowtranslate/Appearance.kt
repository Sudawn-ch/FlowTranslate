package org.flowtranslate

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.widget.Button
import android.widget.TextView
import kotlin.math.pow

internal class Appearance(private val prefs: Preferences) {
    private val data get() = prefs.data
    fun number(key: String) = data.getInt(key, numbers.getValue(key))
    fun enabled(key: String) = data.getBoolean(key, flags.getValue(key))
    val accent get() = data.getInt("accent", BLUE) or 0xff000000.toInt()
    val style get() = number("translationStyle").coerceIn(0, 3)
    val showOriginal get() = prefs.mode == 1
    val cloudDefault get() = enabled("cloudDefault") && prefs.base.isNotBlank() && prefs.model.isNotBlank()
    val ballLeft get() = data.getBoolean("ballLeft", data.getInt("ballX", 1) == 0)

    fun palette(context: Context): Palette {
        val dark = when (number("theme")) {
            1 -> false
            2 -> true
            else -> context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        return Palette(dark, accent, enabled("contrast"))
    }

    fun context(base: Context): Context {
        val dark = palette(base).dark
        return ContextThemeWrapper(base, R.style.AppTheme).apply {
            applyOverrideConfiguration(Configuration().apply {
                uiMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            })
        }
    }

    fun preset(index: Int) {
        data.edit().putInt("font", listOf(15, 18, 20)[index])
            .putInt("sourceFont", listOf(13, 15, 17)[index]).putInt("lineSpace", listOf(15, 35, 48)[index])
            .putInt("paragraphSpace", listOf(10, 16, 20)[index]).putInt("panelRadius", listOf(18, 28, 20)[index])
            .putInt("panelOpacity", listOf(98, 96, 100)[index]).putInt("panelHeight", listOf(56, 66, 75)[index])
            .putBoolean("contrast", index == 2).apply()
    }

    fun reset(themeOnly: Boolean) {
        val keys = if (themeOnly) setOf("theme", "accent", "contrast") else
            numbers.keys + flags.keys + setOf("accent", "font", "mode", "source", "manualSource", "target",
                "ballLeft", "ballFraction", "ballHorizontal", "ballX", "ballY")
        val edit = data.edit()
        keys.forEach { edit.remove(it) }
        edit.apply()
    }

    companion object {
        val BLUE = 0xff2467de.toInt()
        private val numbers = mapOf(
            "theme" to 0, "sourceFont" to 14, "lineSpace" to 28, "paragraphSpace" to 14,
            "panelRadius" to 26, "panelOpacity" to 97, "panelHeight" to 66, "translationStyle" to 0,
            "ballSize" to 48, "ballOpacity" to 95, "ballIcon" to 0, "ballPeek" to 35
        )
        private val flags = mapOf(
            "contrast" to false, "cloudDefault" to false, "terms" to true, "notes" to true,
            "keepEnglish" to false, "ballDock" to true, "ballHide" to false, "ballHaptic" to true
        )
        val ballKeys = (numbers.keys + flags.keys).filter { it.startsWith("ball") }.toSet() +
            setOf("ballLeft", "ballFraction", "ballHorizontal", "ballX", "ballY")
        val paletteKeys = setOf("theme", "accent", "contrast")
        val readerKeys = setOf("font", "sourceFont", "mode", "lineSpace", "paragraphSpace",
            "panelRadius", "panelOpacity", "panelHeight", "terms", "notes")
    }
}

internal class Palette(val dark: Boolean, val accent: Int, highContrast: Boolean) {
    val background = if (dark) 0xff101116.toInt() else 0xfff4f5f8.toInt()
    val surface = if (dark) 0xff1c1e25.toInt() else Color.WHITE
    val muted = if (dark) 0xff292d37.toInt() else 0xffe9edf4.toInt()
    val ink = if (dark) Color.WHITE else 0xff151925.toInt()
    val secondary = if (highContrast) ink else if (dark) 0xffc5ccda.toInt() else 0xff515c70.toInt()
    val onAccent = if (luminance(accent) > .179) Color.BLACK else Color.WHITE
    val link = if ((luminance(accent) + .05) / (luminance(surface) + .05) in (1 / 4.5)..4.5)
        ink else accent

    fun shape(context: Context, color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = context.dp(radius).toFloat()
    }

    fun text(context: Context, value: String, size: Int, bold: Boolean = false, quiet: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(if (quiet) secondary else ink)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    fun button(context: Context, title: String, primary: Boolean = false, action: () -> Unit) =
        Button(context).apply {
            text = title
            textSize = 15f
            gravity = Gravity.CENTER
            isAllCaps = false
            minimumHeight = context.dp(48)
            minWidth = 0
            stateListAnimator = null
            setPadding(context.dp(10), context.dp(7), context.dp(10), context.dp(7))
            setTextColor(if (primary) onAccent else ink)
            val fill = if (primary) accent else muted
            background = RippleDrawable(ColorStateList.valueOf(if (primary && onAccent == Color.WHITE) 0x33ffffff
                else 0x22000000), shape(context, fill, 15), null)
            setOnClickListener { action() }
        }
}

private fun luminance(color: Int): Double {
    fun linear(channel: Int): Double {
        val value = channel / 255.0
        return if (value <= .04045) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
    }
    return .2126 * linear(Color.red(color)) + .7152 * linear(Color.green(color)) + .0722 * linear(Color.blue(color))
}
