package com.rfwatch.app.scan.spy

import com.rfwatch.core.cs.spy.DiaryFile
import com.rfwatch.core.cs.spy.LiveSensorsNow
import com.rfwatch.core.cs.spy.LiveUse
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SensorDiary
import com.rfwatch.core.cs.spy.SensorKind
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File
import java.util.concurrent.Executor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SensorDiaryKeeperTest {
    @get:Rule val folder = TemporaryFolder()
    private val parts by lazy { KeptParts(File(folder.root, "diary")) }
    private val t0 = 1_760_054_400_000L
    private var clock = t0
    private var steady = 1_000L

    private val phone = object : DiaryPhone {
        var listener: ((LiveSensorsNow) -> Unit)? = null
        var watches = 0
        var call = false
        var app: String? = null
        var broken = false
        override fun watch(on: (LiveSensorsNow) -> Unit): () -> Unit { if (broken) throw NoClassDefFoundError("gone"); watches++; listener = on; return { listener = null } }
        override fun screenOn() = false
        override fun inCall() = call
        override fun ownScreen(): Boolean { if (broken) throw NoClassDefFoundError("gone"); return false }
        override fun likelyApp(kind: SensorKind, screenOn: Boolean?) = app
    }
    private val atOnce = Executor { it.run() }

    private fun keeper(live: Executor = atOnce, slow: Executor = atOnce) =
        SensorDiaryKeeper(phone, parts.kept(::DiaryFile, DiaryFile::encode, DiaryFile::decode) { inMemory, saved -> inMemory.after(saved) }, live, slow, { clock }, { steady })
    private fun after(seconds: Int, mic: LiveUse = LiveUse.NOT_IN_USE, camera: LiveUse = LiveUse.NOT_IN_USE) {
        clock += seconds * 1000L
        steady += seconds * 1000L
        phone.listener?.invoke(LiveSensorsNow(Reading.Read(camera), Reading.Read(mic), Reading.Read(LiveUse.RF_WATCH)))
    }
    private fun SensorDiaryKeeper.diary(): SensorDiary = (runBlocking { read() } as Reading.Read).value

    @Test fun aRecordingIsKeptWithTheLikelyApp() {
        phone.app = "a.b"
        val k = keeper().apply { start() }
        after(0); after(30, mic = LiveUse.IN_USE); after(60)
        val saved = keeper().diary()
        assertEquals(k.diary().entries, saved.entries)
        val e = saved.entries.single()
        assertEquals(listOf(t0 + 30_000, t0 + 90_000, "a.b", false, false), listOf(e.startMs, e.endMs, e.likelyApp, e.duringCall, e.screenOn))
        assertNull(k.notSaved())
        assertFalse("MICROPHONE" in parts.path.readText(Charsets.ISO_8859_1))
    }

    @Test fun withoutOneSureAppNobodyIsNamed() {
        keeper().start()
        after(0); after(30, camera = LiveUse.IN_USE)
        assertNull(keeper().diary().entries.single().likelyApp)
    }

    @Test fun aLookupThatComesLateNamesNobody() {
        phone.app = "a.b"
        val waiting = ArrayDeque<Runnable>()
        val k = keeper(slow = { waiting.add(it) }).apply { start() }
        after(0); after(30, mic = LiveUse.IN_USE)
        steady += SensorDiaryKeeper.LATE_MS + 1
        while (waiting.isNotEmpty()) waiting.removeFirst().run()
        assertNull(k.diary().entries.single().likelyApp)
    }

    @Test fun aCallIsNotSpying() {
        phone.call = true
        val k = keeper().apply { start() }
        after(0); after(30, mic = LiveUse.IN_USE); after(300)
        assertTrue(k.diary().entries.single().duringCall)
    }

    @Test fun startingTwiceWatchesOnceAndStoppingStopsIt() {
        val k = keeper().apply { start(); start() }
        assertEquals(1, phone.watches)
        after(0); after(30, mic = LiveUse.IN_USE)
        val late = phone.listener!!
        k.stop(); k.stop()
        assertNull(phone.listener)
        phone.listener = late
        after(600)
        assertNull("a look that comes late changes nothing", k.diary().entries.single().endMs)
        assertEquals(listOf(t0..t0 + 30_000), k.diary().watched)
        k.start()
        after(10)
        assertEquals(2, k.diary().watched.size)
    }

    @Test fun ifAndroidEndsTheAppTheDiaryStillKnowsHowLongItWatched() {
        keeper().start()
        after(0)
        repeat(40) { after(30) }
        assertEquals("saved every quarter of an hour", listOf(t0..t0 + 900_000), keeper().diary().watched)
    }

    @Test fun aFullStorageKeepsGoingInMemoryAndSaysSo() {
        parts.full = true
        val k = keeper().apply { start() }
        after(0); after(30, mic = LiveUse.IN_USE); after(30)
        assertEquals(1, k.diary().entries.size)
        assertEquals(KeptFile.NOT_SAVED, k.notSaved()!!.detail)
        parts.full = false
        after(30, mic = LiveUse.IN_USE)
        assertNull(k.notSaved())
        assertEquals(2, keeper().diary().entries.size)
    }

    @Test fun aWipeWhileWorkingLeavesNothingBehindAndWatchesOn() {
        val waiting = ArrayDeque<Runnable>()
        fun runAll() { while (waiting.isNotEmpty()) waiting.removeFirst().run() }
        phone.app = "a.b"
        val k = keeper(live = { waiting += it }, slow = { waiting += it }).apply { start() }
        after(0); after(30, mic = LiveUse.IN_USE)
        waiting.removeFirst().run(); waiting.removeFirst().run() // what is left is the likely app
        assertTrue(k.wipe())
        runAll()
        assertFalse(parts.path.exists())
        after(30, mic = LiveUse.IN_USE)
        assertTrue(k.wipe())
        runAll()
        assertFalse("nor does a look that was still waiting", parts.path.exists())
        assertEquals(SensorDiary(emptyList()), k.diary())
        after(30, mic = LiveUse.IN_USE); runAll()
        assertEquals(clock, k.diary().entries.single().startMs)
        assertEquals(listOf(clock..clock), k.diary().watched)
    }

    @Test fun nothingIsSavedWithRememberingOff() {
        parts.remember = false
        val k = keeper().apply { start() }
        assertEquals(WhyNot.NEEDS_PERMISSION, (runBlocking { k.read() } as Reading.NotRead).why)
        after(0); after(30, mic = LiveUse.IN_USE); after(30)
        assertFalse(parts.path.exists())
        assertEquals(1, k.diary().entries.size)
        assertEquals(WhyNot.NEEDS_PERMISSION, k.notSaved()!!.why)
        parts.remember = true
        after(30, mic = LiveUse.IN_USE)
        assertEquals("what came before stays unwritten", listOf(clock), keeper().diary().entries.map { it.startMs })
    }

    @Test fun aDamagedDiaryIsNotCalledEmpty() {
        keeper().start()
        after(0)
        parts.path.writeBytes(byteArrayOf(1, 2, 3))
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, (runBlocking { keeper().read() } as Reading.NotRead).why)
    }

    @Test fun aFailureNeverReachesMonitoring() {
        phone.broken = true
        keeper().apply { start(); stop() }
        phone.broken = false
        val k = keeper(live = { throw OutOfMemoryError() }).apply { start() }
        after(0)
        phone.broken = true
        after(30)
        k.stop()
        assertEquals(SensorDiary(emptyList()), k.diary())
    }
}
