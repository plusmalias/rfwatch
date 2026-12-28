package com.rfwatch.app.export

import java.util.Locale

/**
 * Output encoders for the evidence exports. Pure Kotlin (no Android types) so they are unit-tested
 * on the JVM.
 *
 * Almost every string in an export is attacker-controlled: BLE advertised names, Wi-Fi SSIDs and
 * raw advertising payloads are chosen by whoever owns the nearby device — potentially the very
 * person the user is documenting. A name like `<script>…` or `=HYPERLINK(…)` must not execute
 * when the report is opened in a browser, a spreadsheet, or Google Earth, and must not break the
 * file so the evidence can't be read.
 */
internal object ExportFormat {

    /**
     * Unicode bidirectional controls. In a name they can visually reorder the surrounding text
     * (e.g. make "evil‮gpj.exe" read as "evilexe.jpg"), so human-readable outputs show them as
     * visible `[U+202E]` markers instead. The JSON backup keeps them (escaped) for fidelity.
     */
    private fun isBidiControl(c: Char) = c == '\u200E' || c == '\u200F' || c == '\u061C' ||
        c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    /**
     * Makes [s] safe as XML 1.0 / HTML text: drops characters XML forbids (C0 controls other than
     * tab/LF/CR, U+FFFE/U+FFFF, unpaired surrogates) by replacing them with U+FFFD, and shows bidi
     * controls as visible markers. Valid surrogate pairs (emoji etc.) are preserved.
     */
    private fun sanitizeText(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> {
                    sb.append(c).append(s[i + 1]); i += 2; continue
                }
                c.isSurrogate() -> sb.append('\uFFFD')
                c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
                c < '\u0020' || c == '\u007F' || c == '\uFFFE' || c == '\uFFFF' -> sb.append('\uFFFD')
                isBidiControl(c) -> sb.append("[U+").append("%04X".format(Locale.US, c.code)).append(']')
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /** Escapes for HTML/XML text *and* quoted attribute values (both quote styles). */
    fun xml(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        val clean = sanitizeText(s)
        val sb = StringBuilder(clean.length + 16)
        for (c in clean) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    /** HTML escaping is identical to [xml] (all outputs are UTF-8, text or double-quoted attributes). */
    fun html(s: String?): String = xml(s)

    /** Characters that make Excel / LibreOffice / Google Sheets treat a cell as a formula or DDE. */
    private val FORMULA_TRIGGERS = setOf('=', '+', '-', '@', '\t', '\r', '\n', '\uFF1D', '\uFF0B', '\uFF0D', '\uFF20')

    /**
     * One RFC 4180 CSV field, always quoted. Values whose first non-blank character could start a
     * formula are prefixed with `'` (OWASP CSV-injection guidance) so `=HYPERLINK("http://…")` or
     * `@SUM(…)` in a device name is shown as text, not evaluated. Only use for text fields; numeric
     * columns are written unquoted by the caller.
     */
    fun csv(s: String?): String {
        if (s.isNullOrEmpty()) return "\"\""
        val clean = sanitizeText(s)
        val first = clean.firstOrNull { it != ' ' }
        val guarded = if (first != null && first in FORMULA_TRIGGERS) "'$clean" else clean
        return "\"" + guarded.replace("\"", "\"\"") + "\""
    }

    /** A JSON string literal (or `null`), valid per RFC 8259 for any input, losslessly. */
    fun jsonString(s: String?): String {
        if (s == null) return "null"
        val sb = StringBuilder(s.length + 2).append('"')
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch == '\b' -> sb.append("\\b")
                ch == '\u000C' -> sb.append("\\f")
                ch.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> {
                    sb.append(ch).append(s[i + 1]); i += 2; continue
                }
                // Lone surrogates can't be encoded as UTF-8; escape them so the file stays valid.
                ch.isSurrogate() || ch.code < 0x20 || ch == '\u007F' || ch == '\u2028' || ch == '\u2029' || isBidiControl(ch) ->
                    sb.append("\\u").append("%04x".format(Locale.US, ch.code))
                else -> sb.append(ch)
            }
            i++
        }
        return sb.append('"').toString()
    }

    /** A JSON number, or `null` for null / NaN / ±Infinity (which JSON cannot represent). */
    fun jsonNumber(n: Number?): String = when (n) {
        null -> "null"
        is Double -> if (n.isFinite()) n.toString() else "null"
        is Float -> if (n.isFinite()) n.toString() else "null"
        else -> n.toString()
    }

    /** Characters allowed in export file names; everything else (/, .., :, spaces …) becomes `_`. */
    fun safeFileComponent(s: String, maxLen: Int = 24): String =
        s.map { if (it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_') it else '_' }
            .joinToString("")
            .take(maxLen)
            .ifEmpty { "device" }
}
