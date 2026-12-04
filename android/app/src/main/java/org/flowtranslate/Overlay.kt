
package org.flowtranslate

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.roundToInt

internal fun safeScreen(manager: WindowManager): Rect {
    val metrics = manager.currentWindowMetrics
    val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.mandatorySystemGestures()
    )
    val bounds = metrics.bounds
    return Rect(bounds.left + insets.left, bounds.top + insets.top, bounds.right - insets.right,
        bounds.bottom - insets.bottom)
}

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

internal class RegionView(
    context: Context,
    private val colors: Palette = Palette(false, Appearance.BLUE, false),
    private val finished: (Rect?) -> Unit
) : FrameLayout(context) {
    private val minSize = context.dp(24)
    private val handleHit = context.dp(28)
    private val origin = IntArray(2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var region: RegionBox? = null
    private var saved: RegionBox? = null
    private var gesture: RegionGesture? = null
    private val drawing: View = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val rect = region
            canvas.save()
            if (rect != null) canvas.clipOutRect(rect.left, rect.top, rect.right, rect.bottom)
            canvas.drawColor(0x38000000)
            canvas.restore()
            if (rect == null) return
            paint.style = Paint.Style.STROKE
            paint.color = Color.WHITE
            paint.strokeWidth = context.dp(4).toFloat()
            canvas.drawRect(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(), paint)
            paint.color = colors.accent
            paint.strokeWidth = context.dp(2).toFloat()
            canvas.drawRect(rect.left.toFloat(), rect.top.toFloat(), rect.right.toFloat(), rect.bottom.toFloat(), paint)
            paint.style = Paint.Style.FILL
            for (x in intArrayOf(rect.left, rect.right)) for (y in intArrayOf(rect.top, rect.bottom)) {
                paint.color = Color.WHITE
                canvas.drawCircle(x.toFloat(), y.toFloat(), context.dp(10).toFloat(), paint)
                paint.color = colors.accent
                canvas.drawCircle(x.toFloat(), y.toFloat(), context.dp(7).toFloat(), paint)
            }
        }

        override fun performClick(): Boolean = super.performClick()

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x.roundToInt().coerceIn(0, width)
            val y = event.y.roundToInt().coerceIn(0, height)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    saved = region
                    gesture = RegionGesture(x, y, region, width, height, handleHit, minSize)
                    controls.visibility = INVISIBLE
                    hint.visibility = INVISIBLE
                }
                MotionEvent.ACTION_MOVE -> if (gesture != null) {
                    region = gesture?.update(x, y)
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    region = gesture?.update(x, y)?.takeIf { it.width >= minSize && it.height >= minSize } ?: saved
                    gesture = null
                    placeControls()
                    invalidate()
                    performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    region = saved
                    gesture = null
                    placeControls()
                    invalidate()
                }
            }
            return true
        }
    }
    private val submit = colors.button(context, "翻译", primary = true) {
        val selection = region ?: return@button
        drawing.getLocationOnScreen(origin)
        finished(Rect(selection.left + origin[0], selection.top + origin[1],
            selection.right + origin[0], selection.bottom + origin[1]))
    }.apply {
        isEnabled = false
    }
    private val hint = colors.text(context, "拖动框选要翻译的文字", 15, bold = true).apply {
        setPadding(context.dp(14), context.dp(9), context.dp(14), context.dp(9))
        background = colors.shape(context, colors.surface, 16)
    }
    private val controls = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
        background = colors.shape(context, colors.surface, 20)
        addView(submit, LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = context.dp(4) })
        addView(colors.button(context, "取消") { finished(null) }, LinearLayout.LayoutParams(0, -1, 1f))
    }

    init {
        addView(drawing, LayoutParams(-1, -1))
        addView(hint, LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = context.dp(12)
        })
        addView(controls, LayoutParams(context.dp(184), context.dp(54), Gravity.TOP or Gravity.LEFT))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        placeControls(w, h)
    }

    private fun placeControls(w: Int = width, h: Int = height) {
        val rect = region
        val spacing = context.dp(12)
        val rowWidth = context.dp(212).coerceAtMost(w)
        val rowHeight = context.dp(56)
        submit.isEnabled = rect != null
        submit.alpha = if (rect == null) .48f else 1f
        hint.visibility = if (rect == null) VISIBLE else GONE
        controls.visibility = VISIBLE
        controls.layoutParams = (controls.layoutParams as LayoutParams).apply {
            width = rowWidth
            height = rowHeight
            leftMargin = ((rect?.right ?: (w - spacing)) - rowWidth).coerceIn(0, (w - rowWidth).coerceAtLeast(0))
            topMargin = when {
                rect == null -> h - rowHeight - spacing
                rect.bottom + spacing + rowHeight <= h -> rect.bottom + spacing
                rect.top - spacing - rowHeight >= 0 -> rect.top - spacing - rowHeight
                else -> h - rowHeight
            }.coerceAtLeast(0)
        }
    }
}
