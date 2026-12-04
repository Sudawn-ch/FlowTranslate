package org.flowtranslate

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.yield
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class TargetWindow(val id: Int, val packageName: String, val bounds: Rect)
internal data class RegionRead(val blocks: List<Block>, val needsOcr: Boolean)

internal class RegionSource(private val service: AccessibilityService, private val product: Product, private val prefs: Preferences) {
    fun target(): TargetWindow? {
        val root = service.rootInActiveWindow ?: return null
        try {
            val name = root.packageName?.toString()?.lowercase().orEmpty()
            if (name.isBlank() || name == service.packageName || name in prefs.blocked ||
                name in sensitiveApps || sensitivePackage.containsMatchIn(name)) return null
            val bounds = Rect()
            val windows = service.windows
            try {
                val window = windows.firstOrNull { it.id == root.windowId }
                if (window != null && window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return null
                window?.getBoundsInScreen(bounds)
            } finally { recycleWindows(windows) }
            if (bounds.isEmpty) root.getBoundsInScreen(bounds)
            return TargetWindow(root.windowId, name, bounds).takeUnless { bounds.isEmpty }
        } finally { recycle(root) }
    }

    suspend fun read(target: TargetWindow, area: Rect): RegionRead {
        check(this.target() == target) { "页面已变化，请重新框选。" }
        val root = service.rootInActiveWindow ?: error("当前应用暂时无法读取。")
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        val blocks = mutableListOf<Block>()
        val surfaces = mutableListOf<Rect>()
        var uncertain = false
        try {
            var count = 0
            while (queue.isNotEmpty()) {
                if (++count % 40 == 0) yield()
                val node = queue.removeFirst()
                try {
                    if (!node.isVisibleToUser || node.windowId != target.id) continue
                    val bounds = Rect().also(node::getBoundsInScreen)
                    if (!bounds.isEmpty && !Rect.intersects(bounds, area)) continue
                    if (node.isPassword || node.isEditable && (
                            secretField.containsMatchIn(node.viewIdResourceName.orEmpty()) ||
                                secretField.containsMatchIn(node.hintText?.toString().orEmpty()))) {
                        error("选区包含受保护的输入内容。")
                    }
                    if (node.isEditable) continue
                    if (!bounds.isEmpty) {
                        val content = node.text?.toString().orEmpty()
                        val visible = if (content.isBlank() && node.childCount == 0 && node.isClickable && area.contains(bounds))
                            node.contentDescription?.toString().orEmpty() else content
                        if (visible.isNotBlank()) {
                            if (area.contains(bounds)) blocks.add(Block(visible, bounds))
                            else {
                                val selected = clipped(node, visible, area)
                                if (selected == null) uncertain = true else blocks.addAll(selected)
                            }
                        } else if (node.className?.toString()?.let { it.endsWith("ImageView") ||
                                it.endsWith("SurfaceView") || it.endsWith("WebView") } == true) {
                            surfaces.add(Rect(bounds).apply { intersect(area) })
                        }
                    }
                    for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
                } finally { recycle(node) }
            }
            check(blocks.none { product.sensitive.containsMatchIn(it.text) }) { "选区包含可能敏感的内容。" }
            check(!product.sensitive.containsMatchIn(blocks.joinToString(" ") { it.text })) { "选区包含可能敏感的内容。" }
            val missingSurface = surfaces.any { surface ->
                surface.width() >= area.width() / 3 && surface.height() >= area.height() / 4 &&
                    blocks.none { Rect.intersects(it.bounds, surface) }
            }
            return RegionRead(blocks, uncertain || missingSurface || blocks.isEmpty())
        } finally { queue.forEach(::recycle) }
    }

    @Suppress("DEPRECATION")
    private suspend fun clipped(node: AccessibilityNodeInfo, text: String, area: Rect): List<Block>? {
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        if (key !in node.availableExtraData) return null
        val selection = RectF(area)
        val blocks = mutableListOf<Block>()
        val line = StringBuilder()
        val bounds = RectF()
        val group = node.hashCode()
        fun flush() {
            if (line.isNotBlank() && !bounds.isEmpty) {
                blocks.add(Block(line.toString(), Rect().also(bounds::roundOut), paragraph = group))
            }
            line.clear()
            bounds.setEmpty()
        }
        for (start in text.indices step 200) {
            currentCoroutineContext().ensureActive()
            val length = minOf(200, text.length - start)
            val args = Bundle().apply {
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, start)
                putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, length)
            }
            if (!node.refreshWithExtraData(key, args)) return null
            if (node.text?.toString() != text) return null
            val boxes = node.extras.getParcelableArray(key) ?: return null
            if (boxes.size != length) return null
            for (i in boxes.indices) {
                val box = boxes[i] as? RectF
                val char = text[start + i]
                if (char == '\n') { flush(); continue }
                if (box == null || !selection.contains(box.centerX(), box.centerY())) {
                    if (char.isWhitespace() && line.isNotEmpty()) line.append(char)
                    else if (!char.isWhitespace()) flush()
                    continue
                }
                if (!bounds.isEmpty && (box.top >= bounds.bottom || box.bottom <= bounds.top)) flush()
                line.append(char)
                val included = RectF(box)
                included.intersect(selection)
                bounds.union(included)
            }
        }
        flush()
        return blocks.takeIf { it.isNotEmpty() }
    }

    suspend fun capture(target: TargetWindow, area: Rect, display: Rect): Bitmap {
        check(this.target() == target) { "页面已变化，请重新框选。" }
        if (Build.VERSION.SDK_INT < 34) {
            val windows = service.windows
            try {
                val covered = windows.takeWhile { it.id != target.id }.any { window ->
                    (window.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                        window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) &&
                        Rect.intersects(area, Rect().also(window::getBoundsInScreen))
                }
                check(!covered) { "有窗口遮住了选区，请关闭遮挡后重试。" }
            } finally { recycleWindows(windows) }
        }
        return suspendCancellableCoroutine { continuation ->
            val callback = object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    result.hardwareBuffer.use { buffer ->
                        if (!continuation.isActive) return
                        val bitmap = try {
                            check(this@RegionSource.target() == target) { "页面已变化，请重新框选。" }
                            val surface = if (Build.VERSION.SDK_INT >= 34) target.bounds else display
                            val crop = scale(area, surface, buffer.width, buffer.height)
                            val wrapped = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) ?: error("无法读取选区截图。")
                            try {
                                val selected = Bitmap.createBitmap(wrapped, crop.left, crop.top, crop.width(), crop.height())
                                try { selected.copy(Bitmap.Config.ARGB_8888, false) ?: error("无法读取选区截图。") }
                                finally { if (selected !== wrapped) selected.recycle() }
                            } finally { wrapped.recycle() }
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                            return
                        }
                        continuation.resume(bitmap) { _, image, _ -> image.recycle() }
                    }
                }

                override fun onFailure(code: Int) {
                    if (continuation.isActive) continuation.resumeWithException(IllegalStateException(
                        if (code == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) "系统禁止截取这个窗口。"
                        else "系统无法截取选区，请稍后重试。"))
                }
            }
            if (Build.VERSION.SDK_INT >= 34) service.takeScreenshotOfWindow(target.id, service.mainExecutor, callback)
            else service.takeScreenshot(Display.DEFAULT_DISPLAY, service.mainExecutor, callback)
        }
    }

    private fun scale(area: Rect, surface: Rect, width: Int, height: Int): Rect {
        val crop = cropBox(RegionBox(area.left, area.top, area.right, area.bottom),
            RegionBox(surface.left, surface.top, surface.right, surface.bottom), width, height)
        check(crop.width > 0 && crop.height > 0) { "选区超出可截取范围。" }
        return Rect(crop.left, crop.top, crop.right, crop.bottom)
    }

    @Suppress("DEPRECATION")
    private fun recycle(node: AccessibilityNodeInfo) { if (Build.VERSION.SDK_INT < 33) node.recycle() }

    @Suppress("DEPRECATION")
    private fun recycleWindows(windows: List<AccessibilityWindowInfo>) {
        if (Build.VERSION.SDK_INT < 33) windows.forEach { it.recycle() }
    }

    companion object {
        private val sensitiveApps = setOf("com.android.systemui", "com.android.settings", "com.android.permissioncontroller",
            "com.google.android.permissioncontroller", "com.android.vending")
        private val sensitivePackage = Regex("bank|wallet|authenticator|paypal|alipay")
        private val secretField = Regex("(?i)pass(?:word|code)|otp|pin.?code|card.?number|验证码|密码")
    }
}
