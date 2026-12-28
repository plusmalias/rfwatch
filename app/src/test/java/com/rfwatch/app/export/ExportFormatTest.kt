package com.rfwatch.app.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for the export encoders; inputs model hostile BLE names / SSIDs. */
class ExportFormatTest {

    @Test
    fun `xml escapes markup and both quote styles`() {
        assertEquals(
            "&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt; &amp; &quot;q&quot;",
            ExportFormat.xml("<script>alert('x')</script> & \"q\""),
        )
        assertEquals("", ExportFormat.xml(null))
        assertEquals("", ExportFormat.xml(""))
    }

    @Test
    fun `xml attribute breakout is neutralised`() {
        val out = ExportFormat.html("\" onmouseover=\"alert(1)")
        assertFalse(out.contains('"'))
        assertEquals("&quot; onmouseover=&quot;alert(1)", out)
    }

    @Test
    fun `xml replaces characters illegal in XML 1_0 but keeps tab newline and emoji`() {
        val out = ExportFormat.xml("a\u0000b\u0007c\td\ne\uFFFFf\uD83D\uDE00g")
        assertEquals("a\uFFFDb\uFFFDc\td\ne\uFFFDf\uD83D\uDE00g", out)
    }

    @Test
    fun `xml replaces unpaired surrogates`() {
        assertEquals("a\uFFFDb\uFFFD", ExportFormat.xml("a\uD800b\uDC00"))
    }

    @Test
    fun `bidi override characters are made visible in human readable outputs`() {
        val name = "invoice\u202Egpj.exe"
        assertEquals("invoice[U+202E]gpj.exe", ExportFormat.xml(name))
        assertEquals("\"invoice[U+202E]gpj.exe\"", ExportFormat.csv(name))
        // JSON keeps the data but escaped, so viewers don't reorder text.
        assertEquals("\"invoice\\u202egpj.exe\"", ExportFormat.jsonString(name))
    }

    @Test
    fun `csv quotes and doubles embedded quotes`() {
        assertEquals("\"Tracker \"\"Alpha\"\"\"", ExportFormat.csv("Tracker \"Alpha\""))
        assertEquals("\"\"", ExportFormat.csv(null))
        assertEquals("\"a,b\nc\"", ExportFormat.csv("a,b\nc"))
    }

    @Test
    fun `csv neutralises formula injection prefixes`() {
        for (payload in listOf(
            "=HYPERLINK(\"http://evil\",\"x\")",
            "+1+cmd|' /C calc'!A0",
            "-2+3",
            "@SUM(A1:A9)",
            "\t=1+1",
            "\r=1+1",
            "  =1+1",
            "\uFF1D1+1", // fullwidth equals
        )) {
            val field = ExportFormat.csv(payload)
            assertTrue("not guarded: $payload -> $field", field.startsWith("\"'"))
        }
        assertEquals("\"AirTag\"", ExportFormat.csv("AirTag"))
        assertEquals("\"a=b\"", ExportFormat.csv("a=b"))
    }

    @Test
    fun `jsonString escapes quotes backslashes and all control characters`() {
        assertEquals("null", ExportFormat.jsonString(null))
        assertEquals("\"a\\\"b\\\\c\\n\\r\\t\\b\\f\\u0000\\u001f\"", ExportFormat.jsonString("a\"b\\c\n\r\t\b\u000C\u0000\u001F"))
        assertEquals("\"\\u2028\\u2029\"", ExportFormat.jsonString("\u2028\u2029"))
        assertEquals("\"\uD83D\uDE00\"", ExportFormat.jsonString("\uD83D\uDE00"))
        assertEquals("\"\\ud800x\"", ExportFormat.jsonString("\uD800x"))
        assertEquals("\"</script>\"", ExportFormat.jsonString("</script>"))
    }

    @Test
    fun `jsonNumber maps non finite values to null`() {
        assertEquals("null", ExportFormat.jsonNumber(null))
        assertEquals("null", ExportFormat.jsonNumber(Double.NaN))
        assertEquals("null", ExportFormat.jsonNumber(Double.POSITIVE_INFINITY))
        assertEquals("-27.4705", ExportFormat.jsonNumber(-27.4705))
        assertEquals("42", ExportFormat.jsonNumber(42))
    }

    @Test
    fun `safeFileComponent blocks path traversal`() {
        assertEquals("______etc_pa", ExportFormat.safeFileComponent("../../etc/passwd", 12))
        assertEquals("AABBCC112233", ExportFormat.safeFileComponent("AABBCC112233", 12))
        assertEquals("device", ExportFormat.safeFileComponent("", 12))
        assertFalse(ExportFormat.safeFileComponent("a/b\\c..d").contains('/'))
    }
}
