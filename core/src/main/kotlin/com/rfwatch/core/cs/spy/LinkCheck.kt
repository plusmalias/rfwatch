package com.rfwatch.core.cs.spy

import java.net.IDN
import java.text.Normalizer

enum class LinkVerdict { KNOWN, CAREFUL, NOT_LISTED }

enum class LinkTrick { ONCE_LISTED, IMITATES, LOOKALIKE_LETTERS, NAME_BEFORE_AT, IP_ADDRESS, HOME_NETWORK, SHORTENER, LOGGER, APP_FILE }

data class LinkWarning(val trick: LinkTrick, val text: String)

/**
 * One address found in the text. [host] is how it reads, [ascii] is what the phone would really look up; they
 * differ when the name uses letters from another alphabet. There is no "good" result on purpose.
 */
data class LinkResult(
    val host: String,
    val ascii: String,
    val verdict: LinkVerdict,
    val family: FamilyInfo? = null,
    val warnings: List<LinkWarning> = emptyList(),
) {
    val heading: String get() = when (verdict) {
        LinkVerdict.KNOWN -> if (family?.category?.honest == true) "On our list" else "Don't open this link"
        LinkVerdict.CAREFUL -> "Be careful with this link"
        LinkVerdict.NOT_LISTED -> LinkCheck.NOT_LISTED
    }

    /** Plain sentences to show under [heading], most important first. */
    val lines: List<String> get() = buildList {
        family?.let { add(LinkCheck.about(it)) }
        warnings.forEach { add(it.text) }
        when (verdict) {
            LinkVerdict.KNOWN -> Unit
            LinkVerdict.CAREFUL -> if (warnings.none { it.trick == LinkTrick.ONCE_LISTED }) add("${LinkCheck.NOT_LISTED}. ${LinkCheck.NOT_OK}")
            LinkVerdict.NOT_LISTED -> add(LinkCheck.NOT_OK)
        }
    }
}

/** [cutShort]: the text was too long to read to the end, so there may be more links in it. */
data class LinkReport(val links: List<LinkResult>, val cutShort: Boolean = false)

/**
 * Reads the web addresses in any pasted text and says what is known about each, without opening anything.
 *
 * Most targeted spyware arrives as a link in a message, so the tricks that matter are the ones that hide where a link
 * goes. The words only say what can be seen in the address itself.
 */
object LinkCheck {
    const val NOT_LISTED = "Not on our list"
    const val NOT_OK = "That doesn't make it OK."
    const val NOTHING_FOUND = "No web address found in that text."
    const val CUT_SHORT = "That text is very long. Only the first part was checked."

    const val MAX_TEXT = 20_000
    const val MAX_LINKS = 200

    /**
     * [known] looks a host up in the bundled list, parent domains included. If the list couldn't be loaded, don't call
     * this: "not on our list" would be untrue. Anything [known] throws comes straight back out for the same reason.
     * [once] is for addresses that were used by something harmful but may have a new owner by now: a warning, never a
     * finding.
     */
    fun check(text: String, known: (String) -> FamilyInfo?, once: (String) -> FamilyInfo? = { null }): LinkReport {
        val source = undoDisguise(text.take(MAX_TEXT))
        val found = LinkedHashMap<String, LinkResult>()
        var cut = text.length > MAX_TEXT
        for (a in addresses(source)) {
            val ascii = a.ip ?: toAscii(a.host) ?: continue
            val family = if (a.ip == null) known(ascii) else null
            val old = if (a.ip == null && family == null) once(ascii) else null
            val warnings = listOfNotNull(old?.let(::onceListed)) + if (a.ip != null) ipWarnings(a) else hostWarnings(a, ascii)
            val shown = a.ip ?: toUnicode(ascii)
            // An ordinary email address or a stray "word.word" only matters when there is something to say about it.
            if (a.doubtful && family == null && warnings.isEmpty() || a.listOnly && family == null && old == null) continue
            val before = found[ascii]
            if (before == null && found.size >= MAX_LINKS) { cut = true; break }
            val all = (before?.warnings.orEmpty() + warnings).distinct()
            val verdict = if (family != null) LinkVerdict.KNOWN else if (all.isNotEmpty()) LinkVerdict.CAREFUL else LinkVerdict.NOT_LISTED
            found[ascii] = LinkResult(shown, ascii, verdict, family, all)
        }
        // Worst first: something made to spy before an app that is sold openly.
        return LinkReport(found.values.sortedWith(compareBy({ it.verdict }, { it.family?.category?.honest == true })), cut)
    }

