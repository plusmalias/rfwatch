package com.rfwatch.app.scan

import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApkHasherTest {

    @Test fun knownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ApkHasher.sha256(ByteArrayInputStream("abc".toByteArray())),
        )
    }

    @Test fun streamsMultipleChunks() {
        val big = ByteArray(200_000) { (it % 251).toByte() }
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(big)
        assertEquals(ApkHasher.toHex(expected), ApkHasher.sha256(ByteArrayInputStream(big)))
    }

    @Test fun fileHashCachedAndSizeCapped() {
        val f = File.createTempFile("apk", ".apk").apply { deleteOnExit(); writeText("abc") }
        val h = ApkHasher(maxBytes = 10)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", h.sha256(f.path))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", h.sha256(f.path))
        f.writeText("this is longer than ten bytes")
        assertNull(h.sha256(f.path))
        assertNull(h.sha256(null))
        assertNull(h.sha256("/nonexistent/base.apk"))
    }

    @Test fun upperHex() {
        assertEquals("00FF7F", ApkHasher.toHex(byteArrayOf(0, -1, 127), upper = true))
    }

    @Test fun cellSentinels() {
        assertNull(CellValues.intAsLong(Int.MAX_VALUE)) // was mis-widened to 2147483647L before
        assertEquals(12345L, CellValues.intAsLong(12345))
        assertNull(CellValues.long(Long.MAX_VALUE))
        assertEquals(CellValues.UNKNOWN_DBM, CellValues.dbm(Int.MAX_VALUE))
        assertEquals(-95, CellValues.dbm(-95))
    }
}
