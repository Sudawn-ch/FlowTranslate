package org.flowtranslate

import java.text.BreakIterator
import java.util.Locale

internal data class TextPart(val text: String, val translate: Boolean) {
    val input: String get() = text.trim()
    fun withTranslation(output: String): String =
        text.takeWhile(Char::isWhitespace) + output.trim() + text.takeLastWhile(Char::isWhitespace)
}

internal data class ProtectedParagraph(val encoded: String, val literals: Map<String, String>) {
    fun restore(output: String): String? {
        val seen = mutableSetOf<String>()
        var invalid = false
        val bracketed = marker.replace(output) { match ->
            val id = match.groupValues[1].filterNot(Char::isWhitespace)
            val literal = literals[id]
            if (literal == null || !seen.add(id)) invalid = true
            literal.orEmpty()
        }
        // Some local models preserve the marker number but remove its brackets.
        val restored = bareMarker.replace(bracketed) { match ->
            val literal = literals[match.value] ?: return@replace match.value
            if (!seen.add(match.value)) invalid = true
            literal
        }
        return restored.takeIf { !invalid && seen.size == literals.size && it.isNotBlank() }
    }

    fun preservesLiterals(output: String): Boolean = literals.values.groupingBy { it }.eachCount().all { (text, count) ->
        Regex(Regex.escape(text)).findAll(output).count() == count
    }

    companion object {
        private val marker = Regex("""[\[［【〔⟦〈<]+[ \t]*(\d(?:[ \t]*\d){7,})[ \t]*[\]］】〕⟧〉>]+""")
        private val bareMarker = Regex("""(?<![\d\[(［【〔⟦〈<])71829\d{4}(?![\d\])］】〕⟧〉>])""")
    }
}

internal object TextParts {
    private const val CHUNK = 850
    private val paragraphGap = Regex("""\r?\n(?:[ \t]*\r?\n)+""")
    private val literals = Regex(
        """(?m)\x60{3,}[\s\S]*?(?:\x60{3,}|\z)|\x60[^\x60\r\n]+\x60|""" +
        """^[ \t]*(?:[$][ \t]+|(?:git[ \t]+(?:clone|checkout|switch|pull|push|fetch|commit|status|diff|log|add|rebase|merge|init|remote)|(?:npm|npx|pip|pip3|docker|kubectl|gradle|dotnet)[ \t]+(?:install|run|build|test|publish|restore|exec|apply|create|pull)|(?:adb|sudo|curl|wget|ssh|chmod)[ \t]+\S+)\b)[^\r\n]*|""" +
        """https?://[^\s<>"\x60]+|mailto:[^\s<>"\x60]+|www\.[^\s<>"\x60]+|""" +
        """(?<![\p{L}\p{N}_])(?:[A-Za-z]:\\|(?:~|\.\.?)?/)[\w.@~+/-]+(?:\\[\w.@~+ -]+)*|""" +
        """(?<![\p{L}\p{N}_])[\w.-]+(?:[/\\][\w.@+-]+)+|""" +
        """\b[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+\b|\b[a-z][a-z0-9]*[A-Z][A-Za-z0-9]*\b|""" +
        """\b(?:[A-Z][A-Z0-9]+(?:_[A-Z0-9]+)+|[a-z]+(?:_[a-z0-9]+)+|GitHub|GitLab|OpenAI|ChatGPT|LLM|API|SDK|CLI|JSON|HTTP|HTTPS|OAuth|WebView|Docker|Kubernetes|TypeScript|JavaScript)\b"""
    )
    private val codeLine = Regex(
        """(?m)^[ \t]*(?:[{}\[\]();]+[;,]?|(?:import|package|using)[ \t]+[\w.*]+;?|(?:const|let|var|val)[ \t]+[\w$]+[ \t]*[:=][^\r\n]*|(?:public|private|protected|class|def|fun|function|return)[ \t]+[^\r\n]*[{};:])[ \t]*$"""
    )
    private val protected = Regex(literals.pattern + "|" + codeLine.pattern)

    fun prose(text: String): String = protected.replace(text, " ")

    fun translatable(text: String): Boolean = prose(text).any(Char::isLetter)

    fun protect(text: String, extra: Regex? = null): ProtectedParagraph {
        val pattern = if (extra == null) protected else Regex(protected.pattern + "|" + extra.pattern)
        val matches = pattern.findAll(text)
        val literals = linkedMapOf<String, String>()
        var id = 718290000
        val encoded = buildString {
            var previous = 0
            for (match in matches) {
                while (id.toString() in text) id++
                val key = (id++).toString()
                append(text, previous, match.range.first).append('⟦').append(key).append('⟧')
                literals[key] = match.value
                previous = match.range.last + 1
            }
            append(text, previous, text.length)
        }
        return ProtectedParagraph(encoded, literals)
    }

    fun split(text: String, source: String = "auto"): List<TextPart> = buildList {
        if (text.isEmpty()) return@buildList
        val literals = protected.findAll(text).map(MatchResult::range).toList()
        val sentences = BreakIterator.getSentenceInstance(Locale.forLanguageTag(source)).apply { setText(text) }
        val graphemes = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
        fun section(first: Int, last: Int) {
            var start = first
            while (start < last) {
                val limit = (start + CHUNK).coerceAtMost(last)
                val sentence = if (limit < last) sentences.preceding(limit + 1) else last
                val space = (limit - 1 downTo (start + CHUNK * 2 / 3))
                    .firstOrNull { text[it].isWhitespace() }?.plus(1) ?: -1
                val boundary = when {
                    limit == last -> last
                    sentence > start + CHUNK / 3 -> sentence
                    space > start -> space
                    else -> graphemes.preceding(limit + 1).takeIf { it > start } ?: graphemes.following(start)
                }
                val literal = literals.firstOrNull { boundary > it.first && boundary <= it.last }
                val end = when {
                    literal == null -> boundary
                    literal.first > start -> literal.first
                    else -> literal.last + 1
                }
                val part = text.substring(start, end)
                add(TextPart(part, translatable(part)))
                start = end
            }
        }
        var start = 0
        for (gap in paragraphGap.findAll(text)) {
            if (literals.any { gap.range.first in it }) continue
            section(start, gap.range.first)
            add(TextPart(gap.value, false))
            start = gap.range.last + 1
        }
        section(start, text.length)
    }
}
