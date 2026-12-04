
package org.flowtranslate

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

class ScreenService : AccessibilityService() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private lateinit var product: Product
    private lateinit var prefs: Preferences
    private lateinit var engines: Engines
    private lateinit var source: RegionSource
    private val manager get() = getSystemService(WindowManager::class.java)
    private var connected = false
    private var foreground = false
    private var ball: FloatingBall? = null
    private var panel: View? = null
    private var task: Job? = null
    private var resultRefresh: (() -> Unit)? = null
    private val appearance get() = Appearance(prefs)
    private val colors get() = appearance.palette(this)
    private val main = Handler(Looper.getMainLooper())
    private val restyle = Runnable {
        if (connected) {
            hideBall()
            showBall()
        }
    }

    private val sessionChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            "regionSession" -> syncSession()
            in Appearance.paletteKeys, in Appearance.ballKeys -> {
                main.removeCallbacks(restyle)
                main.post(restyle)
                if (key in Appearance.paletteKeys) resultRefresh?.invoke()
            }
            in Appearance.readerKeys -> resultRefresh?.invoke()
        }
    }
    private val screenState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) reset()
            else if (isUnlocked()) showBall()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (connected) return
        instance.get()?.disconnect()
        product = Product(this)
        prefs = Preferences(this, product)
        engines = Engines(this, product, prefs)
        source = RegionSource(this, product, prefs)
        prefs.data.registerOnSharedPreferenceChangeListener(sessionChanged)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenState, filter, RECEIVER_NOT_EXPORTED)
        else registerReceiver(screenState, filter)
        connected = true
        instance = WeakReference(this)
        connection.value = true
        syncSession()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

    override fun onInterrupt() {
        if (connected) {
            reset()
            showBall()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (connected) {
            reset()
            showBall()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        scope.cancel()
        super.onDestroy()
    }

    private fun disconnect() {
        if (!connected) return
        connected = false
        main.removeCallbacks(restyle)
        prefs.data.unregisterOnSharedPreferenceChangeListener(sessionChanged)
        unregisterReceiver(screenState)
        reset()
        stopSessionNotification()
        if (instance.get() === this) {
            instance.clear()
            connection.value = false
        }
    }

    private fun syncSession() {
        if (!connected) return
        if (prefs.session == Session.Active) {
            ensureForeground()
            showBall()
        } else {
            reset()
            stopSessionNotification()
        }
    }

    private fun ensureForeground() {
        if (!connected || foreground || prefs.session != Session.Active) return
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "区域翻译服务", NotificationManager.IMPORTANCE_LOW))
        val settings = PendingIntent.getActivity(this, 0, Intent(this, SettingsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.flow_mark)
            .setContentTitle("FlowTranslate · 区域翻译")
            .setContentText("点击悬浮球框选文字")
            .setContentIntent(settings)
            .setLocalOnly(true)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTICE, notification)
            foreground = true
        } catch (_: IllegalStateException) {
            // The platform can keep the accessibility binding while denying background FGS promotion.
            // A later visit to the visible settings screen can promote the same binding.
        } catch (_: SecurityException) {
            // Keep the system-managed accessibility binding if foreground service policy denies promotion.
        }
    }

    private fun stopSessionNotification() {
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    private fun reset() {
        task?.cancel()
        task = null
        hidePanel()
        hideBall()
        engines.release()
    }

    private fun isUnlocked(): Boolean =
        getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun usable() = connected && prefs.session == Session.Active && isUnlocked()

    private fun showBall() {
        if (!usable() || ball != null || panel != null) return
        val item = FloatingBall(themed(), manager, prefs, params(dp(48), dp(48)), ::select)
        manager.addView(item, item.frame)
        ball = item
    }

    private fun hideBall() {
        detach(ball)
        ball = null
    }

    private fun select() {
        if (!usable()) return
        closeSurface(restoreBall = false)
        hideBall()
        val target = source.target()
        if (target == null) {
            showMessage("当前窗口无法读取或受保护。请切到要翻译的应用。")
            return
        }
        val safe = safeScreen(manager)
        if (!safe.intersect(target.bounds) || safe.width() < dp(24) || safe.height() < dp(24)) {
            showMessage("当前窗口没有可框选的区域。")
            return
        }
        val display = manager.currentWindowMetrics.bounds
        val picker = RegionView(themed(), colors) { area ->
            hidePanel()
            if (area == null) showBall()
            else if (Rect(area).intersect(safe) && safe.contains(area)) read(target, area, display)
            else showMessage("选区超出可读取范围，请重新选择。")
        }
        manager.addView(picker, params(safe.width(), safe.height()).apply {
            x = safe.left - display.left
            y = safe.top - display.top
        })
        panel = picker
    }

    private fun read(target: TargetWindow, area: Rect, display: Rect) {
        task = scope.launch {
            try {
                // Let the touch interaction and picker window finish before querying the selected app.
                delay(40)
                if (!usable()) return@launch
                val selection = withContext(Dispatchers.Default) { source.read(target, area) }
                if (!usable() || source.target() != target) return@launch showMessage("页面已变化，请重新框选。")
                if (!selection.needsOcr) {
                    val blocks = product.layout(selection.blocks)
                    if (blocks.isEmpty()) showMessage("选区内没有可读文字。")
                    else showInput(blocks)
                    return@launch
                }
                if (!usable()) return@launch
                val bitmap = try { source.capture(target, area, display) } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (selection.blocks.isEmpty() || e.message == "系统禁止截取这个窗口。") throw e
                        if (usable() && source.target() == target)
                            showInput(product.layout(selection.blocks), review = "部分文字无法读取。请确认现有文字，或重新框选。")
                        return@launch
                    }
                val recognized = try {
                    val hint = prefs.source
                    withContext(Dispatchers.Default) {
                        engines.ocr(bitmap, hint).map { block ->
                            block.copy(bounds = Rect(block.bounds).apply { offset(area.left, area.top) })
                        }
                    }
                } finally { bitmap.recycle() }
                if (!usable() || source.target() != target) return@launch
                val blocks = product.layout(selection.blocks + recognized.filter { ocr ->
                    selection.blocks.none { product.overlap(it.bounds, ocr.bounds) >= .65 }
                })
                if (blocks.isEmpty()) showMessage("选区内没有识别到文字。请放大原文后重试。")
                else {
                    val lowConfidence = recognized.any { it.confidence < .60f }
                    val note = if (lowConfidence) "部分 OCR 文字置信度较低。请核对或修改后再翻译。"
                        else "请核对 OCR 识别结果。可编辑原文后再翻译。"
                    showInput(blocks, review = note)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (usable()) showMessage(e.message?.takeIf { it.length < 90 &&
                    it.startsWithAny("当前", "选区", "有窗口", "页面", "系统", "无法", "请", "俄语") }
                    ?: "无法识别选中的区域。")
            }
        }
    }

    private fun showInput(blocks: List<Block>, review: String? = null) {
        if (!usable()) return
        val original = blocks.joinToString("\n\n") { it.text }
        if (product.sensitive.containsMatchIn(original)) {
            showMessage("选区包含可能敏感的内容。")
            return
        }
        if (review == null) {
            preferTranslation(blocks)
            return
        }
        val view = sheet("核对识别文字", review, focus = true)
        val input = EditText(view.context).apply {
            setText(original)
            textSize = appearance.number("sourceFont").toFloat()
            setSingleLine(false)
            gravity = Gravity.TOP or Gravity.START
            minHeight = dp(100)
            contentDescription = "可编辑的识别原文"
        }
        view.content.addView(input)
        fun submit(cloud: Boolean) {
            val edited = input.text.toString().trim()
            if (edited.isEmpty()) { input.error = "请输入需要翻译的文字。"; return }
            if (product.sensitive.containsMatchIn(edited)) { input.error = "文字包含可能敏感的内容。"; return }
            val selection = if (edited == original.trim()) blocks else listOf(Block(edited, Rect()))
            runTranslation(selection, cloud)
        }
        if (appearance.cloudDefault) view.button("确认发送并精译") { submit(true) }
        view.button(if (appearance.cloudDefault) "离线翻译" else "翻译") { submit(false) }
        if (canUseCloud() && !appearance.cloudDefault) view.button("AI 精译") { submit(true) }
        view.button("重新选区", ::select)
        view.button("关闭") { closeSurface() }
    }

    private fun preferTranslation(blocks: List<Block>) {
        if (!appearance.cloudDefault) {
            runTranslation(blocks, cloud = false)
            return
        }
        val view = sheet("AI 精译", "确认后将本次选区文字发送到已配置的 AI 接口。", compact = true)
        view.button("确认发送") { runTranslation(blocks, cloud = true) }
        view.button("离线翻译") { runTranslation(blocks, cloud = false) }
        view.button("取消") { closeSurface() }
    }

    private fun runTranslation(blocks: List<Block>, cloud: Boolean) {
        if (!usable()) return
        if (blocks.any { product.sensitive.containsMatchIn(it.text) } ||
            product.sensitive.containsMatchIn(blocks.joinToString(" ") { it.text })) {
            showMessage("选区包含可能敏感的内容。")
            return
        }
        sheet(if (cloud) "正在 AI 精译" else "正在离线翻译").button("取消") { closeSurface() }
        task = scope.launch {
            val engine = Engines(applicationContext, product, prefs)
            try {
                var warning: String? = null
                val result = engine.translate(blocks, cloud) { warning = it }
                if (usable()) showResult(blocks, result, cloud, warning)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (usable()) showResult(blocks, blocks.map { Translation(it, it.text, true) }, cloud,
                    "翻译暂未完成，已保留识别原文。")
            } finally { engine.release() }
        }
    }

    private fun showResult(blocks: List<Block>, result: List<Translation>, cloud: Boolean, warning: String?) {
        val target = prefs.target
        val original = blocks.joinToString("\n\n") { it.text }
        val full = result.joinToString("\n\n") { it.text }.ifBlank { original }
        val engine = if (cloud) "AI 精译" else "离线翻译"
        val confirmed = warning ?: engine + " · " + product.label(target)
        val view = sheet(if (prefs.mode == 0) "原文" else "完整译文", confirmed)
        val spacing = appearance.number("paragraphSpace")
        fun paragraph(value: String, source: Boolean, bottom: Int) {
            view.content.addView(text(view.context, value, if (source) appearance.number("sourceFont") else prefs.font,
                quiet = source).apply {
                setPadding(0, 0, 0, dp(bottom))
                setTextIsSelectable(true)
            })
        }
        if (prefs.mode != 0 && !cloud && result.any { !it.incomplete && it.text != it.block.text }) {
            view.content.addView(ImageView(view.context).apply {
                setImageResource(R.drawable.google_translate_attribution)
                setBackgroundColor(Color.WHITE)
                contentDescription = "Powered by Google Translate"
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(144), dp(27)).apply { bottomMargin = dp(12) })
        }
        if (prefs.mode == 0) blocks.forEach { paragraph(it.text, true, spacing) }
        else if (result.isEmpty()) paragraph(original, true, spacing)
        else result.forEach { item ->
            if (appearance.showOriginal && item.text != item.block.text)
                paragraph(item.block.text, true, spacing / 2)
            paragraph(item.text, false, spacing)
        }
        fun notes(title: String, lines: List<String>) {
            if (lines.isEmpty() || prefs.mode == 0) return
            view.content.addView(LinearLayout(view.context).apply {
                orientation = LinearLayout.VERTICAL
                background = colors.shape(view.context, colors.muted, 14)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                addView(colors.text(view.context, title, 14, bold = true))
                addView(text(view.context, lines.joinToString("\n"), 14, quiet = true))
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        if (appearance.enabled("terms")) notes("关键术语解释", result.flatMap { it.terms }.distinct().take(5))
        if (appearance.enabled("notes")) notes("句意说明", result.flatMap { it.notes }.distinct().take(3))
        view.button("复制译文") {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FlowTranslate", full))
            view.caption.text = "已复制"
        }
        view.button("切换语言") { changeLanguages(blocks) }
        view.button("重新选区", ::select)
        if (!cloud && canUseCloud()) view.button("AI 精译") { runTranslation(blocks, cloud = true) }
        view.button("关闭") { closeSurface() }
        resultRefresh = {
            val offset = view.scroll.scrollY
            showResult(blocks, result, cloud, warning)
            val replacement = panel?.findViewWithTag<ScrollView>("reader")
            replacement?.post { replacement.scrollTo(0, offset) }
        }
    }

    private fun changeLanguages(blocks: List<Block>) {
        val view = sheet("切换语言")
        val codes = product.languages.map { it.code }
        fun choice(values: List<String>, position: Int) = Spinner(view.context).apply {
            adapter = ArrayAdapter(view.context, android.R.layout.simple_spinner_dropdown_item, values)
            setSelection(position.coerceAtLeast(0))
        }.also { view.content.addView(it) }
        view.content.addView(text(view.context, "源语言", 14))
        val from = choice(listOf("自动识别") + product.languages.map { it.label }, (listOf("auto") + codes).indexOf(prefs.source))
        view.content.addView(text(view.context, "目标语言", 14))
        val to = choice(product.languages.map { it.label }, codes.indexOf(prefs.target))
        view.content.addView(text(view.context, "显示模式", 14))
        val mode = choice(listOf("原文", "双语", "仅译文"), prefs.mode.coerceIn(0, 2))
        view.button("翻译") {
            val selected = (listOf("auto") + codes)[from.selectedItemPosition]
            prefs.data.edit().putString("source", selected).apply {
                if (selected != "auto") putString("manualSource", selected)
            }.putString("target", codes[to.selectedItemPosition]).putInt("mode", mode.selectedItemPosition).apply()
            preferTranslation(blocks)
        }
        view.button("重新选区", ::select)
        view.button("关闭") { closeSurface() }
    }

    private fun canUseCloud() = prefs.base.isNotBlank() && prefs.model.isNotBlank()

    private fun showMessage(message: String) {
        val view = sheet("区域翻译", message)
        view.button("重新选区", ::select)
        view.button("关闭") { closeSurface() }
    }

    private class Sheet(val context: Context, val content: LinearLayout, val actions: LinearLayout,
        val caption: TextView, val scroll: ScrollView, private val colors: Palette, private val columns: Int) {
        fun button(label: String, action: () -> Unit) {
            val previous = actions.getChildAt(actions.childCount - 1) as? LinearLayout
            val row = previous?.takeIf { it.childCount < columns } ?: LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                actions.addView(this)
            }
            row.addView(colors.button(context, label, actions.childCount == 1 && row.childCount == 0, action),
                LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginEnd = context.dp(4)
                    bottomMargin = context.dp(4)
                })
        }
    }

    private fun sheet(title: String, message: String = "", focus: Boolean = false, compact: Boolean = false): Sheet {
        hidePanel()
        val context = themed()
        val colors = colors
        val safe = safeScreen(manager)
        val display = manager.currentWindowMetrics.bounds
        val padding = dp(16)
        val maxHeight = when {
            compact -> .40f
            focus -> .64f
            else -> appearance.number("panelHeight") / 100f
        }
        val height = (safe.height() * maxHeight).toInt().coerceAtLeast(dp(160)).coerceAtMost(safe.height())
        val caption = text(context, message, 13, quiet = true)
        caption.visibility = if (message.isBlank()) View.GONE else View.VISIBLE
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, dp(9), padding, dp(10))
        }
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, dp(4), padding, dp(4))
        }
        val expand = colors.button(context, "展开") {}
        expand.visibility = if (focus || compact) View.GONE else View.VISIBLE
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padding, 0, dp(10), 0)
            addView(colors.text(context, title, 21, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(expand)
        }
        val scroll = ScrollView(context).apply { tag = "reader"; addView(content) }
        val inlineActions = height < dp(310) || resources.configuration.fontScale > 1.4f
        val root = object : LinearLayout(context) {
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                if (event.actionMasked == android.view.MotionEvent.ACTION_OUTSIDE) { closeSurface(); return true }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            val opacity = appearance.number("panelOpacity") * 255 / 100
            val radius = dp(appearance.number("panelRadius")).toFloat()
            background = colors.shape(context, (colors.surface and 0xffffff) or (opacity shl 24), 0).apply {
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            addView(View(context).apply {
                background = colors.shape(context, colors.secondary, 2)
                alpha = .37f
            }, LinearLayout.LayoutParams(dp(34), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
                bottomMargin = dp(4)
            })
            addView(header)
            addView(caption.apply { setPadding(padding, 0, padding, dp(3)) })
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            if (!inlineActions) addView(actions, LinearLayout.LayoutParams(-1, -2))
            else {
                scroll.removeView(content)
                scroll.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(content)
                    addView(actions)
                })
            }
        }
        val frame = params(safe.width(), height, focus).apply {
            gravity = (if (focus) Gravity.TOP else Gravity.BOTTOM) or Gravity.LEFT
            x = safe.left - display.left
            y = if (focus) safe.top - display.top else display.bottom - safe.bottom
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            if (focus) softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            if (Build.VERSION.SDK_INT >= 31 && appearance.number("panelOpacity") < 97 && !focus && !compact &&
                manager.isCrossWindowBlurEnabled) {
                flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = dp(10)
            }
        }
        manager.addView(root, frame)
        panel = root
        if (title == "完整译文" && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            header.alpha = .72f
            header.animate().alpha(1f).setDuration(130).start()
        }
        expand.setOnClickListener {
            frame.height = if (frame.height == height) (safe.height() * .94f).toInt() else height
            expand.text = if (frame.height == height) "展开" else "收起"
            manager.updateViewLayout(root, frame)
        }
        return Sheet(context, content, actions, caption, scroll, colors, if (safe.width() >= dp(520)) 5 else 3)
    }

    private fun text(context: Context, value: String, size: Int, quiet: Boolean = false) =
        colors.text(context, value, size, quiet = quiet).apply {
            setLineSpacing(0f, 1f + appearance.number("lineSpace") / 100f)
        }

    private fun closeSurface(restoreBall: Boolean = true) {
        task?.cancel()
        task = null
        hidePanel()
        if (restoreBall) showBall()
    }

    private fun hidePanel() {
        resultRefresh = null
        detach(panel)
        panel = null
    }

    private fun detach(view: View?) {
        if (view == null) return
        // addView registers the window before the View receives its first attach callback.
        try {
            manager.removeViewImmediate(view)
        } catch (e: IllegalArgumentException) {
            Log.d("FlowTranslate", "Overlay already removed from WindowManager", e)
        }
    }

    private fun params(width: Int, height: Int, focus: Boolean = false) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            (if (focus) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE), PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        setFitInsetsTypes(0)
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = "FlowTranslate"
    }

    private fun themed() = appearance.context(this)
    private fun String.startsWithAny(vararg values: String) = values.any { startsWith(it) }

    companion object {
        private const val CHANNEL = "region-session"
        private const val NOTICE = 301
        private val connection = MutableStateFlow(false)
        val isConnected = connection.asStateFlow()
        private var instance = WeakReference<ScreenService>(null)
        fun onSettingsVisible() { instance.get()?.ensureForeground() }
        fun startFromSettings() { instance.get()?.syncSession() }
    }
}
