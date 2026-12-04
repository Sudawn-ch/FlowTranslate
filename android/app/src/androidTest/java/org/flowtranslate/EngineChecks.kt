package org.flowtranslate

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

class EngineChecks : Instrumentation() {
    private var phase = "offline"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        phase = arguments?.getString("phase") ?: "offline"
        start()
    }

    override fun onStart() {
        val lines = mutableListOf<String>()
        val status = try {
            runBlocking { withTimeout(360_000) { checkEngines(lines) } }
            Activity.RESULT_OK
        } catch (e: Exception) {
            lines.add("FAIL " + e.stackTraceToString())
            Activity.RESULT_CANCELED
        }
        finish(status, Bundle().apply { putString("stream", "\n" + lines.joinToString("\n") + "\n") })
    }

    private suspend fun checkEngines(lines: MutableList<String>) {
        val ctx = targetContext
        val product = Product(ctx)
        val prefs = Preferences(ctx, product)
        val engines = Engines(ctx, product, prefs)
        val samples = JSONObject(ctx.assets.open("samples.json").bufferedReader().use { it.readText() })
        if (phase == "models") {
            for (language in product.languages.filter { it.code != "en" }) {
                engines.download(language.code)
                lines.add("PASS download " + language.code)
            }
            engines.downloadRussian {}
            lines.add("PASS download Russian OCR")
            return
        }
        val savedSource = prefs.source
        val savedTarget = prefs.target
        try {
            check(!product.translatable("git status") && product.sensitive.containsMatchIn("card number"))
            if (phase == "quality") {
                val cases = JSONArray(ctx.assets.open("quality-samples.json").bufferedReader().use { it.readText() })
                prefs.clearCache()
                for (index in 0 until cases.length()) {
                    val fixture = cases.getJSONObject(index)
                    val id = fixture.getString("id")
                    val from = fixture.getString("source")
                    val to = fixture.getString("target")
                    val original = fixture.getString("text")
                    prefs.data.edit().putString("source", from).putString("target", to).commit()
                    val before = fragmentedBaseline(original, from, to)
                    val after = engines.translate(listOf(Block(original, Rect())), cloud = false).single()
                    lines.add("$id baseline: $before")
                    lines.add("$id paragraph: " + after.text)
                    lines.add("$id reference: " + fixture.getString("reference"))
                    lines.add("$id review: " + fixture.getString("check"))
                    check(!after.incomplete && after.text.isNotBlank() && after.text != original &&
                        TextParts.protect(original).preservesLiterals(after.text)) { "Incomplete paragraph $id" }
                }
                return
            }
            for ((code, _) in product.languages) {
                val sample = samples.getString(code).substringBefore("。").substringBefore(".")
                val bitmap = Bitmap.createBitmap(1800, 140, Bitmap.Config.ARGB_8888)
                try {
                    Canvas(bitmap).apply {
                        drawColor(Color.WHITE)
                        drawText(sample, 18f, 80f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.BLACK
                            textSize = 39f
                        })
                    }
                    val recognized = engines.ocr(bitmap, code).joinToString(" ") { it.text }
                    val score = similarity(sample, recognized)
                    check(score >= .75) { "OCR $code $score $recognized" }
                    lines.add("PASS OCR $code $score $recognized")
                } finally { bitmap.recycle() }
            }

            prefs.clearCache()
            for ((from, _) in product.languages) {
                for ((to, _) in product.languages.filter { it.code != from }) {
                    prefs.data.edit().putString("source", from).putString("target", to).commit()
                    val sample = samples.getString(from)
                    val block = Block(sample, Rect(0, 0, 1600, 140))
                    val translated = engines.translate(listOf(block), cloud = false).single().text
                    check(translated.isNotBlank() && translated != sample) { "Translation $from → $to" }
                    lines.add("PASS translate $from → $to $translated")
                }
            }
        } finally {
            prefs.clearCache()
            prefs.data.edit().putString("source", savedSource).putString("target", savedTarget).apply()
            engines.release()
        }
    }

    // All fixed samples fit in a single old-style chunk. v0.2 translated the prose between
    // protected literals separately. This comparison uses the same real on-device model.
    private suspend fun fragmentedBaseline(source: String, from: String, to: String): String {
        val client = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build())
        try {
            val paragraph = TextParts.protect(source)
            val result = StringBuilder()
            suspend fun appendProse(slice: String) {
                result.append(if (slice.any(Char::isLetter))
                    TextPart(slice, true).withTranslation(client.translate(slice.trim()).await()) else slice)
            }
            var cursor = 0
            for (marker in Regex("⟦([0-9]+)⟧").findAll(paragraph.encoded)) {
                appendProse(paragraph.encoded.substring(cursor, marker.range.first))
                result.append(paragraph.literals.getValue(marker.groupValues[1]))
                cursor = marker.range.last + 1
            }
            appendProse(paragraph.encoded.substring(cursor))
            return result.toString()
        } finally { client.close() }
    }

    private fun similarity(first: String, second: String): Double {
        val a = first.lowercase().filter(Char::isLetterOrDigit)
        val b = second.lowercase().filter(Char::isLetterOrDigit)
        var previous = IntArray(b.length + 1) { it }
        var row = IntArray(b.length + 1)
        for (i in a.indices) {
            row[0] = i + 1
            for (j in b.indices) row[j + 1] = minOf(row[j] + 1, previous[j + 1] + 1, previous[j] + if (a[i] == b[j]) 0 else 1)
            val swap = previous
            previous = row
            row = swap
        }
        return 1.0 - previous.last().toDouble() / maxOf(1, a.length, b.length)
    }
}
