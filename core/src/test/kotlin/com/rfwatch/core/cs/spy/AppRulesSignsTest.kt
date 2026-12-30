package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Test keys, unblocked Accessibility, and apps left out of the ordinary list. */
class AppRulesSignsTest {
    @Test fun debugKeysAreKnownByTheirName() {
        fun isDebug(base64: String) = AppRules.isDebugKey(java.util.Base64.getDecoder().decode(base64))
        assertTrue(isDebug(DEBUG_KEY))
        assertTrue("written the other way round", isDebug("MIIBhjCCAS2gAwIBAgIIeMy4Au2qKaUwCgYIKoZIzj0EAwIwNzEWMBQGA1UEAxMNQW5kcm9pZCBEZWJ1ZzEQMA4GA1UEChMHQW5kcm9pZDELMAkGA1UEBhMCVVMwIBcNMjYxMjMwMTAyMTI4WhgPMjA1NDA1MTcxMDIxMjhaMDcxFjAUBgNVBAMTDUFuZHJvaWQgRGVidWcxEDAOBgNVBAoTB0FuZHJvaWQxCzAJBgNVBAYTAlVTMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEAF3gSmK2KHhwV8kr/6NlKGZp+ubrkhx3Uhmp6DAREb1yvoBbYoxG9CLTqcFgfeLe5QiXbVTZKuQyU6zmq8PSAqMhMB8wHQYDVR0OBBYEFPMMVCiCCC83B1fAXEqYQQd8KPouMAoGCCqGSM49BAMCA0cAMEQCIA27fy2YpIO9h1HyBgUvh4xImbKOkM50S+CvwTQ07EypAiBQR+1kUm4Hp1z4PXTbfBiqhF/TL9cQ7JOlhCU/1VwW1w=="))
        assertFalse("another organisation", isDebug("MIIBbjCCARWgAwIBAgIIaCAKK1OBbEswCgYIKoZIzj0EAwIwKzERMA8GA1UEChMIU29tZWJvZHkxFjAUBgNVBAMTDUFuZHJvaWQgRGVidWcwIBcNMjYxMjMwMTAyMTMwWhgPMjA1NDA1MTcxMDIxMzBaMCsxETAPBgNVBAoTCFNvbWVib2R5MRYwFAYDVQQDEw1BbmRyb2lkIERlYnVnMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE+fLwTYGmpJ8WdeKO7ttUbc77hfJLRdnmUhFzGuU1AwtQpFm4StOR9PKWdLLIxgInYdnklxnRCCIiTMjhkeE0AaMhMB8wHQYDVR0OBBYEFB5JSMUDRDM24rfZ+oSfsZ6X8tiwMAoGCCqGSM49BAMCA0cAMEQCICoetmrAa6wzWnXXCWUEPluP5ShoSkNIB/QVoQPl5V3+AiAj6shcB5Dvmt/k+PnRdkl9rtqv82NRD4kUGvThc6nvtA=="))
        assertFalse("another name", isDebug("MIIBaTCCAQ+gAwIBAgIIXnVYapPzKI8wCgYIKoZIzj0EAwIwKDEQMA4GA1UEChMHQW5kcm9pZDEUMBIGA1UEAxMLRXhhbXBsZSBMdGQwIBcNMjYxMjMwMTAyMTMzWhgPMjA1NDA1MTcxMDIxMzNaMCgxEDAOBgNVBAoTB0FuZHJvaWQxFDASBgNVBAMTC0V4YW1wbGUgTHRkMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEBP/u3LE9EXBrAwpcpnkZXXwiwlzOQjDKc4VC3DErE4zojOzNIZ0RvcQohcd7R1iZgcAkQFcnca6vba3L0A3bAqMhMB8wHQYDVR0OBBYEFAkjaQXMzHStg6tlQHsdJ903HrmDMAoGCCqGSM49BAMCA0gAMEUCIQDuXep5PK4rrj/m5coPoHXNWU/reAyaY5FHbsH6MLFuNgIgNHtCy4EKnZAak04v42Ds6TzDIWuV8AepGUoEmcfQIIA="))
        assertFalse(AppRules.isDebugKey(ByteArray(0)))
        assertFalse(AppRules.isDebugKey(ByteArray(300) { it.toByte() }))
    }

    @Test fun accessibilityCountsAsUnblockedOnlyWhereAndroidBlocksIt() {
        for (source in 0..4) assertEquals("$source", source >= 3, AppRules.accessibilityUnblocked(33, source, true))
        assertFalse("switched off", AppRules.accessibilityUnblocked(34, 3, false))
        assertFalse("Android 12 has no such block", AppRules.accessibilityUnblocked(32, 3, true))
    }

    @Test fun appsMissingFromTheOrdinaryList() {
        val app = UnlistedApp("com.x", isSystem = false, installed = false, archived = false, hasFile = false)
        fun kind(a: UnlistedApp) = AppRules.leftBehind(a, setOf("com.listed"), "com.own")
        assertEquals(LeftBehind.REMOVED, kind(app))
        assertEquals("no file, so it can't be more than its data", LeftBehind.REMOVED, kind(app.copy(installed = true)))
        assertEquals(LeftBehind.HIDDEN, kind(app.copy(installed = true, hasFile = true)))
        assertEquals("another user's or the work profile's", null, kind(app.copy(hasFile = true)))
        for (installed in listOf(true, false)) for (a in listOf(app.copy(isSystem = true), app.copy(archived = true), app.copy(packageName = "com.listed"), app.copy(packageName = "com.own")))
            assertEquals("$a", null, kind(a.copy(installed = installed)))
    }

    @Test fun ourOwnAppIsLeftOut() =
        assertEquals(listOf("android", "com.own.other"), AppRules.withoutOwn(listOf("android", "com.own", "com.own.other"), "com.own") { it })

    private companion object {
        /** A throwaway certificate made for this test. */
        const val DEBUG_KEY = "MIIBiDCCAS6gAwIBAgIJAMpLNIG9/3j1MAoGCCqGSM49BAMCMDcxCzAJBgNVBAYTAlVTMRAwDgYDVQQKEwdBbmRyb2lkMRYwFAYDVQQDEw1BbmRyb2lkIERlYnVnMCAXDTI2MTIzMDEwMjEyNVoYDzIwNTQwNTE3MTAyMTI1WjA3MQswCQYDVQQGEwJVUzEQMA4GA1UEChMHQW5kcm9pZDEWMBQGA1UEAxMNQW5kcm9pZCBEZWJ1ZzBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABCJ4a0jXdDl1SIV2qR+AFwxfwOfYfaF0+0dykAWWD1EYdhkS8ZBinlhDHcpo7IVHKgO5WwumPPccEGVb+tvUGyajITAfMB0GA1UdDgQWBBRAh7l8T1MLO5pDeiij/SGeI28+qTAKBggqhkjOPQQDAgNIADBFAiEA7JHLAYJa6AFJF/vY5Au+uk2esmc/gwha6jjcLrurPSwCIDjcRVSio5IeQEx7J9JdBuTpx73kjhEUU10QisxahLDx"
    }
}
