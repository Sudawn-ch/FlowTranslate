package org.flowtranslate

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun styleBall(view: ImageView, colors: Palette, appearance: Appearance) {
    view.setImageResource(listOf(R.drawable.flow_mark, R.drawable.flow_region, R.drawable.flow_lines)
        .getOrElse(appearance.number("ballIcon")) { R.drawable.flow_mark })
    view.setColorFilter(colors.onAccent)
    view.background = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(colors.accent)
        setStroke(view.context.dp(1), if (colors.dark) 0x30ffffff else 0x18000000)
    }
    val padding = view.context.dp(appearance.number("ballSize") / 4)
    view.setPadding(padding, padding, padding, padding)
    view.alpha = appearance.number("ballOpacity") / 100f
}

@SuppressLint("ClickableViewAccessibility")
internal class FloatingBall(
    context: Context, private val manager: WindowManager, private val prefs: Preferences,
    val frame: WindowManager.LayoutParams, select: () -> Unit
) : FrameLayout(context) {
    private val appearance = Appearance(prefs)
    private val safe = safeScreen(manager)
    private val origin = manager.currentWindowMetrics.bounds
    private val size = context.dp(appearance.number("ballSize"))
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val maxX = (safe.right - size).coerceAtLeast(safe.left)
    private val maxY = (safe.bottom - size).coerceAtLeast(safe.top)
    private val docking = appearance.enabled("ballDock")
    private var left = appearance.ballLeft
    private var horizontal = prefs.data.getFloat("ballHorizontal", if (left) 0f else 1f).coerceIn(0f, 1f)
    private var fraction = prefs.data.getFloat("ballFraction",
        prefs.data.getInt("ballY", safe.height() / 2).toFloat() / (maxY - safe.top).coerceAtLeast(1)).coerceIn(0f, 1f)
    private val icon = ImageView(context).apply { styleBall(this, appearance.palette(context), appearance) }
    private var startX = 0f
    private var startY = 0f
    private var oldX = 0
    private var oldY = 0
    private var dragged = false
    private val idle = Runnable { place(hidden = true); update() }

    init {
        addView(icon, LayoutParams(size, size))
        contentDescription = "框选区域翻译"
        isFocusable = true
        place()
        setOnClickListener { feedback(); select() }
        isHapticFeedbackEnabled = appearance.enabled("ballHaptic")
        setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    removeCallbacks(idle)
                    place()
                    update()
                    startX = event.rawX
                    startY = event.rawY
                    oldX = frame.x + origin.left
                    oldY = frame.y + origin.top
                    dragged = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startX
                    val dy = event.rawY - startY
                    if (dragged || abs(dx) > slop || abs(dy) > slop) {
                        dragged = true
                        frame.x = (oldX + dx.roundToInt()).coerceIn(safe.left, maxX) - origin.left
                        frame.y = (oldY + dy.roundToInt()).coerceIn(safe.top, maxY) - origin.top
                        update()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragged && event.actionMasked == MotionEvent.ACTION_UP) {
                        left = frame.x + origin.left + size / 2 < safe.centerX()
                        horizontal = fraction(frame.x + origin.left, safe.left, maxX)
                        fraction = fraction(frame.y + origin.top, safe.top, maxY)
                        prefs.data.edit().putBoolean("ballLeft", left).putFloat("ballFraction", fraction)
                            .putFloat("ballHorizontal", horizontal).apply()
                        place()
                        update()
                    } else if (dragged) {
                        place()
                        update()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP &&
                        event.eventTime - event.downTime < ViewConfiguration.getLongPressTimeout()) {
                        performClick()
                    }
                    scheduleIdle()
                }
            }
            true
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); scheduleIdle() }
    override fun onDetachedFromWindow() {
        removeCallbacks(idle)
        super.onDetachedFromWindow()
    }

    private fun feedback() {
        if (isHapticFeedbackEnabled) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun scheduleIdle() {
        if (isAttachedToWindow && docking && appearance.enabled("ballHide")) postDelayed(idle, 2000)
    }

    private fun update() { if (isAttachedToWindow) manager.updateViewLayout(this, frame) }

    private fun fraction(value: Int, low: Int, high: Int) =
        ((value - low).toFloat() / (high - low).coerceAtLeast(1)).coerceIn(0f, 1f)

    private fun place(hidden: Boolean = false) {
        val offset = if (hidden) size * appearance.number("ballPeek") / 100 else 0
        frame.width = size - offset
        frame.height = size
        frame.x = (if (docking) { if (left) safe.left else maxX + offset }
            else safe.left + ((maxX - safe.left) * horizontal).roundToInt()) - origin.left
        frame.y = safe.top + ((maxY - safe.top) * fraction).roundToInt() - origin.top
        icon.layoutParams = LayoutParams(size, size, Gravity.TOP or Gravity.LEFT)
        icon.translationX = if (left) -offset.toFloat() else 0f
    }
}
