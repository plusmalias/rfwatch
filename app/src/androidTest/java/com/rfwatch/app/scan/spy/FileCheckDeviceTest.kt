package com.rfwatch.app.scan.spy

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rfwatch.core.cs.spy.ApkFile
import com.rfwatch.core.cs.spy.ApkHasher
import com.rfwatch.core.cs.spy.IconState
import com.rfwatch.core.cs.spy.PowerState
import com.rfwatch.core.cs.spy.Reading
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Checks this app's own installed file, so the right answers are known without any sample. */
@RunWith(AndroidJUnit4::class)
class FileCheckDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun check(file: File) = runBlocking { FileCheck(context).check(Uri.fromFile(file)) }
    private fun leftovers() = File(context.cacheDir, "spy_file_check").exists()

    @Test fun readsThisAppsOwnFile() {
        val own = File(context.packageCodePath)
        val a = (check(own) as Reading.Read).value
        assertEquals(context.packageName, a.packageName)
        assertEquals(context.applicationInfo.loadLabel(context.packageManager).toString(), a.label)
        assertEquals(1, a.certSha256.size)
        assertEquals(64, a.certSha256.first().length)
        assertEquals(40, a.certSha1.first().length)
        assertEquals(IconState.VISIBLE, a.icon)
        assertTrue(a.requested.isNotEmpty())
        assertTrue(a.granted.isEmpty())
        assertTrue(a.powers.values.none { it == PowerState.ON })
        assertEquals(own.inputStream().use { ApkHasher.hash(it) }, (a.hashes as Reading.Read).value)
        assertFalse(leftovers())
    }

    @Test fun saysWhyItCannotReadOtherFiles() {
        val file = File(context.cacheDir, "not_an_app.bin")
        try {
            file.writeText("")
            assertEquals(ApkFile.EMPTY, check(file))
            file.writeText("hello")
            assertEquals(ApkFile.NOT_AN_APP, check(file))
            ZipOutputStream(file.outputStream()).use { it.putNextEntry(ZipEntry("base.apk")); it.write(1); it.closeEntry() }
            assertEquals(ApkFile.IN_PIECES, check(file))
        } finally {
            file.delete()
        }
        assertTrue(check(file) is Reading.NotRead)
        assertFalse(leftovers())
    }
}
