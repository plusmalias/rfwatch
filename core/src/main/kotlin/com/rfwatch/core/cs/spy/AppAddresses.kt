package com.rfwatch.core.cs.spy

/**
 * Finds listed internet addresses in the text of an app's code. Give one of these to [TrackerFiles.readText] for all the files of
 * one app. Works on bytes as they come, so an address in the middle of a long text is found and memory stays small.
 *
 * Only the code is read. An address in the app's resources, assets or native libraries isn't seen, nor one that is split up or
 * scrambled in the code, so finding none doesn't clear an app.
 */
class AppAddresses(private val lookUp: (String) -> DomainMatch? = IndicatorDb::domainMatch) : DexText {

    /** The best address of each family: an ad blocker holds thousands, and which ones makes no difference. */
    private val best = HashMap<String, DomainMatch>()
    private val seen = HashSet<String>()

    private val run = ByteArray(LONGEST)
    private var length = 0
    private var slashes = 0
    private var afterSlashes = false

    /** The listed addresses found, one for each family. All that needs saving: see [matches]. */
    val hosts: List<String> get() = best.values.sortedWith(ORDER).map { it.host }

    override fun begin() { length = 0; slashes = 0 }

    override fun bytes(buf: ByteArray, from: Int, to: Int) {
        for (i in from until to) {
            val c = buf[i].toInt()
            if (c >= 0 && PART[c]) {
                if (length == 0) afterSlashes = slashes >= 2
                // One too long goes on being counted, so that its end isn't taken for an address.
                if (length < LONGEST) run[length] = buf[i]
                if (length <= LONGEST) length++
                slashes = 0
            } else {
                if (length > 0) finish()
                slashes = if (c == '/'.code) slashes + 1 else 0
            }
        }
    }

    override fun end() { if (length > 0) finish() }

    private fun finish() {
        var to = length
        length = 0
        if (to > LONGEST) return
        var from = 0
        while (from < to && isEdge(run[from])) from++
        while (to > from && isEdge(run[to - 1])) to--
        if (to - from < SHORTEST) return
        var firstDot = -1
        var lastDot = -1
        for (i in from until to) if (run[i] == DOT) { if (firstDot < 0) firstDot = i; lastDot = i }
        if (firstDot < 0) return
        val text = String(run, from, to - from, Charsets.US_ASCII)
        // Most dotted text in code is names of code and files. No listed address starts or ends like these, bar a few under
        // "android" and "google": those names of code are told apart by their capitals, or simply looked up.
        if (!afterSlashes) {
            val first = text.substring(0, firstDot - from).lowercase()
            if (first in CODE || text.substring(lastDot - from + 1).lowercase() in FILES) return
            if (first == "android" && text.any { it in 'A'..'Z' }) return
        }
        if (text in seen) return
        if (seen.size < MOST_SEEN) seen += text
        val m = lookUp(text) ?: return
        val old = best[m.family.name]
        if (old == null || ORDER.compare(m, old) < 0) best[m.family.name] = m
    }

    private fun isEdge(b: Byte) = b == DOT || b == '-'.code.toByte() || b == '_'.code.toByte()

    companion object {
        private const val SHORTEST = 4
        private const val LONGEST = 253
        private const val DOT = '.'.code.toByte()

        /** Only saves looking the same text up twice, so past this many it costs time and nothing else. */
        private const val MOST_SEEN = 50_000

        /** An address last seen longer ago than this is no longer counted. */
        const val OLD_YEARS = 5

        private val PART = BooleanArray(128) { it.toChar().let { c -> c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '-' } }
        private val CODE = setOf("com", "org", "net", "androidx", "java", "javax", "kotlin", "kotlinx", "io", "dalvik")

        /** File endings that are not also the end of real addresses. "so" is one, so it isn't here. */
        private val FILES = setOf("xml", "java", "kt", "json", "png", "jpg", "jpeg", "gif", "webp", "svg", "txt", "html", "htm", "css", "js", "dex", "jar", "apk", "db", "proto", "ttf", "otf", "class")

        /** Strongest first, then the one seen last. */
        private val ORDER = compareBy<DomainMatch> { it.strength }.thenByDescending { it.seen }.thenBy { it.host }

        /**
         * What [hosts] stand for in the list as it is now, one for each family, strongest and newest first. [builtOn]: the list's own
         * date, because the phone's clock can be wrong. Null when one of them isn't listed any more: the app needs reading again.
         */
        fun matches(hosts: List<String>, builtOn: String = IndicatorDb.info().builtOn, lookUp: (String) -> DomainMatch? = IndicatorDb::domainMatch): List<AddressMatch>? {
            val found = hosts.map { lookUp(it) ?: return null }.sortedWith(ORDER).distinctBy { it.family.name }
            val built = builtOn.take(4).toIntOrNull()
            return found.map { m ->
                val year = m.seen.take(4).toIntOrNull()
                AddressMatch(m.host, m.family, m.strength, year, veryOld = year == null || built == null || built - year > OLD_YEARS, familiesInApp = found.size)
            }
        }
    }
}