    internal fun about(f: FamilyInfo): String = when {
        f.category.honest -> "This address belongs to ${f.name}, ${kind(f)}."
        else -> "This address has been used by ${f.name}, ${kind(f)}."
    }

    private fun kind(f: FamilyInfo) = when {
        f.category.honest -> "an app some people use to watch someone else's phone"
        f.category in SPYWARE -> "known spyware"
        else -> "a known harmful app"
    }

    private fun onceListed(f: FamilyInfo) = LinkWarning(
        LinkTrick.ONCE_LISTED,
        "This address was once used by ${f.name}, ${kind(f)}. Addresses change hands, so it may belong to someone else now.",
    )

    private val SPYWARE = setOf(ThreatCategory.STALKERWARE, ThreatCategory.MERCENARY, ThreatCategory.STATE, ThreatCategory.RAT)

    // ---- Finding the addresses -----------------------------------------------------------------

    /**
     * [bait] is whatever stood before an @. [doubtful]: may just be ordinary writing, so stay quiet unless it matters.
     * [listOnly]: more likely a file name than an address, so only the list has a say and not how it is spelt.
     */
    private class Address(
        val host: String, val ip: String? = null, val bait: String? = null, val path: String = "", val doubtful: Boolean = false, val listOnly: Boolean = false,
    )

    /** Everything up to the last @ is thrown away by browsers, whatever it says, so that part is read first. */
    private val SCHEME = Regex("(?i)(?:https?|ftp|wss?|intent):[/\\\\]+((?:[^/\\\\?#\\s\"<>]*@)?(?:\\[[0-9a-f:.%]+\\](?::\\d+)?|[^/\\\\?#\\s\"<>()\\[\\]{}|,;@]+))([^\\s\"<>]*)")
    private val BREAKS = Regex("[\\s<>\"|,;()\\[\\]{}«»“”‘’]+")
    private const val EDGES = ".,;:!?'\"*_~`-…()[]{}<>|“”‘’"

    private fun addresses(text: String): Sequence<Address> = sequence {
        val inside = StringBuilder()
        for (m in SCHEME.findAll(text)) {
            fromLink(m.groupValues[1], m.groupValues[2])?.let { yield(it); translated(it.host)?.let { t -> yield(t) } }
            inside.append(plain(m.groupValues[2])).append(' ')
        }
        val alone = text.trim().none { it.isWhitespace() }
        for (word in SCHEME.replace(text, " ").split(BREAKS)) if (word.length in 4..2000) fromWord(word, alone)?.let {
            yield(it); translated(it.host)?.let { t -> yield(t) }
            inside.append(plain(it.path)).append(' ')
        }
        // Redirect links carry the real address inside them: site.com/go?to=https%3A%2F%2Fevil.com, google.com/amp/s/evil.com
        for (m in SCHEME.findAll(inside)) fromLink(m.groupValues[1], m.groupValues[2])?.let { yield(it) }
        for (piece in inside.split(PIECES)) if (isHost(piece)) yield(Address(piece, listOnly = true))
    }

    private val PIECES = Regex("[/\\\\?&=#;:,|!+@\\s\"'<>()\\[\\]{}]+")

    /** Undoes %-codes, which can be put on top of each other: %253A is %3A is a colon. */
    private fun plain(path: String): String {
        var p = path
        repeat(4) { if ('%' !in p) return p; p = percentDecoded(p) }
        return p
    }

    /** Google shows other people's pages under its own name: evil--news-com.translate.goog is evil-news.com. */
    private fun translated(host: String): Address? {
        if (!host.endsWith(".translate.goog", ignoreCase = true) && !host.endsWith(".cdn.ampproject.org", ignoreCase = true)) return null
        val real = host.substringBefore('.').replace("--", " ").replace('-', '.').replace(' ', '-')
        return if (isHost(real)) Address(real) else null
    }

