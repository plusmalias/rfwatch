package com.rfwatch.core.cs.spy

/** Everyone whose lists the spyware check uses, and the licence texts some of them ask to be shown. One paragraph each. */
object SpywareCredits {
    private const val AUDITOR = "GrapheneOS Auditor, https://github.com/GrapheneOS/Auditor: how to recognise a phone running GrapheneOS. " +
        "MIT licence. Copyright 2018-2026 GrapheneOS"

    /** Never throws: a missing credit must not stop the page from opening. A test checks that none is missing. */
    fun all(): List<String> {
        val list = IndicatorDb.notices()
        // The licence texts come last, below everyone they belong to.
        val licences = list.indexOfFirst { it == "MIT LICENCE" }.let { if (it < 0) list.size else it }
        return list.take(licences) + TrackerSummary.CREDIT + AUDITOR + apps() + list.drop(licences)
    }

    /** The part of the app list's notes that says who it comes from, without its Markdown. */
    private fun apps(): List<String> = resource("apps/SOURCES.md").substringAfter("\n## ", "").let { "## $it" }
        .replace("**", "").replace("`", "").split("\n\n", "\n- ", "\n## ")
        .map { it.removePrefix("## ").removePrefix("- ").replace(Regex("\\s*\\n\\s*"), " ").trim() }.filter { it.isNotEmpty() }

    private fun resource(name: String): String = try {
        javaClass.getResourceAsStream("/spyware/$name")?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
    } catch (_: java.io.IOException) {
        ""
    }
}
