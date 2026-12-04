package org.flowtranslate

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.AtomicFile
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation as MlTranslation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

class Engines(private val context: Context, private val product: Product, private val prefs: Preferences) {
    private val models get() = RemoteModelManager.getInstance()
    private var identifier: com.google.mlkit.nl.languageid.LanguageIdentifier? = null
    private val clients = linkedMapOf<Pair<String, String>, Translator>()
    private val tessRoot = File(context.filesDir, "ocr")
    private val russian = File(tessRoot, "tessdata/rus.traineddata")

    fun release() {
        identifier?.close()
        identifier = null
        clients.values.forEach { it.close() }
        clients.clear()
    }

    suspend fun installed() = models.getDownloadedModels(TranslateRemoteModel::class.java).await().map { it.language }.toSet()
    suspend fun download(code: String) = models.download(TranslateRemoteModel.Builder(code).build(), DownloadConditions.Builder().build()).await()
    suspend fun delete(code: String) = models.deleteDownloadedModel(TranslateRemoteModel.Builder(code).build()).await()

    fun hasRussian() = russian.isFile
    fun deleteRussian() { AtomicFile(russian).delete() }

    suspend fun downloadRussian(progress: suspend (Int) -> Unit) = withContext(Dispatchers.IO) {
        russian.parentFile?.mkdirs()
        val connection = URI("https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/4.1.0/rus.traineddata")
            .toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 20000
        try {
            val size = connection.contentLengthLong
            val atomic = AtomicFile(russian)
            val out = atomic.startWrite()
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                var read = 0L
                var last = -1
                connection.inputStream.use { input ->
                    val buffer = ByteArray(32768)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        read += count
                        check(read <= 10_000_000)
                        out.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        val percent = if (size > 0) (read * 100 / size).toInt() else 0
                        if (percent != last) { progress(percent); last = percent }
                    }
                }
                check(read > 100_000 && (size <= 0 || size == read))
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                check(hash.equals(product.languages.single { it.code == "ru" }.ocrHash, ignoreCase = true))
                atomic.finishWrite(out)
            } catch (e: Exception) {
                atomic.failWrite(out)
                throw e
            }
        } finally { connection.disconnect() }
    }

    suspend fun ocr(bitmap: Bitmap, hint: String): List<Block> {
        if (hint == "ru" && !hasRussian()) error("请下载俄语 OCR 模型。")
        val image = InputImage.fromBitmap(bitmap, 0)
        val passes = when (hint) {
            "zh", "ja", "ru" -> listOf(hint)
            "en", "fr" -> listOf("en")
            else -> listOf("en", "ja", "zh", "ru")
        }
        val candidates = mutableListOf<Block>()
        for ((passIndex, pass) in passes.withIndex()) {
            currentCoroutineContext().ensureActive()
            val detected = if (pass == "ru") {
                if (hasRussian()) recognizeRussian(bitmap) else emptyList()
            } else {
                val recognizer = when (pass) {
                    "ja" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
                    "zh" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
                    else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                }
                val work = recognizer.process(image)
                try {
                    work.await().textBlocks.flatMapIndexed { index, item ->
                        item.lines.mapNotNull { line ->
                            line.boundingBox?.let { Block(cleanOcr(line.text), it,
                                line.confidence, passIndex * 100_000 + index) }
                        }
                    }
                } finally {
                    // The current native recognition can still be reading the bitmap after coroutine cancellation.
                    if (!work.isComplete) withContext(NonCancellable) { runCatching { work.await() } }
                    recognizer.close()
                }
            }
            candidates.addAll(detected.filter { block ->
                block.text.isNotBlank() && (hint != "auto" || matchesScript(block.text, pass))
            })
        }
        val best = mutableListOf<Block>()
        for (block in candidates.sortedWith(compareByDescending<Block> { it.confidence }.thenByDescending { it.bounds.width() })) {
            if (best.none {
                product.overlap(it.bounds, block.bounds) >= .72 &&
                    minOf(it.bounds.height(), block.bounds.height()) >= maxOf(it.bounds.height(), block.bounds.height()) * .60
            }) best.add(block)
        }
        return best
    }

    private fun matchesScript(text: String, pass: String): Boolean {
        val letters = text.count(Char::isLetter)
        val kana = text.count { it.code in 0x3040..0x30ff }
        val han = text.count { it.code in 0x3400..0x9fff }
        val cyrillic = text.count { it.code in 0x0400..0x052f }
        return when (pass) {
            "ja" -> kana > 0 && (han + kana) * 3 >= letters
            "zh" -> han > 0 && han * 2 >= letters && kana == 0
            "ru" -> cyrillic > 0 && cyrillic * 2 >= letters
            else -> kana + han + cyrillic == 0
        }
    }

    private fun cleanOcr(text: String) = text.replace("\u00ad", "").replace('\u00a0', ' ').trim()

    private suspend fun recognizeRussian(bitmap: Bitmap) = withContext(Dispatchers.Default) {
        val tess = TessBaseAPI()
        try {
            if (!tess.init(tessRoot.absolutePath, "rus")) error("俄语 OCR 模型无法读取，请重新下载。")
            tess.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
            tess.setImage(bitmap)
            tess.utF8Text
            val iterator = tess.resultIterator ?: return@withContext emptyList()
            val level = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
            buildList {
                var paragraph = -1
                do {
                    currentCoroutineContext().ensureActive()
                    if (iterator.isAtBeginningOf(TessBaseAPI.PageIteratorLevel.RIL_PARA)) paragraph--
                    val text = cleanOcr(iterator.getUTF8Text(level).orEmpty())
                    val bounds = iterator.getBoundingRect(level)
                    if (text.isNotEmpty() && bounds != null)
                        add(Block(text, bounds, iterator.confidence(level) / 100f, paragraph))
                } while (iterator.next(level))
            }
        } finally { tess.recycle() }
    }

    private suspend fun identify(text: String, contextLanguage: String? = null): String? {
        val prose = TextParts.prose(text)
        val letters = prose.count(Char::isLetter)
        if (letters == 0) return contextLanguage
        val han = prose.count { it.code in 0x3400..0x9fff }
        val kana = prose.count { it.code in 0x3040..0x30ff }
        val cyrillic = prose.count { it.code in 0x0400..0x052f }
        if (kana > 0 && (han + kana) * 3 >= letters) return "ja"
        if (cyrillic * 2 >= letters) return "ru"
        if (han * 2 >= letters) return if (contextLanguage == "ja" && letters < 10) "ja" else "zh"
        if (letters < 7 && contextLanguage in setOf("en", "fr")) return contextLanguage
        val client = identifier ?: LanguageIdentification.getClient().also { identifier = it }
        val guess = client.identifyPossibleLanguages(prose.take(1600)).await().maxByOrNull { it.confidence }
        val code = guess?.languageTag?.substringBefore('-')
        if (code != null && product.accepts(code) && guess.confidence >= .5f) return code
        if (guess != null && guess.confidence >= .65f && code != "und") return null
        return contextLanguage ?: code?.takeIf { product.accepts(it) && (guess?.confidence ?: 0f) >= .25f }
    }

    private data class Work(val source: String, val input: String, val key: String)
    private data class Plan(val block: Block, val parts: List<Pair<TextPart, Work?>>, val unknown: Boolean)
    private data class Answer(val text: String, val terms: List<String> = emptyList(), val notes: List<String> = emptyList()) {
        fun encode() = JSONObject().put("text", text).put("terms", JSONArray(terms)).put("notes", JSONArray(notes)).toString()
    }

    private suspend fun offline(input: String, from: String, to: String, keepEnglish: Boolean): String? {
        val client = clients.getOrPut(from to to) {
            MlTranslation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build())
        }
        val paragraph = protect(input, keepEnglish)
        if (paragraph.literals.isEmpty()) return client.translate(input).await().takeIf { it.isNotBlank() }
        val contextual = client.translate(paragraph.encoded).await()
        paragraph.restore(contextual)?.let { return it }
        currentCoroutineContext().ensureActive()
        // Retry the whole source once if the model has changed a marker.
        val plain = client.translate(input).await()
        return plain.takeIf { it.isNotBlank() && paragraph.preservesLiterals(it) }
    }

    suspend fun translate(blocks: List<Block>, cloud: Boolean, warn: (String) -> Unit = {}): List<Translation> {
        val source = prefs.source
        val target = prefs.target
        val appearance = Appearance(prefs)
        val style = appearance.style
        val keepEnglish = appearance.enabled("keepEnglish")
        val engine = if (cloud) "cloud-paragraph-4|$style|$keepEnglish|${prefs.base}|${prefs.model}"
            else "mlkit-17.0.3-paragraph-3" + if (keepEnglish) "|english-terms" else ""
        val sample = blocks.asSequence().map { it.text.take(600) }.take(4).joinToString(" ")
        val likelyLanguage = if (source == "auto") identify(sample) else source
        val plans = blocks.map { block ->
            val hasProse = TextParts.translatable(block.text)
            val from = if (!hasProse) target else if (source == "auto") identify(block.text, likelyLanguage) else source
            val code = from ?: "auto"
            val parts = TextParts.split(block.text, code).map { part ->
                val translate = part.translate && from != target && (cloud || from != null)
                part to if (translate) Work(code, part.input, prefs.cacheKey(engine, code, target, part.input)) else null
            }
            Plan(block, parts, !cloud && hasProse && from == null)
        }
        val work = plans.flatMap { plan -> plan.parts.mapNotNull { it.second } }.distinctBy { it.key }
        val saved = withContext(Dispatchers.IO) {
            work.mapNotNull { item ->
                prefs.cached(item.key)?.let { cached ->
                    runCatching {
                        val value = JSONObject(cached)
                        item.key to Answer(value.getString("text"), strings(value.optJSONArray("terms")), strings(value.optJSONArray("notes")))
                    }.getOrNull()
                }
            }.toMap().toMutableMap()
        }
        val pending = work.filter { it.key !in saved }
        val additions = mutableMapOf<String, Answer>()
        val missing = linkedSetOf<String>()
        var failed = false
        if (cloud) {
            for (batch in pending.chunked(minOf(6, product.cloudBatch))) {
                try {
                    val translated = requestCloud(batch, target, style, keepEnglish)
                    batch.zip(translated).forEach { (item, answer) ->
                        if (answer == null) failed = true else additions[item.key] = answer
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed = true; break }
            }
        } else if (pending.isNotEmpty()) {
            val available = installed() + "en"
            for ((from, input, key) in pending) {
                currentCoroutineContext().ensureActive()
                if (from !in available || target !in available) {
                    if (from !in available) missing.add(from)
                    if (target !in available) missing.add(target)
                    continue
                }
                try {
                    val translated = offline(input, from, target, keepEnglish)
                    if (translated == null) failed = true
                    else additions[key] = Answer(translated, Glossary.notes(input, target))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed = true }
            }
        }
        currentCoroutineContext().ensureActive()
        withContext(Dispatchers.IO) { prefs.cache(additions.mapValues { it.value.encode() }) }
        saved.putAll(additions)
        if (missing.isNotEmpty()) warn("请下载离线模型：" + missing.joinToString("、", transform = product::label))
        else if (failed) warn("部分段落未能完整核验，已保留原文。")
        else if (plans.any { it.unknown }) warn("部分原文语言未识别。可手动指定源语言。")
        return plans.map { plan ->
            val incomplete = plan.unknown || plan.parts.any { (_, item) -> item != null && item.key !in saved }
            val notes = mutableListOf<String>()
            val terms = mutableListOf<String>()
            val output = buildString {
                for ((part, workItem) in plan.parts) {
                    val answer = workItem?.let { saved[it.key] }
                    if (answer != null) {
                        notes.addAll(answer.notes)
                        terms.addAll(answer.terms)
                        val restored = part.withTranslation(answer.text)
                        if (target in latinOutput && workItem?.source in eastAsian &&
                            !startsWithWhitespace(restored) && lastOrNull()?.isLetterOrDigit() == true &&
                            restored.firstOrNull()?.isLetterOrDigit() == true) append(' ')
                        append(restored)
                    } else append(part.text)
                }
            }
            Translation(plan.block, output, incomplete, terms.distinct(), notes.distinct())
        }
    }

    private fun startsWithWhitespace(text: String) = text.firstOrNull()?.isWhitespace() == true

    private fun protect(input: String, keepEnglish: Boolean) =
        TextParts.protect(input, Glossary.englishTerms.takeIf { keepEnglish })

    private suspend fun requestCloud(batch: List<Work>, to: String, style: Int, keepEnglish: Boolean): List<Answer?> = withContext(Dispatchers.IO) {
        val key = prefs.key
        val model = prefs.model
        require(prefs.base.isNotBlank() && model.isNotBlank())
        val connection = cloudUrl(prefs.base).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.requestMethod = "POST"
            connection.connectTimeout = 10000
            connection.readTimeout = 25000
            connection.setRequestProperty("Content-Type", "application/json")
            if (key.isNotEmpty()) connection.setRequestProperty("Authorization", "Bearer $key")
            connection.doOutput = true
            val input = JSONArray(batch.map { JSONObject().put("source", it.source).put("text", it.input) })
            val instruction = cloudStyle(style, keepEnglish)
            val body = JSONObject().put("model", model).put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content",
                    product.prompt + " Target: " + product.label(to) + " " + instruction))
                .put(JSONObject().put("role", "user").put("content", input.toString())))
            currentCoroutineContext().ensureActive()
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            check(connection.responseCode in 200..299)
            val raw = connection.inputStream.bufferedReader().use { it.readText() }
            val choice = JSONObject(raw).getJSONArray("choices").getJSONObject(0)
            check(choice.optString("finish_reason") !in setOf("length", "content_filter"))
            val content = choice.getJSONObject("message").getString("content").trim()
            val parsed = JSONArray(content.removePrefix("\u0060\u0060\u0060json").removePrefix("\u0060\u0060\u0060")
                .removeSuffix("\u0060\u0060\u0060").trim())
            check(parsed.length() == batch.size)
            batch.mapIndexed { index, item ->
                val entry = parsed.optJSONObject(index) ?: return@mapIndexed null
                val translation = entry.optString("text").takeIf { it.isNotBlank() &&
                    protect(item.input, keepEnglish).preservesLiterals(it) } ?: return@mapIndexed null
                Answer(translation, grounded(entry.optJSONArray("terms"), item.input), grounded(entry.optJSONArray("notes"), item.input))
            }
        } finally { connection.disconnect() }
    }

    private fun grounded(array: JSONArray?, input: String): List<String> = buildList {
        if (array == null) return@buildList
        for (index in 0 until minOf(array.length(), 4)) {
            val note = array.optJSONObject(index) ?: continue
            val quote = note.optString("quote").trim()
            val explanation = note.optString("note").trim()
            if (quote.length in 2..180 && explanation.length in 3..180 && input.contains(quote))
                add("$quote · $explanation")
        }
    }

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else (0 until array.length()).map { array.optString(it) }

    companion object {
        private val latinOutput = setOf("en", "fr", "ru")
        private val eastAsian = setOf("zh", "ja")
    }
}

internal fun cloudStyle(style: Int, keepEnglish: Boolean): String {
    val guide = listOf(
        "Use fluent, idiomatic prose.",
        "Preserve the source's structure, register and phrasing as closely as meaning allows.",
        "Use plain everyday language; unpack difficult wording without omitting details.",
        "Use precise software and engineering terminology, retaining technical distinctions."
    )
    return guide.getOrElse(style) { guide[0] } +
        if (keepEnglish) " Preserve English technical terms verbatim, alongside the translation as needed." else ""
}

fun cloudUrl(base: String): URI = URI(base.trimEnd('/') + "/chat/completions").also {
    require(it.scheme == "https" && it.host != null && it.userInfo == null && it.query == null && it.fragment == null) {
        "Base URL 必须为 HTTPS，且不带查询参数。"
    }
}
