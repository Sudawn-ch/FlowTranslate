package org.flowtranslate

import android.app.Activity
import android.app.AlertDialog
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.Gravity
import android.widget.ImageView
import android.widget.Switch
import android.content.res.ColorStateList
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SettingsActivity : Activity() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private lateinit var product: Product
    private lateinit var prefs: Preferences
    private lateinit var engines: Engines
    private lateinit var list: LinearLayout
    private lateinit var sessionButton: Button
    private lateinit var exitButton: Button
    private lateinit var permission: Button
    private lateinit var privacyStatus: TextView
    private lateinit var pauseButton: Button
    private lateinit var serviceStatus: TextView
    private var connection: Job? = null
    private val systemAccess = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { refreshPermission() }
    }
    private val settingsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "regionSession") refreshPermission()
    }

    private var page = "home"
    private lateinit var scroller: ScrollView
    private val appearance get() = Appearance(prefs)
    private lateinit var ui: Context
    private lateinit var colors: Palette
    private var preview: (() -> Unit)? = null
    private var modelStatus: TextView? = null
    private var modelCheck: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.AppTheme)
        super.onCreate(savedInstanceState)
        product = Product(this)
        prefs = Preferences(this, product)
        engines = Engines(this, product, prefs)
        open(savedInstanceState?.getString("page") ?: "home")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", page)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when (page) {
            "home" -> super.onBackPressed()
            "settings" -> open("home")
            "appearance", "reading", "translation", "ball" -> open("personal")
            else -> open("settings")
        }
    }

    private fun open(destination: String, preserveScroll: Boolean = false) {
        val y = if (preserveScroll && ::scroller.isInitialized) scroller.scrollY else 0
        page = destination
        preview = null
        modelStatus = null
        ui = appearance.context(this)
        colors = appearance.palette(this)
        val context = ui
        list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val side = ((resources.configuration.screenWidthDp - 560) / 2).coerceAtLeast(22)
            setPadding(dp(side), dp(16), dp(side), dp(24))
        }
        scroller = ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(colors.background)
            addView(list)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        setContentView(scroller)
        val lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (colors.dark) 0 else lightBars, lightBars)
        when (page) {
            "home" -> home()
            "settings" -> {
                heading("设置")
                row("个性化", "主题、阅读、翻译偏好和悬浮球") { open("personal") }
                row("翻译引擎与语言模型") { open("engine") }
                row("权限与隐私") { open("privacy") }
                row("关于 FlowTranslate") { open("about") }
            }
            "personal" -> {
                heading("个性化")
                row("外观与主题") { open("appearance") }
                row("翻译阅读体验") { open("reading") }
                row("翻译偏好") { open("translation") }
                row("悬浮球设置") { open("ball") }
                section("个性化预设")
                presets()
                row("恢复默认设置") {
                    AlertDialog.Builder(ui).setMessage("恢复外观、阅读、语言和悬浮球的默认设置？")
                        .setNegativeButton("取消", null).setPositiveButton("恢复") { _, _ ->
                            appearance.reset(false)
                            open("personal")
                        }.show()
                }
            }
            "appearance" -> themePage()
            "reading" -> readingPage()
            "translation" -> translationPage()
            "ball" -> ballPage()
            "engine" -> {
                heading("翻译引擎与语言模型")
                row("Google Translate 离线模型与 OCR", "按需下载语言模型") { modelDialog() }
                row("配置手动 AI 精译接口", "OpenAI 兼容的 HTTPS 服务") { cloudDialog() }
            }
            "privacy" -> {
                heading("权限与隐私")
                privacyStatus = label("")
                permission = button(list, "查看系统服务状态") {
                    if (hasAccessibilityAccess() || ScreenService.isConnected.value)
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    else requestAccess()
                }
                exitButton = button(list, "结束区域翻译会话") { prefs.session = Session.Stopped }
                row("应用黑名单") { blacklist() }
                row("清除翻译缓存") { prefs.clearCache(); toast("翻译缓存已清除。") }
                label("默认在设备端处理。启用 AI 后仍需确认才会发送本次选区文字。", 14f, quiet = true)
            }
            "about" -> {
                heading("关于 FlowTranslate")
                brand()
                label("FlowTranslate ${packageManager.getPackageInfo(packageName, 0).versionName}", 22f, true)
                label("免费开源的 Android 区域翻译工具。")
                label("项目许可证 MIT。翻译模型和 OCR 组件随各自许可证分发。", quiet = true)
            }
        }
        refreshPermission()
        if (y != 0) scroller.post { scroller.scrollTo(0, y) }
    }

    private fun home() {
        val header = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(colors.text(ui, "FlowTranslate", 23, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        button(header, "设置") { open("settings") }
        list.addView(header)
        space(34)
        brand()
        label("区域翻译", 34f, true)
        label("在任意应用里框选一段文字。", 16f, quiet = true)
        space(14)
        sessionButton = button(list, "开始区域翻译", primary = true) {
            prefs.session = Session.Active
            if (!ScreenService.isConnected.value) requestAccess()
            else ScreenService.startFromSettings()
        }.apply { minimumHeight = dp(54) }
        pauseButton = button(list, "暂停区域翻译") { prefs.session = Session.Paused }.apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                width = -1
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        }
        serviceStatus = label("", 13f, quiet = true)
        space(18)
        section("翻译方向")
        val panel = card()
        val direction = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
        val language = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        direction.addView(language, LinearLayout.LayoutParams(0, -2, 1f))
        fun displayDirection() {
            language.removeAllViews()
            val from = if (prefs.source == "auto") "自动识别" else product.label(prefs.source)
            language.addView(colors.text(ui, from, 15, quiet = true))
            language.addView(colors.text(ui, product.label(prefs.target), 21, bold = true))
        }
        displayDirection()
        language.contentDescription = "修改翻译方向"
        language.setOnClickListener { open("translation") }
        button(direction, "⇄") {
            if (prefs.source == "auto") toast("请先在翻译偏好中手动指定源语言。")
            else {
                saveSource(prefs.target, target = prefs.source)
                displayDirection()
                checkModels()
            }
        }.contentDescription = "互换源语言和目标语言"
        panel.addView(direction)
        val engineName = if (appearance.cloudDefault) "AI 精译 · 每次确认" else "Google Translate · 离线优先"
        row(engineName, parent = panel) { open("engine") }
        modelStatus = colors.text(ui, "", 13, quiet = true).also { panel.addView(it) }
        checkModels()
        space(8)
        button(list, "关闭主界面") { finish() }
    }

    private fun checkModels() {
        val status = modelStatus ?: return
        modelCheck?.cancel()
        status.text = "正在检查离线模型…"
        modelCheck = scope.launch {
            try {
                val installed = engines.installed() + "en"
                val missing = listOf(prefs.source, prefs.target).distinct().filter { it != "auto" && it !in installed }
                status.text = when {
                    missing.isNotEmpty() -> "待下载 · " + missing.joinToString("、", transform = product::label)
                    prefs.source == "auto" -> "目标语言已就绪 · 已安装 ${installed.size}/${product.languages.size} 种语言"
                    else -> "当前语言模型已就绪"
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status.text = "暂时无法读取离线模型状态" }
        }
    }

    override fun onStart() {
        super.onStart()
        contentResolver.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false, systemAccess)
        prefs.data.registerOnSharedPreferenceChangeListener(settingsChanged)
        connection = scope.launch {
            ScreenService.isConnected.collect { ready ->
                refreshPermission()
                if (ready && hasWindowFocus()) ScreenService.onSettingsVisible()
            }
        }
        refreshPermission()
    }

    override fun onStop() {
        connection?.cancel()
        prefs.data.unregisterOnSharedPreferenceChangeListener(settingsChanged)
        contentResolver.unregisterContentObserver(systemAccess)
        super.onStop()
    }

    private fun hasAccessibilityAccess(): Boolean {
        val service = ComponentName(this, ScreenService::class.java)
        if (getSystemService(AccessibilityManager::class.java)
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo.serviceInfo.let { info -> ComponentName(info.packageName, info.name) == service } }) return true
        return Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == service }
    }

    override fun onResume() {
        super.onResume()
        refreshPermission()
        ScreenService.onSettingsVisible()
    }

    private fun requestAccess() {
        if (ScreenService.isConnected.value || hasAccessibilityAccess()) {
            refreshPermission()
            return
        }
        AlertDialog.Builder(ui).setTitle("开启区域翻译")
            .setMessage("开启无障碍授权后，可使用悬浮球读取你选中的区域。需要 OCR 时，由同一服务按次获取截图。")
            .setNegativeButton("取消", null)
            .setPositiveButton("打开系统无障碍设置") { _, _ ->
                if (!ScreenService.isConnected.value && !hasAccessibilityAccess())
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                else refreshPermission()
            }
            .show()
    }

    private fun refreshPermission() {
        val ready = ScreenService.isConnected.value
        val granted = ready || hasAccessibilityAccess()
        val status = when {
            !granted -> "未授权 · 开始区域翻译时可开启"
            !ready -> "已授权 · 等待系统连接"
            prefs.session == Session.Active -> "服务已就绪 · 可从悬浮球框选"
            prefs.session == Session.Paused -> "区域翻译已暂停 · 授权保留"
            else -> "会话已结束 · 授权保留"
        }
        if (page == "home") {
            serviceStatus.text = status
            sessionButton.isEnabled = ready || !granted || prefs.session != Session.Active
            pauseButton.isEnabled = granted && prefs.session == Session.Active
            pauseButton.alpha = if (pauseButton.isEnabled) 1f else .52f
        }
        if (page == "privacy") {
            privacyStatus.text = status
            permission.text = if (granted) "查看系统服务状态" else "开启无障碍服务"
            exitButton.visibility = if (ready && prefs.session != Session.Stopped) View.VISIBLE else View.GONE
        }
    }

    private fun modelDialog() {
        val content = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), dp(12))
        }
        val dialog = AlertDialog.Builder(ui).setTitle("本地语言模型")
            .setView(ScrollView(ui).apply { addView(content) }).setPositiveButton("关闭", null).show()
        fun refresh() {
            scope.launch {
                val installed = try { engines.installed() + "en" } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { setModelError(content); return@launch }
                if (!dialog.isShowing) return@launch
                content.removeAllViews()
                content.addView(colors.text(ui, "", 14).apply {
                    text = "英语随引擎提供。两种非英语语言互译会经英语中转，译文质量可能下降。"
                })
                fun model(label: String, ready: Boolean, fixed: Boolean = false, work: suspend (TextView) -> Unit) {
                    button(content, label + if (ready) " · 已就绪" else " · 下载") {
                        if (fixed) return@button
                        fun run() {
                            content.removeAllViews()
                            val status = colors.text(ui, "", 14).apply {
                                text = if (ready) "正在删除…" else "正在下载 $label…"
                            }
                            content.addView(status)
                            content.addView(ProgressBar(this@SettingsActivity, null,
                                android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true })
                            scope.launch {
                                try { work(status); refresh() }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { toast("操作失败，请检查网络或存储空间。"); refresh() }
                            }
                        }
                        if (ready) AlertDialog.Builder(ui).setMessage("删除 $label 模型？")
                            .setNegativeButton("取消", null).setPositiveButton("删除") { _, _ -> run() }.show()
                        else run()
                    }.isEnabled = !fixed
                }
                product.languages.forEach { language ->
                    val ready = language.code in installed
                    model(language.label, ready, language.code == "en") {
                        if (ready) engines.delete(language.code) else engines.download(language.code)
                    }
                }
                val russian = engines.hasRussian()
                model("俄语 OCR", russian) { status ->
                    if (russian) engines.deleteRussian() else engines.downloadRussian { percent ->
                        kotlinx.coroutines.withContext(Dispatchers.Main) { status.text = "正在下载俄语 OCR · $percent%" }
                    }
                }
            }
        }
        refresh()
    }

    private fun setModelError(content: LinearLayout) {
        content.removeAllViews()
        content.addView(colors.text(ui, "无法读取离线模型状态。", 14))
    }

    private fun cloudDialog() {
        val content = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), 0, dp(18), 0) }
        val base = edit(content, "Base URL（HTTPS）", prefs.base, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val model = edit(content, "模型名称", prefs.model)
        val key = edit(content, "API Key（留空保留已保存的密钥）", "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val dialog = AlertDialog.Builder(ui).setTitle("手动 AI 精译")
            .setMessage("选择 AI 精译时，将你确认的选区文字发送到兼容 Chat Completions 的 HTTPS 服务。")
            .setView(content).setNegativeButton("取消", null).setPositiveButton("保存", null)
            .setNeutralButton("删除密钥") { _, _ -> prefs.clearKey() }.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url = base.text.toString().trim().trimEnd('/')
            val name = model.text.toString().trim()
            try {
                if (url.isNotEmpty()) cloudUrl(url)
                prefs.setCloud(url, name, key.text.toString().trim().ifEmpty { null })
                dialog.dismiss()
            } catch (_: Exception) { base.error = "请输入有效的 HTTPS Base URL。" }
        }
    }

    private fun blacklist() {
        val content = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), 0, dp(18), 0) }
        val value = edit(content, "每行一个包名", prefs.blocked.joinToString("\n"),
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        AlertDialog.Builder(ui).setTitle("应用黑名单").setView(content).setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ -> prefs.data.edit().putString("blocked", value.text.toString()).apply() }.show()
    }

    private fun edit(parent: LinearLayout, hint: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT) =
        EditText(ui).apply { this.hint = hint; inputType = type; setText(value) }.also { parent.addView(it) }

    private fun themePage() {
        heading("外观与主题")
        val themes = LinearLayout(ui)
        listOf("跟随系统", "浅色", "深色").forEachIndexed { index, title ->
            val selected = appearance.number("theme") == index
            themes.addView(colors.button(ui, title, primary = selected) {
                if (!selected) saveNumber("theme", index, redraw = true)
            }.apply { isSelected = selected }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(4) })
        }
        list.addView(themes)
        section("强调色")
        val names = listOf("蓝色", "紫色", "绿色", "橙色", "粉色")
        val shades = listOf(Appearance.BLUE, 0xff7955d4.toInt(), 0xff14805c.toInt(), 0xffc1541f.toInt(), 0xffbd4277.toInt())
        val swatches = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
        shades.forEachIndexed { index, shade ->
            val swatch = colors.button(ui, if (appearance.accent == shade) "✓" else "") {
                saveNumber("accent", shade, redraw = true)
            }.apply {
                contentDescription = names[index]
                isSelected = appearance.accent == shade
                setTextColor(Palette(colors.dark, shade, false).onAccent)
                background = colors.shape(ui, shade, 24)
            }
            swatches.addView(swatch, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginEnd = dp(if (index == shades.lastIndex) 0 else 6)
            })
        }
        list.addView(swatches)
        row("自定义强调色", String.format("#%06X", appearance.accent and 0xffffff)) {
            val field = EditText(ui).apply {
                isSingleLine = true
                setText(String.format("#%06X", appearance.accent and 0xffffff))
                hint = "#2467DE"
            }
            val dialog = AlertDialog.Builder(ui).setTitle("自定义强调色").setView(field)
                .setNegativeButton("取消", null).setPositiveButton("应用", null).show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val entered = field.text.toString().trim().removePrefix("#")
                val rgb = entered.takeIf { it.length == 6 }?.toIntOrNull(16)
                if (rgb == null || rgb !in 0..0xffffff) field.error = "请输入 6 位十六进制颜色"
                else { dialog.dismiss(); saveNumber("accent", rgb or 0xff000000.toInt(), redraw = true) }
            }
        }
        row("恢复默认主题") { appearance.reset(true); open(page, true) }
        section("预览")
        button(list, "开始区域翻译", primary = true) { open("home") }
    }

    private fun readingPage() {
        heading("翻译阅读体验")
        presets()
        val previewBox = card()
        val original = colors.text(ui, "Select the text you want to translate.", 14, quiet = true)
        val translation = colors.text(ui, "框选你想翻译的文字。\n译文会显示在底部阅读面板中。", 16)
        previewBox.addView(original)
        previewBox.addView(translation)
        preview = {
            val bg = (colors.surface and 0xffffff) or (appearance.number("panelOpacity") * 255 / 100 shl 24)
            previewBox.background = colors.shape(ui, bg, appearance.number("panelRadius"))
            original.visibility = if (prefs.mode != 2) View.VISIBLE else View.GONE
            translation.visibility = if (prefs.mode != 0) View.VISIBLE else View.GONE
            original.textSize = appearance.number("sourceFont").toFloat()
            translation.textSize = prefs.font.toFloat()
            for (line in listOf(original, translation)) {
                line.setLineSpacing(0f, 1f + appearance.number("lineSpace") / 100f)
            }
            translation.setPadding(0, dp(appearance.number("paragraphSpace")), 0, 0)
            previewBox.minimumHeight = dp(appearance.number("panelHeight") * 2)
        }
        preview?.invoke()
        choice("显示方式", listOf("原文", "双语", "仅译文"), prefs.mode) { saveNumber("mode", it) }
        slider("译文字号", "font", prefs.font, 12, 32, " sp")
        slider("原文字号", "sourceFont", appearance.number("sourceFont"), 12, 32, " sp")
        slider("行距增量", "lineSpace", appearance.number("lineSpace"), 0, 65, "%")
        slider("段落间距", "paragraphSpace", appearance.number("paragraphSpace"), 0, 32, " dp")
        slider("面板圆角", "panelRadius", appearance.number("panelRadius"), 0, 36, " dp")
        slider("面板背景不透明度", "panelOpacity", appearance.number("panelOpacity"), 88, 100, "%")
        slider("面板默认高度", "panelHeight", appearance.number("panelHeight"), 45, 86, "%")
    }

    private fun translationPage() {
        heading("翻译偏好")
        val names = product.languages.map { it.label }
        val codes = product.languages.map { it.code }
        toggle("自动识别源语言", prefs.source == "auto") {
            saveSource(if (it) "auto" else prefs.data.getString("manualSource", "en") ?: "en")
            open(page, true)
        }
        if (prefs.source != "auto") choice("默认源语言", names, codes.indexOf(prefs.source)) { saveSource(codes[it]) }
        choice("默认目标语言", names, codes.indexOf(prefs.target)) {
            prefs.data.edit().putString("target", codes[it]).apply()
        }
        choice("默认翻译引擎", listOf("免费离线", "AI 精译 · 发送前确认"),
            if (appearance.enabled("cloudDefault")) 1 else 0) { value ->
            saveFlag("cloudDefault", value == 1)
            if (value == 1 && !appearance.cloudDefault) cloudDialog()
        }
        choice("AI 翻译风格", listOf("自然流畅", "忠实原文", "通俗易懂", "技术专业"), appearance.style) {
            saveNumber("translationStyle", it)
        }
        label("离线模型使用固定风格。", 13f, quiet = true)
        toggle("随译文显示原文", prefs.mode == 1) { saveNumber("mode", if (it) 1 else 2) }
        toggle("显示专业术语解释", appearance.enabled("terms")) { saveFlag("terms", it) }
        toggle("显示必要的句意说明", appearance.enabled("notes")) { saveFlag("notes", it) }
        toggle("优先保留英文专业术语", appearance.enabled("keepEnglish")) { saveFlag("keepEnglish", it) }
    }

    private fun ballPage() {
        heading("悬浮球设置")
        val field = card()
        val sample = ImageView(ui).apply { contentDescription = "悬浮球预览" }
        val clip = FrameLayout(ui).apply { addView(sample) }
        field.gravity = Gravity.CENTER
        field.minimumHeight = dp(88)
        field.addView(clip)
        preview = {
            val size = dp(appearance.number("ballSize"))
            styleBall(sample, colors, appearance)
            val left = appearance.ballLeft
            val peek = if (appearance.enabled("ballHide") && appearance.enabled("ballDock"))
                size * appearance.number("ballPeek") / 100 else 0
            clip.layoutParams = LinearLayout.LayoutParams(size - peek, size).apply {
                gravity = if (!appearance.enabled("ballDock")) Gravity.CENTER
                    else if (left) Gravity.LEFT else Gravity.RIGHT
            }
            sample.layoutParams = FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.LEFT)
            sample.translationX = if (left) -peek.toFloat() else 0f
        }
        preview?.invoke()
        slider("悬浮球大小", "ballSize", appearance.number("ballSize"), 44, 68, " dp")
        slider("悬浮球不透明度", "ballOpacity", appearance.number("ballOpacity"), 40, 100, "%")
        choice("图标样式", listOf("选区转换", "选区", "文字"), appearance.number("ballIcon")) { saveNumber("ballIcon", it) }
        toggle("自动贴边", appearance.enabled("ballDock")) { saveFlag("ballDock", it) }
        toggle("闲置时半隐藏", appearance.enabled("ballHide")) { saveFlag("ballHide", it) }
        slider("隐藏比例", "ballPeek", appearance.number("ballPeek"), 15, 45, "%")
        choice("停靠位置", listOf("左侧", "右侧"), if (appearance.ballLeft) 0 else 1) {
            prefs.data.edit().putBoolean("ballLeft", it == 0).remove("ballHorizontal").apply()
            preview?.invoke()
        }
        toggle("触觉反馈", appearance.enabled("ballHaptic")) { saveFlag("ballHaptic", it) }
    }

    private fun saveSource(value: String, target: String? = null) {
        val previous = prefs.source
        prefs.data.edit().apply {
            putString("source", value)
            if (value != "auto") putString("manualSource", value)
            else if (previous != "auto") putString("manualSource", previous)
            if (target != null) putString("target", target)
        }.apply()
    }

    private fun presets() = choice("阅读预设", listOf("极简", "舒适", "高对比"), -1, redraw = false) {
        appearance.preset(it)
        open(page, true)
    }

    private fun saveNumber(key: String, value: Int, redraw: Boolean = false) {
        prefs.data.edit().putInt(key, value).apply()
        if (redraw) open(page, true) else preview?.invoke()
    }

    private fun saveFlag(key: String, value: Boolean) {
        prefs.data.edit().putBoolean(key, value).apply()
        preview?.invoke()
    }

    private fun choice(title: String, items: List<String>, selected: Int, redraw: Boolean = true, save: (Int) -> Unit) {
        row(title, items.getOrNull(selected)) {
            AlertDialog.Builder(ui).setTitle(title).setSingleChoiceItems(items.toTypedArray(), selected) { dialog, which ->
                dialog.dismiss()
                if (which != selected) {
                    save(which)
                    if (redraw) open(page, true)
                }
            }.setNegativeButton("取消", null).show()
        }
    }

    private fun toggle(title: String, current: Boolean, save: (Boolean) -> Unit) {
        list.addView(Switch(ui).apply {
            text = title
            setTextColor(colors.ink)
            textSize = 16f
            minimumHeight = dp(52)
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(colors.accent, colors.secondary)
            )
            isChecked = current
            setOnCheckedChangeListener { _, enabled -> save(enabled) }
        })
    }

    private fun slider(title: String, key: String, value: Int, min: Int, max: Int, suffix: String) {
        val caption = label("$title  $value$suffix")
        list.addView(SeekBar(ui).apply {
            this.min = min
            this.max = max
            progress = value
            progressTintList = ColorStateList.valueOf(colors.accent)
            thumbTintList = progressTintList
            contentDescription = title
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    caption.text = "$title  $progress$suffix"
                    saveNumber(key, progress)
                }
            })
        })
    }

    private fun space(height: Int) {
        list.addView(View(ui), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun heading(title: String) {
        button(list, "‹ 返回") { onBackPressed() }
        space(12)
        label(title, 30f, true)
    }

    private fun brand() {
        list.addView(ImageView(ui).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(dp(72), dp(72)).apply { bottomMargin = dp(10) })
    }

    private fun card() = LinearLayout(ui).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = colors.shape(ui, colors.surface, 21)
    }.also { list.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }) }

    private fun row(title: String, detail: String? = null, parent: LinearLayout = list, action: () -> Unit) {
        val entry = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(14), dp(9), dp(12), dp(9))
            background = android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x142467de),
                colors.shape(ui, colors.surface, 16), null)
            isFocusable = true
            setOnClickListener { action() }
        }
        val text = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            addView(colors.text(ui, title, 16, bold = true))
            if (detail != null) addView(colors.text(ui, detail, 13, quiet = true))
        }
        entry.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        entry.addView(colors.text(ui, "›", 22).apply {
            setTextColor(colors.link)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        parent.addView(entry, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
    }

    private fun section(text: String) {
        space(12)
        label(text, 15f, true, quiet = true).setPadding(0, 0, 0, dp(8))
    }
    private fun label(text: String, size: Float = 15f, bold: Boolean = false, quiet: Boolean = false) =
        colors.text(ui, text, size.toInt(), bold, quiet).also { list.addView(it) }

    private fun button(parent: LinearLayout, title: String, primary: Boolean = false, action: () -> Unit) =
        colors.button(ui, title, primary, action).also {
            parent.addView(it, LinearLayout.LayoutParams(-2, -2).apply {
                if (primary) width = -1
                topMargin = dp(4)
                bottomMargin = dp(4)
            })
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(text: String) { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
    override fun onDestroy() { scope.cancel(); engines.release(); super.onDestroy() }
}
