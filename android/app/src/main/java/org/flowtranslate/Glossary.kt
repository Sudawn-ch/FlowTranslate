package org.flowtranslate

internal object Glossary {
    private data class Term(val pattern: Regex, val zh: String, val en: String)
    private val terms = listOf(
        term("race condition", "竞态条件。结果取决于多个操作发生的先后顺序。", "The result depends on the timing of concurrent operations."),
        term("breaking change", "不兼容变更。升级后原有调用可能需要修改。", "A change that can require existing callers to update."),
        term("pull request|merge request", "合并请求。提交改动后，请求他人审查并合入代码。", "A proposal to review and merge code changes."),
        term("idempotent|idempotency", "幂等。使用相同输入重复执行，效果和执行一次一样。", "Repeating the same operation has the same effect as running it once."),
        term("rate limit|rate limiting", "限流。限制单位时间内可执行的请求数量。", "A limit on how many requests may be made in a given time."),
        term("API", "应用程序编程接口。约定软件如何调用另一个软件的功能。", "Application programming interface, a contract for calling software functionality."),
        term("LLM", "大语言模型。用于理解和生成文字。", "Large language model, used to process and generate text.")
    )

    private fun term(regex: String, zh: String, en: String) =
        Term(Regex("(?<![A-Za-z0-9_])(?i:$regex)(?![A-Za-z0-9_])"), zh, en)

    val englishTerms = Regex(terms.joinToString("|") { it.pattern.pattern })

    fun notes(text: String, into: String): List<String> = terms.mapNotNull { item ->
        item.pattern.find(text)?.value?.let { "$it · " + if (into == "zh") item.zh else item.en }
    }.take(4)
}