    private fun fromLink(authority: String, path: String): Address? {
        val at = authority.lastIndexOf('@')
        val bait = if (at >= 0) authority.substring(0, at) else null
        var h = authority.substring(at + 1)
        if (h.startsWith("[")) {
            val v6 = h.substring(1).substringBefore(']')
            return if (IPV6.matches(v6) && v6.count { it == ':' } >= 2) Address(v6, "[" + v6.lowercase() + "]", bait, path) else null
        }
        h = readable(percentDecoded(h)).replace(PORT, "").trim { it in EDGES }
        ipv4(h, loose = true)?.let { return Address(it, it, bait, path) }
        return if (isHost(h, link = true)) Address(h, null, bait, path) else null
    }

    private fun fromWord(word: String, alone: Boolean): Address? {
        val w = word.trimStart('/', '\\').trim { it in EDGES }
        val end = w.indexOfAny(charArrayOf('/', '\\', '?', '#')).let { if (it < 0) w.length else it }
        val authority = w.substring(0, end); val path = w.substring(end)
        val at = authority.lastIndexOf('@')
        var h = authority.substring(at + 1)
        val port = PORT.containsMatchIn(h)
        h = h.replace(PORT, "").substringAfterLast(':').trim { it in EDGES }
        val link = path.isNotEmpty() || port || h.startsWith("www.", ignoreCase = true)
        val bait = if (at > 0 && link) authority.substring(0, at) else null
        val email = at >= 0 && !link
        ipv4(h, loose = false)?.let { return Address(it, it, bait, path) }
        if (!isHost(h)) return null
        val tld = h.substringAfterLast('.')
        val real = tld.length == 2 && tld.all { it in 'a'..'z' || it in 'A'..'Z' } || tld.lowercase() in ENDINGS || tld.startsWith("xn--", ignoreCase = true)
        if (!real && !link) return Address(h, listOnly = true)
        // "See you at 5.It was fun" is a missing space, not a web address. Someone who pastes "evil.it" alone does mean one.
        val slip = !alone && !link && h.count { it == '.' } == 1 && (tld.lowercase() in WORD_ENDINGS || tld[0].isUpperCase() && h[h.length - tld.length - 2].isLowerCase())
        val appName = !link && h.startsWith("com.") && h.count { it == '.' } >= 2 // com.example.app is an app's internal name
        return Address(h, null, bait, path, doubtful = email || slip || appName)
    }

    private val PORT = Regex(":\\d*$")
    private val IPV6 = Regex("[0-9A-Fa-f:.]{2,45}(?:%[\\w.-]+)?")

    /** Browsers open names that tidy rules refuse, such as a-.evil.com, so in a [link] those count too. */
    private fun isHost(h: String, link: Boolean = false): Boolean {
        if (h.length !in 4..253) return false
        val labels = h.split('.')
        return labels.size >= 2 && labels.all { l -> l.length in 1..63 && (link || l.first() != '-' && l.last() != '-') && l.all { it.isLetterOrDigit() || it == '-' || it == '_' || it.category in MARKS || it.category == CharCategory.OTHER_SYMBOL || it.isSurrogate() } } &&
            labels.last().let { it.length >= 2 && !it.all(Char::isDigit) }
    }

