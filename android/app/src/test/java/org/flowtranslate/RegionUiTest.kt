package org.flowtranslate

import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RegionUiTest {
    @Test fun homePauseAndStartLeaveZeroOrOneBallEvenBeforeTheFirstDraw() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val controller = Robolectric.buildService(ScreenService::class.java).create()
        try {
            val service = controller.get()
            val window = shadowOf(service.getSystemService(WindowManager::class.java)) as ShadowWindowManagerImpl
            fun balls() = window.views.filterIsInstance<FloatingBall>()
            fun button(title: String) = activity.window.decorView.labels().filterIsInstance<Button>().single { it.text == title }
            ScreenService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            assertFalse(balls().single().isAttachedToWindow)
            service.onConfigurationChanged(service.resources.configuration)
            assertEquals(1, balls().size)
            shadowOf(Looper.getMainLooper()).idle()
            repeat(2) {
                val item = balls().single()
                fun drag(action: Int, y: Float) {
                    MotionEvent.obtain(0, 20, action, 20f, y, 0).also {
                        item.dispatchTouchEvent(it)
                        it.recycle()
                    }
                }
                drag(MotionEvent.ACTION_DOWN, 20f)
                drag(MotionEvent.ACTION_MOVE, 140f)
                drag(MotionEvent.ACTION_UP, 140f)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1, balls().size)
            }

            val pause = button("暂停区域翻译")
            val start = button("开始区域翻译")
            repeat(3) {
                assertTrue(pause.isEnabled)
                pause.performClick()
                assertTrue(balls().isEmpty())
                service.onInterrupt()
                assertTrue(balls().isEmpty())
                start.performClick()
                start.performClick()
                assertEquals(1, balls().size)
                assertFalse(activity.isFinishing)
            }
            pause.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(balls().isEmpty())
        } finally { controller.destroy() }
    }

    @Test fun ballIgnoresLongPressAndStillAcceptsTap() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val manager = activity.getSystemService(WindowManager::class.java)
        var taps = 0
        val ball = FloatingBall(activity, manager, Preferences(activity, Product(activity)), WindowManager.LayoutParams()) { taps++ }
        fun touch(action: Int, at: Long) {
            MotionEvent.obtain(0, at, action, 20f, 20f, 0).also {
                ball.dispatchTouchEvent(it)
                it.recycle()
            }
        }
        assertFalse(ball.isLongClickable)
        touch(MotionEvent.ACTION_DOWN, 0)
        touch(MotionEvent.ACTION_UP, ViewConfiguration.getLongPressTimeout().toLong() + 20)
        assertEquals(0, taps)
        touch(MotionEvent.ACTION_DOWN, 0)
        touch(MotionEvent.ACTION_UP, 50)
        assertEquals(1, taps)
    }

    @Test
    @Config(qualifiers = "w320dp-h520dp")
    fun compactHomeOffersSelectionAndRetainsAnExplicitThemeAfterReopening() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        fun click(title: String) {
            var view: View = activity.window.decorView.labels().first { it.text == title }
            while (!view.isClickable) view = view.parent as View
            assertTrue(view.performClick())
        }
        assertTrue(activity.window.decorView.labels().any { it.text == "开始区域翻译" })
        click("设置")
        click("个性化")
        click("外观与主题")
        click("深色")
        assertTrue(Appearance(Preferences(activity, Product(activity))).palette(activity).dark)
        controller.close()
        val reopened = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val dashboard = reopened.window.decorView.labels().single { it is Button && it.text == "开始区域翻译" }
        val colors = Appearance(Preferences(reopened, Product(reopened))).palette(reopened)
        assertTrue(colors.dark)
        assertEquals(colors.onAccent, dashboard.currentTextColor)
    }

    @Test fun presetsRemainEditableAndResetLeavesSessionAndCloudConfigurationIntact() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val prefs = Preferences(activity, Product(activity))
        prefs.session = Session.Paused
        prefs.data.edit().putString("source", "ja").putString("base", "https://example.invalid").apply()
        val look = Appearance(prefs)
        look.preset(2)
        assertTrue(look.enabled("contrast"))
        assertEquals(100, look.number("panelOpacity"))
        prefs.data.edit().putInt("panelOpacity", 90).putInt("ballSize", 60).apply()
        assertEquals(90, look.number("panelOpacity"))
        assertEquals(60, look.number("ballSize"))
        assertEquals("ja", prefs.source)
        look.reset(false)
        assertEquals("auto", prefs.source)
        assertEquals(48, look.number("ballSize"))
        assertEquals(Session.Paused, prefs.session)
        assertEquals("https://example.invalid", prefs.base)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-night")
    fun systemAppearanceAndBallSettingsApplyToNativeViewsOnWideScreens() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val prefs = Preferences(activity, Product(activity))
        val look = Appearance(prefs)
        assertTrue(look.palette(activity).dark)
        prefs.data.edit().putInt("theme", 1).putInt("accent", 0xffffc860.toInt())
            .putInt("ballOpacity", 57).putInt("ballSize", 64).putInt("ballIcon", 2).apply()
        val palette = look.palette(activity)
        assertFalse(palette.dark)
        assertEquals(android.graphics.Color.BLACK, palette.onAccent)
        val icon = android.widget.ImageView(look.context(activity))
        styleBall(icon, palette, look)
        assertEquals(0.57f, icon.alpha, 0.001f)
        assertEquals(icon.context.dp(16), icon.paddingTop)
        assertEquals(org.robolectric.RuntimeEnvironment.getApplication().getDrawable(R.drawable.flow_lines)?.intrinsicWidth,
            icon.drawable.intrinsicWidth)
    }

    @Test fun preferredEnglishTechnicalTermsAndAiStyleChangeTranslationInputs() {
        val source = "A race condition can break the API."
        val plain = TextParts.protect(source)
        val preferred = TextParts.protect(source, Glossary.englishTerms)
        assertEquals(listOf("API"), plain.literals.values.toList())
        assertEquals(listOf("race condition", "API"), preferred.literals.values.toList())
        assertEquals(source, preferred.restore(preferred.encoded))
        assertEquals(4, (0..3).map { cloudStyle(it, false) }.distinct().size)
        assertTrue(cloudStyle(3, true).contains("Preserve English technical terms verbatim"))
    }

    @Test fun settingsTaskIsExcludedFromRecentsCleanup() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val info = app.packageManager.getActivityInfo(ComponentName(app, SettingsActivity::class.java), 0)
        assertTrue(info.flags and android.content.pm.ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
    }

    @Test fun grantRestoredWhileDialogIsOpenAvoidsAnotherTripToSystemSettings() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        activity.window.decorView.labels().single { it is Button && it.text == "开始区域翻译" }.performClick()
        val prompt = ShadowAlertDialog.getLatestAlertDialog()
        Settings.Secure.putString(activity.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(activity, ScreenService::class.java).flattenToShortString())
        prompt.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test fun regionNeedsAnExplicitConfirmationAndReturnsTheSelectedRectangle() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        var selected: Rect? = null
        val picker = RegionView(activity) { selected = it }
        val size = View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY)
        picker.measure(size, size)
        picker.layout(0, 0, 700, 700)
        fun touch(action: Int, x: Float, y: Float) {
            MotionEvent.obtain(0, 20, action, x, y, 0).also {
                picker.dispatchTouchEvent(it)
                it.recycle()
            }
        }
        assertFalse(picker.labels().filterIsInstance<Button>().single { it.text == "翻译" }.isEnabled)
        touch(MotionEvent.ACTION_DOWN, 90f, 170f)
        touch(MotionEvent.ACTION_MOVE, 330f, 420f)
        touch(MotionEvent.ACTION_UP, 330f, 420f)
        assertNull(selected)
        val confirm = picker.labels().filterIsInstance<Button>().single { it.text == "翻译" }
        assertTrue(confirm.isEnabled)
        confirm.performClick()
        assertEquals(Rect(90, 170, 330, 420), selected)
    }

    @Test fun persistedSystemGrantSurvivesClosingAndOpeningSettingsWithoutAPrompt() {
        val initial = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val context = initial.get()
        val service = ComponentName(context, ScreenService::class.java)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            service.flattenToShortString())
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        prefs.edit().putInt("regionSession", Session.Paused.ordinal).putString("target", "fr").apply()
        initial.close()
        val reopened = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val labels = reopened.window.decorView.labels().map { it.text.toString() }
        assertTrue(labels.any { it.contains("已授权 · 等待系统连接") })
        assertNull(shadowOf(reopened).nextStartedActivity)
        assertNull(ShadowAlertDialog.getLatestAlertDialog())
        assertEquals("fr", prefs.getString("target", null))
        assertEquals(Session.Paused.ordinal, prefs.getInt("regionSession", -1))
    }

    @Test fun finishingSettingsLeavesTheSessionRunningAndEndingItPreservesAuthorization() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val app = activity.get().applicationContext
        val component = ComponentName(app, ScreenService::class.java).flattenToShortString()
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, component)
        val preferences = Preferences(app, Product(app))
        val controller = Robolectric.buildService(ScreenService::class.java).create()
        try {
            val service = controller.get()
            ScreenService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val foreground = shadowOf(service)
            assertNotNull(foreground.lastForegroundNotification)
            activity.close()
            assertTrue(ScreenService.isConnected.value)
            assertFalse(foreground.isForegroundStopped)
            preferences.session = Session.Stopped
            assertTrue(foreground.isForegroundStopped)
            assertEquals(component, Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES))
        } finally { controller.destroy() }
    }

    @Test fun recognitionKeepsParagraphSentencesTogetherInScreenOrder() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val product = Product(activity)
        val result = product.layout(listOf(
            Block("Instead, reuse the first result.", Rect(30, 92, 260, 114), .74f, 8),
            Block("The API can return twice.", Rect(30, 66, 250, 88), .92f, 8),
            Block("Independent heading", Rect(30, 160, 260, 182), .96f, 9)
        ))
        assertEquals(2, result.size)
        assertEquals("The API can return twice. Instead, reuse the first result.", result.first().text)
        assertEquals(.74f, result.first().confidence)
    }

    @Test fun fixedFiveLanguageSamplesRetainFullContextAndLiterals() {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        val samples = JSONArray(activity.assets.open("quality-samples.json").bufferedReader().use { it.readText() })
        val languages = mutableSetOf<String>()
        var before = 0
        var after = 0
        for (index in 0 until samples.length()) {
            val item = samples.getJSONObject(index)
            val source = item.getString("source")
            val original = item.getString("text")
            languages.add(source)
            val prepared = TextParts.protect(original)
            before += prepared.encoded.split(Regex("⟦[0-9]+⟧")).count { run -> run.any(Char::isLetter) }
            val parts = TextParts.split(original, source)
            after += parts.count { it.translate }
            assertEquals(original, parts.joinToString("") { it.text })
            assertEquals(original, prepared.restore(prepared.encoded))
            assertTrue(item.getString("reference").isNotBlank())
        }
        assertEquals(setOf("zh", "en", "ja", "ru", "fr"), languages)
        assertEquals(samples.length(), after)
        assertTrue("Former requests: $before; paragraph requests: $after", before > after)
        println("Input comparison over six fixed passages: $before fragmented requests → $after paragraph requests")
    }

    private fun View.labels(): List<TextView> = when (this) {
        is TextView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).labels() }
        else -> emptyList()
    }
}
