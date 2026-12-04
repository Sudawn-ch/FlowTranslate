package org.flowtranslate

import kotlin.math.abs

internal data class RegionBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    fun contains(x: Int, y: Int) = x in left..right && y in top..bottom
}

internal fun cropBox(area: RegionBox, surface: RegionBox, width: Int, height: Int): RegionBox {
    fun x(value: Int) = ((value - surface.left).toDouble() * width / surface.width).coerceIn(0.0, width.toDouble())
    fun y(value: Int) = ((value - surface.top).toDouble() * height / surface.height).coerceIn(0.0, height.toDouble())
    return RegionBox(kotlin.math.ceil(x(area.left)).toInt(), kotlin.math.ceil(y(area.top)).toInt(),
        kotlin.math.floor(x(area.right)).toInt(), kotlin.math.floor(y(area.bottom)).toInt())
}

internal class RegionGesture(
    private val x: Int, private val y: Int, private val box: RegionBox?,
    private val width: Int, private val height: Int, private val handle: Int, private val minimum: Int
) {
    private val corner = box?.let {
        listOf(it.left to it.top, it.right to it.top, it.left to it.bottom, it.right to it.bottom)
            .withIndex().filter { (_, point) -> abs(point.first - x) <= handle && abs(point.second - y) <= handle }
            .minByOrNull { (_, point) -> abs(point.first - x) + abs(point.second - y) }?.index
    }

    fun update(rawX: Int, rawY: Int): RegionBox {
        val px = rawX.coerceIn(0, width)
        val py = rawY.coerceIn(0, height)
        if (box != null && corner != null) {
            val left = corner == 0 || corner == 2
            val top = corner < 2
            return RegionBox(
                if (left) px.coerceAtMost(box.right - minimum) else box.left,
                if (top) py.coerceAtMost(box.bottom - minimum) else box.top,
                if (left) box.right else px.coerceAtLeast(box.left + minimum),
                if (top) box.bottom else py.coerceAtLeast(box.top + minimum)
            )
        }
        if (box != null && box.contains(x, y)) {
            val left = (box.left + px - x).coerceIn(0, (width - box.width).coerceAtLeast(0))
            val top = (box.top + py - y).coerceIn(0, (height - box.height).coerceAtLeast(0))
            return RegionBox(left, top, left + box.width, top + box.height)
        }
        return RegionBox(minOf(x, px), minOf(y, py), maxOf(x, px), maxOf(y, py))
    }
}