    private val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK)

    /** Browsers also accept an address written as one number, in hex or in octal, so [loose] reads those the same way. */
    private fun ipv4(h: String, loose: Boolean): String? {
        val parts = h.split('.')
        if (parts.size > 4 || parts.any { it.isEmpty() || it.length > 12 } || !loose && parts.size != 4) return null
        val n = parts.map { p ->
            when {
                !loose -> if (p.length <= 3 && p.all { it in '0'..'9' }) p.toLong() else return null
                p.startsWith("0x", ignoreCase = true) -> (if (p.length == 2) "0" else p.substring(2)).toLongOrNull(16) ?: return null
                p.length > 1 && p[0] == '0' -> p.toLongOrNull(8) ?: return null
                else -> if (p.all { it in '0'..'9' }) p.toLong() else return null
            }
        }
        if (n.dropLast(1).any { it !in 0..255 } || n.last() !in 0 until (1L shl (8 * (5 - n.size)))) return null
        var v = n.last()
        n.dropLast(1).forEachIndexed { i, x -> v = v or (x shl (8 * (3 - i))) }
        return (3 downTo 0).joinToString(".") { ((v shr (8 * it)) and 255).toString() }
    }

    private val INVISIBLE = Regex("[\\u00AD\\u034F\\u061C\\u180E\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFE00-\\uFE0F\\uFEFF]")
    private val DISGUISES = listOf(
        INVISIBLE to "",
        Regex("[\\u3002\\uFF0E\\uFF61]") to ".",
        Regex("[\\[({]\\s?:\\s?//\\s?[\\])}]") to "://",
        Regex("[\\[({]\\s?:\\s?[\\])}]") to ":",
        Regex("[\\[({]\\s?/\\s?[\\])}]") to "/",
        Regex("(?i) ?[\\[({]\\s?(?:\\.|dot)\\s?[\\])}] ?") to ".",
        Regex("(?i) ?[\\[({]\\s?(?:@|at)\\s?[\\])}] ?") to "@",
        Regex("\\[\\.(?=[\\p{L}\\p{N}])") to ".",
        Regex("(?<=[\\p{L}\\p{N}])\\.\\](?=[\\p{L}\\p{N}])") to ".",
        Regex("(?i)(?<![\\p{L}\\p{N}])h(?:xx|\\*\\*|__|xt|tx)p(s?)(?=\\s?:)") to "http$1",
        Regex("(?i)(?<=http|https)\\s?:\\s?//\\s?(?=[\\p{L}\\p{N}\\[])") to "://",
    )

    /** Undoes the ways people write a bad link so nobody taps it, and drops characters that can't be seen. */
    private fun undoDisguise(text: String): String =
        DISGUISES.fold(Normalizer.normalize(text, Normalizer.Form.NFKC)) { t, (find, put) -> find.replace(t, put) }

    /** The same for a name that was %-coded, which can hide such characters from [undoDisguise]. */
    private fun readable(host: String): String =
        if (host.all { it.code < 128 }) host else INVISIBLE.replace(Normalizer.normalize(host, Normalizer.Form.NFKC), "").replace('\u3002', '.')

    private fun percentDecoded(s: String): String {
        if ('%' !in s) return s
        val bytes = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val hex = if (s[i] == '%' && i + 2 < s.length && s[i + 1] != '-' && s[i + 1] != '+') s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (hex != null) { bytes.write(hex); i += 3 } else {
                val end = if (s[i].isHighSurrogate() && i + 1 < s.length) i + 2 else i + 1
                bytes.write(s.substring(i, end).toByteArray(Charsets.UTF_8)); i = end
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    private fun toAscii(h: String): String? {
        if (h.all { it.code < 128 }) return h.lowercase()
        return try { IDN.toASCII(h, IDN.ALLOW_UNASSIGNED).lowercase() } catch (e: IllegalArgumentException) { h.lowercase() }
    }

    private fun toUnicode(ascii: String): String = if ("xn--" in ascii) IDN.toUnicode(ascii, IDN.ALLOW_UNASSIGNED) else ascii

    // ---- What an address gives away about itself -----------------------------------------------

    private fun ipWarnings(a: Address): List<LinkWarning> = buildList {
        baitWarning(a, a.ip!!)?.let { add(it) }
        val o = a.ip.split('.').mapNotNull { it.toIntOrNull() }
        val home = if (o.size == 4) o[0] == 10 || o[0] == 127 || o[0] == 192 && o[1] == 168 || o[0] == 172 && o[1] in 16..31 || o[0] == 169 && o[1] == 254
        else a.ip == "[::1]" || Regex("^\\[(?:f[cd]|fe[89ab])").containsMatchIn(a.ip)
        add(if (home) LinkWarning(LinkTrick.HOME_NETWORK, "This is a device on your own network, such as the modem's settings page. A message from someone else has no reason to send you there.")
        else LinkWarning(LinkTrick.IP_ADDRESS, "It goes to a bare number instead of a name. Real companies almost never send links like that."))
        appFile(a)?.let { add(it) }
    }

    private fun hostWarnings(a: Address, ascii: String): List<LinkWarning> = buildList {
        val shown = toUnicode(ascii)
        baitWarning(a, shown)?.let { add(it) }
        val brand = imitated(shown)
        if (brand != null) add(LinkWarning(LinkTrick.IMITATES, brand))
        if (looksLikeOurLetters(shown)) add(LinkWarning(LinkTrick.LOOKALIKE_LETTERS, "Some letters come from another alphabet and only look like ours. The real name is $ascii."))
        val site = site(ascii)
        if (site in LOGGERS) add(LinkWarning(LinkTrick.LOGGER, "This service records who opens the link, including roughly where they are."))
        else if (site in SHORTENERS) add(LinkWarning(LinkTrick.SHORTENER, "This is a short link. It hides where it really goes."))
        appFile(a)?.let { add(it) }
    }

    private fun baitWarning(a: Address, goesTo: String): LinkWarning? = a.bait?.let { b ->
        val name = b.substringBefore(':').takeIf { '.' in it && it.length <= 80 }
        LinkWarning(LinkTrick.NAME_BEFORE_AT, (if (name != null) "\"$name\" is only there to fool you. " else "It has extra text before an @ sign. ") + "The link really goes to $goesTo.")
    }

    private fun appFile(a: Address): LinkWarning? =
        if (Regex("(?i)\\.(?:apk|apks|xapk|apkm)$").containsMatchIn(plain(a.path.substringBefore('?').substringBefore('#')).trimEnd { it in EDGES }))
            LinkWarning(LinkTrick.APP_FILE, "It downloads an app from outside an app store. That is how most spyware gets onto phones.") else null

    /** Letters that look like ours but aren't. Plain Russian or Greek names, and accents on our own letters, are fine. */
    private fun looksLikeOurLetters(host: String): Boolean {
        val latinEnding = host.substringAfterLast('.').all { it.code < 128 }
        return host.split('.').any { label ->
            val letters = label.filter { it.isLetter() }
            val alike = letters.filter { it in ALIKE && !latin(it) }
            alike.isNotEmpty() && (letters.any(::latin) || latinEnding && alike.length == letters.length)
        }
    }

    private fun latin(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.LATIN

    private class Brand(val name: String, val words: List<String>, val own: Set<String>, val everyCountry: Boolean = false, val common: Boolean = false)

    /** Returns the sentence to show when [host] borrows a well-known name, else null. */
    private fun imitated(host: String): String? {
        val site = site(host); val plain = host.map { ALIKE[it] ?: it.toString() }.joinToString("").let(::noAccents)
        if (site.endsWith(".gov.au") || site in OTHERS || BRANDS.any { it.owns(site) }) return null
        if (host != plain) BRANDS.firstOrNull { it.owns(site(plain)) }?.let { return "It is written to look like ${it.name}." }
        val labels = plain.split('.')
        val names = labels.dropLast(if (site(plain).count { it == '.' } == 2) 2 else 1)
        val tokens = names.flatMap { it.split('-', '_') }.filter { it.isNotEmpty() }
        fun lure(word: String) = tokens.any { it == "au" || it == "australia" } || labels.flatMap { it.split('-', '_') }.any { t -> t != word && LURES.any { it == t || it.length >= 5 && it in t || t.length > 6 && it.length > 2 && t.endsWith(it) } }
        for (b in BRANDS) {
            b.own.firstOrNull { (plain.startsWith("$it.") || plain.startsWith("$it-") || ".$it." in plain || ".$it-" in plain) && !"${site(plain)}.".startsWith("$it.") }?.let { d ->
                return "It has \"$d\" in it to look like ${b.name}, but it really goes to $site."
            }
            for (w in b.words) {
                val spelt = names.any { it.replace("-", "") == w } || tokens.any { it == w || it.trimEnd { c -> c.isDigit() } == w || it.startsWith(w) && it.removePrefix(w) in LURES || it.endsWith(w) && it.removeSuffix(w) in LURES } ||
                    !b.common && w.length >= 7 && names.any { w in it.replace("-", "") }
                if (spelt) {
                    if (host != plain) return "It is written to look like ${b.name}."
                    if (!b.common || lure(w)) return "It uses the name ${b.name}, but it isn't one of the ${b.name} addresses we know."
                    continue
                }
                val c = fold(w)
                // Three letters are too few to say that another three-letter name copies them.
                if (tokens.any { fold(it) == c } && (w.length > 3 || lure(w)) || !b.common && w.length >= 7 && names.any { c in fold(it.replace("-", "")) }) return "It is written to look like ${b.name}."
                if (!b.common && w.length >= 6 && (names + tokens).any { it !in NOT_TYPOS && nearly(it, w) }) return "It is spelt almost like ${b.name}."
            }
        }
        return if (GOV.containsMatchIn(plain)) "It has \"gov.au\" in it to look like an Australian government site, but it isn't one." else null
    }

    private val GOV = Regex("(?:^|[.-])gov[.-]au(?:[.-]|$)")

    private fun Brand.owns(site: String): Boolean = site in own ||
        everyCountry && site.substringBefore('.') == words[0] && Regex("(?:com|(?:com?\\.)?[a-z]{2})").matches(site.substringAfter('.'))

    /** The part someone has to register: evil.com, evil.com.au. A short rule is enough here, because it only decides wording. */
    private fun site(host: String): String {
        val l = host.split('.')
        return l.takeLast(if (l.size > 2 && l.last().length == 2 && l[l.size - 2] in SECOND_LEVEL) 3 else 2).joinToString(".")
    }

    /** Swaps people don't notice: 0 for o, 1 or I for l, rn for m. */
    private fun fold(s: String): String = s.replace("rn", "m").replace("vv", "w").map { SWAPS[it] ?: it }.joinToString("")

    private fun noAccents(s: String): String = if (s.all { it.code < 128 }) s else Normalizer.normalize(s, Normalizer.Form.NFD).filterNot { it.category in MARKS }

    /** One slip from [word]: two letters swapped, one doubled, or for longer names one changed, added or missing. */
    private fun nearly(s: String, word: String): Boolean {
        if (s == word || kotlin.math.abs(s.length - word.length) > 1) return false
        val i = s.commonPrefixWith(word).length
        val a = s.substring(i); val b = word.substring(i)
        if (a.length == b.length && a.length >= 2 && a[0] == b[1] && a[1] == b[0] && a.substring(2) == b.substring(2)) return true
        if (a.length == b.length + 1 && a.substring(1) == b && i > 0 && a[0] == s[i - 1]) return true
        if (word.length < 7) return false
        return when (a.length - b.length) { 0 -> a.substring(1) == b.substring(1); 1 -> a.substring(1) == b; else -> a == b.substring(1) }
    }

    private val SWAPS = mapOf('0' to 'o', '1' to 'i', 'l' to 'i', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't', '8' to 'b')

    /** Letters from other alphabets that pass for ours at a glance (Cyrillic, Greek, Armenian and odd Latin ones). */
    private val ALIKE: Map<Char, String> = buildMap {
        fun put(theirs: String, ours: String) = theirs.forEachIndexed { i, c -> put(c, ours[i].toString()) }
        put("авеԁһіјкӏмнорԛсѕтухԝүғгьёӓӧїӱҽқҫ", "abedhijklmhopqcstyxwyfrbeaoiyekc")
        put("αβγεηικνορτυχωϲ", "abyenikvoptuxwc")
        put("օոսցհզ", "onughq")
        put("ıɑɡłøđħſɩʋ", "iaglodhsiv")
        put("ᴀʙᴄᴅᴇɢʜɪᴊᴋʟᴍɴᴏᴘʀꜱᴛᴜᴠᴡʏᴢ", "abcdeghijklmnoprstuvwyz")
        put("ƀƅɓƈɗƒɠɦɨƙŋɲƞʂŧƫʈʉɣƶʐ", "bbbcdfghiknnnstttuyzz")
        put('æ', "ae"); put('œ', "oe")
    }

    private fun brand(name: String, words: String, own: String, everyCountry: Boolean = false, common: Boolean = false) = Brand(name, words.split(' '), own.split(' ').toSet(), everyCountry, common)

    /** [Brand.common]: the name is also an everyday word, so it needs a second sign such as "login" beside it. */
    private val BRANDS = listOf(
        brand("WhatsApp", "whatsapp", "whatsapp.com whatsapp.net wa.me"),
        brand("Signal", "signal", "signal.org signal.me signal.group signal.art signal.link", common = true),
        brand("Telegram", "telegram", "telegram.org telegram.me telegram.dog t.me telegra.ph"),
        brand("Facebook", "facebook", "facebook.com facebook.net fb.com fb.me fb.watch fbcdn.net facebookmail.com messenger.com m.me meta.com"),
        brand("Messenger", "messenger", "messenger.com m.me", common = true),
        brand("Instagram", "instagram", "instagram.com cdninstagram.com ig.me instagr.am"),
        brand("Google", "google playstore gmail", "google.com google.org goo.gl g.co googleapis.com googleusercontent.com gstatic.com googlemail.com gmail.com googleblog.com withgoogle.com googlevideo.com googletagmanager.com google-analytics.com googlesyndication.com googleadservices.com googlesource.com google.dev", everyCountry = true),
        brand("YouTube", "youtube", "youtube.com youtu.be youtube-nocookie.com youtubekids.com ytimg.com"),
        brand("Microsoft", "microsoft", "microsoft.com microsoftstore.com microsoftonline.com microsoft365.com office.com office365.com live.com outlook.com onedrive.com sharepoint.com windows.com windowsupdate.com azure.com msn.com aka.ms"),
        brand("Outlook", "outlook", "outlook.com outlook.live.com", common = true),
        brand("Apple", "apple icloud", "apple.com icloud.com me.com apple.co apple.news cdn-apple.com mzstatic.com", common = true),
        brand("Samsung", "samsung", "samsung.com samsungapps.com samsungcloud.com samsungknox.com samsungusers.com"),
        brand("PayPal", "paypal", "paypal.com paypal.me paypalobjects.com", everyCountry = true),
        brand("Amazon", "amazon", "amazon.com amazonaws.com amzn.to amzn.com media-amazon.com ssl-images-amazon.com amazon-adsystem.com", everyCountry = true, common = true),
        brand("eBay", "ebay", "ebay.com ebaystatic.com ebayimg.com", everyCountry = true),
        brand("Netflix", "netflix", "netflix.com nflxvideo.net nflximg.net nflxext.com"),
        brand("TikTok", "tiktok", "tiktok.com tiktokv.com tiktokcdn.com"),
        brand("Snapchat", "snapchat", "snapchat.com snap.com"),
        brand("LinkedIn", "linkedin", "linkedin.com lnkd.in licdn.com"),
        brand("Discord", "discord", "discord.com discord.gg discordapp.com discordapp.net discord.gift discord.new"),
        brand("Viber", "viber", "viber.com vb.me"),
        brand("Zoom", "zoom", "zoom.us zoom.com", common = true),
        brand("Binance", "binance", "binance.com binance.us"),
        brand("Coinbase", "coinbase", "coinbase.com"),
        brand("DHL", "dhl", "dhl.com dhl.de", everyCountry = true, common = true),
        brand("FedEx", "fedex", "fedex.com"),
        brand("Australia Post", "auspost", "auspost.com.au"),
        brand("myGov", "mygov", "my.gov.au"),
        brand("Centrelink", "centrelink", "servicesaustralia.gov.au"),
        brand("Medicare", "medicare", "servicesaustralia.gov.au", common = true),
        brand("the Tax Office", "ato", "ato.gov.au", common = true),
        brand("CommBank", "commbank", "commbank.com.au commbank.com"),
        brand("NetBank", "netbank", "commbank.com.au", common = true),
        brand("NAB", "nab", "nab.com.au", common = true),
        brand("ANZ", "anz", "anz.com anz.com.au anz.co.nz", common = true),
        brand("Westpac", "westpac", "westpac.com.au westpac.co.nz westpacgroup.com.au westpaciq.com.au"),
        brand("Telstra", "telstra", "telstra.com telstra.com.au telstrahealth.com telstrasuper.com.au telstrawholesale.com.au"),
        brand("Optus", "optus", "optus.com.au optusnet.com.au"),
        brand("Linkt", "linkt", "linkt.com.au"),
    )

    private val LURES = ("login logon signin secure security verify verification account update upgrade support help service services confirm unlock recover alert refund payment pay billing invoice " +
        "delivery parcel track tracking download install app apps apk android id web mobile online plus pro premium mod beta plugin encryption bank banking wallet gift prize bonus reward").split(' ').toSet()

    /** Real words and names one letter away from a brand. */
    private val NOT_TYPOS = setOf("samsun", "telegraf", "telegrams", "messengers", "goggle", "goggles", "outlooks", "discords", "microsofts", "finance", "combank", "telstar", "discard")

    /** Real sites whose own name is a brand's too: newspapers, other governments, shops. */
    private val OTHERS = "telegram.com thetelegram.com mygov.scot mygov.in mygov.be appie.nl westpack.com".split(' ').toSet()

    private val SECOND_LEVEL = setOf("com", "co", "net", "org", "gov", "edu", "ac", "or", "ne", "go", "gob", "gouv", "id", "asn", "mil", "nom", "web", "in")

    private val SHORTENERS = ("bit.ly tinyurl.com t.co goo.gl ow.ly is.gd v.gd buff.ly rebrand.ly cutt.ly shorturl.at rb.gy tiny.cc t.ly s.id lnkd.in dlvr.it bl.ink adf.ly clck.ru vk.cc qr.ae trib.al amzn.to " +
        "snip.ly soo.gd u.to x.gd tny.im lc.cx urlz.fr t2m.io kutt.it da.gd short.gy tinu.be shorte.st ouo.io aka.ms hubs.ly smarturl.it qrco.de surl.li goo.su bit.do tiny.one shorturl.asia page.link app.link onelink.me").split(' ').toSet()

    private val LOGGERS = "grabify.link iplogger.org iplogger.com iplogger.ru iplogger.info iplis.ru 2no.co yip.su maper.info ezstat.ru blasze.com blasze.tk".split(' ').toSet()

    /** Endings that count as a web address even without http or a path. Two-letter country endings always do. */
    private val ENDINGS = ("com net org info biz name pro mobi app dev xyz top site online icu shop store club website space fun live life vip link click buzz cfd sbs lol monster digital work works one art asia bond quest " +
        "cloud tech fit rest uno host mom lat wiki ink help homes surf blog xin world skin pics ltd news page best network beauty yoga baby autos win games tokyo group services boats bar wang download bid yachts makeup " +
        "design luxe love hair fyi casa center vin red press fan fans cam bet run rent mba kim guru email cool cab zone today team srl social sale ninja finance fashion bio wtf gdn company college chat beer army agency tools " +
        "systems support pub plus pink photos photo pet ovh onl men media market land house green gratis direct day date dad city cash business watch wales video travel trade tel studio software solutions school rocks rip " +
        "report ren place photography money marketing management london loan loans limo legal lab international institute how global gives gifts gift gallery foundation food family exchange events earth contact consulting " +
        "codes claims cards capital boutique boo black blue bike auction academy cyou edu gov int mil bank insure tax care health clinic doctor law lawyer computer technology wed vote radio security " +
        "protection study training education university science review reviews party faith cricket accountant racing stream webcam actor country voto motorcycles cymru search rehab supplies fishing qpon gay " +
        "рф рус укр бел срб мкд 中国 中國 公司 网络 香港 台灣 한국 भारत").split(' ').toSet()

    /** Country endings that are also everyday words. */
    private val WORD_ENDINGS = "it is in so to me my no be at as am us do by la de pm ma pa hi ok id".split(' ').toSet()
}
