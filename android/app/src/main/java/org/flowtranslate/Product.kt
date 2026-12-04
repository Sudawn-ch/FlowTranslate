package org.flowtranslate

import android.content.Context
import android.graphics.Rect
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Language(val code: String, val label: String, val ocrHash: String)
data class Block(val text: String, val bounds: Rect, val confidence: Float = 1f, val paragraph: Int? = null)
data class Translation(val block: Block, val text: String, val incomplete: Boolean = false,
    val terms: List<String> = emptyList(), val notes: List<String> = emptyList())

class Product(context: Context) {
    private val spec = JSONObject(context.assets.open("product.json").bufferedReader().use { it.readText() })
    val languages = spec.getJSONArray("languages").let { array ->
        (0 until array.length()).map {
            val item = array.getJSONObject(it)
            Language(item.getString("code"), item.getString("label"), item.getString("ocrHash"))
        }
    }
    val defaultTarget = spec.getString("defaultTarget")
    val cacheEntries = spec.getInt("cacheEntries")
    val cloudBatch = spec.getInt("cloudBatch")
    val prompt = spec.getString("prompt")
    val sensitive = Regex(spec.getString("sensitive"))

    fun label(code: String) = languages.firstOrNull { it.code == code }?.label ?: code
    fun accepts(code: String) = languages.any { it.code == code }
    fun translatable(text: String) = text.length >= 2 && TextParts.translatable(text)

    fun layout(input: List<Block>): List<Block> {
        val blocks = mutableListOf<Block>()
        val ordered = input.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }, { -it.text.length }))
        var lastLine: Block? = null
        for (candidate in ordered) {
            val text = candidate.text.trim()
            if (text.isBlank()) continue
            val bounds = candidate.bounds
            if (blocks.any { it.text.contains(text) && overlap(it.bounds, bounds) >= .85 }) continue
            if (blocks.removeAll { text.contains(it.text) && overlap(bounds, it.bounds) >= .85 }) lastLine = null
            val previous = blocks.lastOrNull()
            val line = lastLine
            if (previous != null && line != null) {
                val row = line.bounds
                val height = minOf(row.height(), bounds.height()).coerceAtLeast(1)
                val sameLine = kotlin.math.abs(row.centerY() - bounds.centerY()) < height * .3 &&
                    bounds.left - row.right in -2..height
                val sameParagraph = candidate.paragraph != null && line.paragraph == candidate.paragraph &&
                    bounds.top - row.bottom in -height / 3..height
                val wrapped = bounds.top - row.bottom in -height / 4..height / 3 &&
                    kotlin.math.abs(row.left - bounds.left) < height &&
                    row.width() >= bounds.width() * .75 && line.text.length >= 18 && text.length >= 10
                if ((sameLine || sameParagraph || wrapped) && (sameLine || translatable(previous.text) && translatable(text))) {
                    blocks[blocks.lastIndex] = previous.copy(
                        text = previous.text + if (previous.text.last().code in 0x3000..0x9fff &&
                            text.first().code in 0x3000..0x9fff) text else " " + text,
                        bounds = Rect(previous.bounds).apply { union(bounds) },
                        confidence = minOf(previous.confidence, candidate.confidence)
                    )
                    lastLine = candidate
                    continue
                }
            }
            blocks.add(candidate.copy(text = text))
            lastLine = candidate
        }
        return blocks
    }

    fun overlap(a: Rect, b: Rect): Double {
        val intersection = Rect(a)
        if (!intersection.intersect(b)) return 0.0
        return intersection.width().toDouble() * intersection.height() /
            minOf(a.width().toDouble() * a.height(), b.width().toDouble() * b.height()).coerceAtLeast(1.0)
    }
}

class Preferences(context: Context, private val product: Product) {
    val data = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val results = context.getSharedPreferences("translations", Context.MODE_PRIVATE)
    var session: Session
        get() = Session.entries.getOrElse(data.getInt("regionSession", Session.Active.ordinal)) { Session.Active }
        set(value) { data.edit().putInt("regionSession", value.ordinal).apply() }
    val source get() = data.getString("source", "auto") ?: "auto"
    val target get() = data.getString("target", product.defaultTarget) ?: product.defaultTarget
    val mode get() = data.getInt("mode", 2)
    val font get() = data.getInt("font", 15)
    val base get() = data.getString("base", "") ?: ""
    val model get() = data.getString("model", "") ?: ""
    val key get() = data.getString("secret", null)?.let { runCatching { unseal(it) }.getOrNull() }.orEmpty()
    val blocked get() = data.getString("blocked", "").orEmpty().split('\n', ',', ';').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    fun setCloud(base: String, model: String, newKey: String?) {
        val edit = data.edit().putString("base", base).putString("model", model)
        if (newKey != null) edit.putString("secret", seal(newKey))
        edit.apply()
    }

    fun clearKey() { data.edit().remove("secret").apply() }
    fun clearCache() { synchronized(cacheLock) { results.edit().clear().apply() } }
    fun cacheKey(engine: String, from: String, to: String, text: String) =
        MessageDigest.getInstance("SHA-256").digest("$engine\u0000$from\u0000$to\u0000$text".toByteArray())
            .let { Base64.encodeToString(it, Base64.NO_WRAP) }

    fun cached(id: String): String? = synchronized(cacheLock) {
        results.getString(id, null)?.let { runCatching { unseal(it.substringAfter('|')) }.getOrNull() }
    }

    fun cache(values: Map<String, String>) = synchronized(cacheLock) {
        if (values.isEmpty()) return
        runCatching {
            val entries = results.all
            val edit = results.edit()
            entries.entries.filter { it.key !in values }.sortedBy { it.value.toString().substringBefore('|') }
                .take((entries.keys.union(values.keys).size - product.cacheEntries).coerceAtLeast(0))
                .forEach { edit.remove(it.key) }
            values.entries.take(product.cacheEntries).forEach { (key, value) ->
                edit.putString(key, System.currentTimeMillis().toString() + "|" + seal(value))
            }
            edit.apply()
        }
        Unit
    }

    private fun secretKey(): SecretKey = synchronized(cacheLock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("flowtranslate", null) as? SecretKey) ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder("flowtranslate",
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
    }

    private fun seal(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    private fun unseal(value: String): String {
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return cipher.doFinal(bytes.copyOfRange(12, bytes.size)).decodeToString()
    }

    companion object { private val cacheLock = Any() }
}

enum class Session { Active, Paused, Stopped }
