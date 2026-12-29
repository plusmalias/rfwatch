package com.rfwatch.core.cs.spy

import com.rfwatch.core.cs.spy.SensorKind.*
import com.rfwatch.core.cs.spy.UseState.*
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Texts are written by hand from Android's print code, with made-up apps. None is copied from another project. */
class DumpParsersTest {
    private val zone = ZoneId.of("Australia/Perth")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-28T12:00:00")
    private fun String.dump() = trimIndent().lineSequence()
    private fun ops(text: String) = DumpParsers.appOps(text.dump(), now, zone)
    private fun <T> DumpResult<T>.value(): T = (reading as Reading.Read).value
    private fun DumpResult<*>.why() = (reading as Reading.NotRead).why

    // ---- appops history ----------------------------------------------------------------------

    @Test fun `history tree from Android 12 to 15`() {
        val r = ops("""
            Current AppOps Service state:

              Uid u0a245:
                state=cch
                  COARSE_LOCATION: mode=ignore
                Package com.example.recorder:
                  READ_CLIPBOARD (allow):
                    null=[
                      Access: [bg-s] 2026-12-28 11:55:49.998 (-4m10s2ms)
                    ]

            Discrete accesses: 
              Largest chain id: 12
              Uid: 10245
                Package: com.example.recorder
                  RECORD_AUDIO
                    Attribution: null
                      Access [bg-s] at 2026-12-28 03:12:00.000 for 60000 milliseconds 
                      Access [fgsvc-s] at 2026-12-28 04:01:00.000 for 180000 milliseconds 
                  CAMERA
                    Device: default:0
                      Attribution: selfie
                        Access [top-s] at 2026-12-27 19:44:00.000
              Uid: 10131
                Package: com.google.android.gms
                  FINE_LOCATION
                    Attribution: fused_location_provider
                      Access [fgsvc-tp] at 2026-12-21 04:02:00.000 attribution flags=9 with chainId=12
        """)
        assertNull(r.cutShort)
        val v = r.value()
        assertEquals(listOf(SensorUse("com.example.recorder", CLIPBOARD, now - 250_002, null, BACKGROUND)), v.latest)
        assertEquals(
            listOf(
                SensorUse("com.example.recorder", MICROPHONE, at("2026-12-28T03:12:00"), 60_000, BACKGROUND),
                SensorUse("com.example.recorder", MICROPHONE, at("2026-12-28T04:01:00"), 180_000, SERVICE),
                SensorUse("com.example.recorder", CAMERA, at("2026-12-27T19:44:00"), null, ON_SCREEN),
            ), v.history,
        )
        // The go-between's row isn't a use, but it still shows how far back the records go.
        assertEquals(at("2026-12-21T04:02:00"), v.historyFromMs)
    }

    @Test fun `history table from Android 16, and from 17 with its columns moved`() {
        val expected = listOf(SensorUse("com.example.recorder", MICROPHONE, at("2026-12-28T03:12:00"), 60_000, BACKGROUND))
        assertEquals(expected, ops("""
            AppOps Historical Service State:
            Discrete accesses: 
              Largest chain id: 12
            UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|UID_STATE|OP_FLAGS|ATTR_FLAGS|CHAIN_ID|ACCESS_TIME|DURATION
            10245|com.example.recorder|default:0|RECORD_AUDIO|null|bg|s|0|-1|2026-12-28 03:12:00.000|60000

        """).value().history)
        val seventeen = ops("""
            AppOps Historical Service State:

            History:  mode=HISTORICAL_MODE_ENABLED_ACTIVE
            SHORT_INTERVAL(Aggregation Bucket)=1 Minute, LONG_INTERVAL(Aggregation Bucket)=15 Minutes
            ------------Discrete App Ops-------------

            UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|ACCESS_TIME|ACCESS_COUNTS|REJECT_COUNTS|DURATION|UID_STATE|OP_FLAGS|ATTRIBUTION_CHAIN_ID|ATTRIBUTION_FLAGS
            10245|com.example.recorder|default:0|RECORD_AUDIO|null|2026-12-28 03:12:00.000|1|0|60000|bg|s|-1|0
            10245|com.example.recorder|default:0|CAMERA|null|2026-12-28 03:13:00.000|0|4|0|bg|s|-1|0
            10245|com.example.recorder|default:0|RUN_IN_BACKGROUND|null|2026-12-22 03:13:00.000|1|0|0|cch|s|-1|0
            10131|com.google.android.gms|default:0|FINE_LOCATION|flp|2026-12-28 04:02:00.000|3|0|0|fgsvc|tp|12|9
        """)
        assertEquals(expected, seventeen.value().history)
        assertEquals(at("2026-12-22T03:13:00"), seventeen.value().historyFromMs)
        assertNull(seventeen.value().latest) // not asked for, so "not included" rather than empty
        assertNull(seventeen.cutShort)
    }

    /** Taken from an Android 17 emulator (CE4A.260930.018) half an hour after it started. Nothing on it had used a sensor. */
    @Test fun `a real history from Android 17 with no sensor use in it`() {
        val text = javaClass.getResource("/spyware/appops_history_android17.txt")!!.readText()
        val r = DumpParsers.appOps(text.lineSequence(), at("2026-12-29T18:50:00"), zone)
        assertEquals(emptyList<SensorUse>(), r.value().history)
        assertEquals(at("2026-12-29T18:31:27.428"), r.value().historyFromMs)
        assertNull(r.cutShort)
    }

    @Test fun `ops that only newer Android records`() {
        val r = ops("""
            UID|PACKAGE_NAME|OP_NAME|ACCESS_TIME|DURATION|UID_STATE|OP_FLAGS|A_NEW_COLUMN
            10245|com.example.watcher|BIND_ACCESSIBILITY_SERVICE|2026-12-28 03:10:00.000|0|cch|s|x
            10245|com.example.watcher|ACCESS_NOTIFICATIONS|2026-12-28 03:11:00.000|0|cch|s|x
            10245|com.example.watcher|RECEIVE_SOUNDTRIGGER_AUDIO|2026-12-28 03:12:00.000|0|fg|s|x
        """).value().history!!
        assertEquals(listOf(ACCESSIBILITY to BACKGROUND, NOTIFICATIONS to BACKGROUND, MICROPHONE to UNKNOWN), r.map { it.what to it.state })
    }

    @Test fun `an attribution tag with the column separator in it doesn't shift the row`() {
        val h = ops("""
            UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|UID_STATE|OP_FLAGS|ATTR_FLAGS|CHAIN_ID|ACCESS_TIME|DURATION
            10245|com.example.odd|default:0|CAMERA|a|top|s|b|bg|s|0|-1|2026-12-28 03:12:00.000|60000
        """).value().history!!
        assertEquals(listOf(SensorUse("com.example.odd", CAMERA, at("2026-12-28T03:12:00"), 60_000, BACKGROUND)), h)
    }

    @Test fun `history cut off half way through a row keeps the rest and says so`() {
        val r = ops("""
            UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|UID_STATE|OP_FLAGS|ATTR_FLAGS|CHAIN_ID|ACCESS_TIME|DURATION
            10245|com.example.recorder|default:0|RECORD_AUDIO|null|bg|s|0|-1|2026-12-28 03:12:00.000|60000
            10245|com.example.recorder|default:0|CAMERA|nu
        """)
        assertEquals(1, r.value().history!!.size)
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, r.cutShort)
    }

    @Test fun `an empty history is only believed when its heading is there`() {
        val empty = ops("UID|PACKAGE_NAME|OP_NAME|ACCESS_TIME")
        assertEquals(emptyList(), empty.value().history)
        assertNull(empty.value().historyFromMs)
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("Discrete accesses:\n  Uid: 10245\n    Package: a.b\n      CAMERA").why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("Discrete accesses:\n  com.example.recorder used CAMERA at 3 pm").why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("UID|PACKAGE_NAME|OP_NAME|ACCESS_TIME\n1|a.b|26|1798427524118").why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("UID|PACKAGE_NAME|OP|WHEN\n1|a.b|CAMERA|1798427524118").why())
    }

    @Test fun `dates in the phone's own digits`() {
        assertEquals(at("2026-12-28T03:12:04") + 7, DumpParsers.stamp("٢٠٢٦-١٢-٢٨ ٠٣:١٢:٠٤.٠٠٧", zone))
        assertEquals(at("2026-12-28T03:12:04") + 7, DumpParsers.stamp("۲۰۲۶-۱۲-۲۸ ۰۳:۱۲:۰۴.۰۰۷", zone))
        assertNull(DumpParsers.stamp("2026-13-28 03:12:04.007", zone))
        assertNull(DumpParsers.stamp("yesterday", zone))
    }

    @Test fun `a date from another calendar is not taken for the future`() {
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("UID|PACKAGE_NAME|OP_NAME|ACCESS_TIME\n1|a.b|CAMERA|2569-12-28 03:12:00.000").why())
    }

    // ---- appops, last use --------------------------------------------------------------------

    @Test fun `last use on Android 10 and later, with tags, go-betweens, refusals and one still running`() {
        val r = ops("""
            AppOps Service state:
              Settings:
                top_state_settle_time=+5s0ms

              Uid u10a245:
                state=fgsvc
                  RECORD_AUDIO: mode=foreground
                Package com.example.recorder:
                  RECORD_AUDIO (allow / switch FINE_LOCATION=ignore): 
                    null=[
                      Access: [fgsvc-s] 2026-12-28 11:00:00.000 (-1h0m0s0ms) duration=+2m0s0ms
                      Access: [bg-tpd] 2026-12-27 12:00:00.000 (-1d0h0m0s0ms) proxy[uid=10099, pkg=com.example.speech, attributionTag=null]
                      Running start at: +5m0s0ms
                      startNesting=2
                    ]
                  CAMERA (ignore): 
                    null=[
                      Reject: [bg-s]2026-12-28 11:59:00.000 (-1m0s0ms)
                    ]
                Package com.example.speech:
                  RECORD_AUDIO (allow): 
                    listener=[
                      Access: [fgsvc-tp] 2026-12-27 12:00:00.000 (-1d0h0m0s0ms)
                    ]
                  READ_SMS (default): 
                  VIBRATE (allow): 
                    null=[
                      Access: [top-s] 2026-12-28 11:59:00.000 (-1m0s0ms)
                    ]
        """)
        assertNull(r.cutShort)
        assertEquals(
            listOf(
                SensorUse("com.example.recorder", MICROPHONE, now - 3_600_000, 120_000, SERVICE),
                SensorUse("com.example.recorder", MICROPHONE, now - 86_400_000, null, BACKGROUND),
                SensorUse("com.example.recorder", MICROPHONE, now - 300_000, null, UNKNOWN, running = true),
            ), r.value().latest,
        )
        assertNull(r.value().history)
    }

    @Test fun `last use on Android 9, where refusals look like uses`() {
        val r = ops("""
            Current AppOps Service state:
              Uid u0a99:
                state=cch  
                Package com.example.nine:
                  FINE_LOCATION (allow): 
                      Access: top   = 2026-12-28 11:00:00.000 (-1h0m0s0ms)
                              bg    = 2026-12-28 11:30:00.000 (-30m0s0ms)
                      Reject: pers  = 2026-12-28 11:40:00.000 (-20m0s0ms)
                              cch   = 2026-12-28 11:50:00.000 (-10m0s0ms)
                      duration=+3s0ms
                  READ_CALL_LOG (allow): 
                      Running start at: +1s0ms
        """)
        assertEquals(
            listOf(
                SensorUse("com.example.nine", LOCATION, now - 3_600_000, null, ON_SCREEN),
                SensorUse("com.example.nine", LOCATION, now - 1_800_000, 3_000, BACKGROUND),
                SensorUse("com.example.nine", CALL_LOG, now - 1_000, null, UNKNOWN, running = true),
            ), r.value().latest,
        )
    }

    @Test fun `last use on Android 8, all on one line`() {
        val r = ops("""
            Current AppOps Service state:
              Uid u0a77:
                  READ_CONTACTS: mode=0
                Package com.example.eight:
                  READ_CONTACTS: mode=0; time=+1d2h0m0s0ms ago; duration=+20ms
                  CAMERA: mode=1; rejectTime=+5m0s0ms ago
                  RECORD_AUDIO: mode=0; time=+4m0s0ms ago (running)
                  WAKE_LOCK: mode=0; time=+1ms ago
        """)
        assertEquals(
            listOf(
                SensorUse("com.example.eight", CONTACTS, now - 93_600_000, 20, UNKNOWN),
                SensorUse("com.example.eight", MICROPHONE, now - 240_000, null, UNKNOWN, running = true),
            ), r.value().latest,
        )
    }

    @Test fun `apps listed but no use understood means the layout changed`() {
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("AppOps Service state:\n  Uid u0a1:\n    Package a.b:\n      CAMERA (allow):\n        used an hour ago").why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("AppOps Service state:").why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("Unknown option: --include-discrete").why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, ops("").why())
    }

    // ---- Android's own refusals ----------------------------------------------------------------

    @Test fun `refusals, missing services and time limits are reasons, not results`() {
        val denied = DumpParsers.appOps("Permission Denial: can't dump AppOps from from pid=1, uid=10310 due to missing android.permission.PACKAGE_USAGE_STATS permission".dump(), now, zone)
        assertEquals(WhyNot.NEEDS_DEEP_SCAN, denied.why())
        assertTrue((denied.reading as Reading.NotRead).detail!!.contains("PACKAGE_USAGE_STATS"))
        assertEquals(WhyNot.NEEDS_DEEP_SCAN, DumpParsers.services("Permission Denial: can't dump ActivityManager".dump(), now).why())
        assertEquals(WhyNot.ANDROID_HIDES_IT, DumpParsers.screenCapture("Can't find service: media_projection".dump()).why())
        assertEquals(WhyNot.TIMED_OUT, DumpParsers.jobs("\n*** SERVICE 'jobscheduler' DUMP TIMEOUT (20000ms) EXPIRED ***\n".lineSequence()).why())
        assertEquals(WhyNot.FAILED, DumpParsers.alarms("Error dumping service info: (Broken pipe) alarm".dump()).why())
    }

    @Test fun `a time limit half way keeps what came through`() {
        val r = DumpParsers.services((SERVICES + "\n*** SERVICE 'activity' DUMP TIMEOUT (20000ms) EXPIRED ***").lineSequence(), now)
        assertEquals(WhyNot.TIMED_OUT, r.cutShort)
        assertEquals(3, r.value().size)
    }

    // ---- join ----------------------------------------------------------------------------------

    @Test fun `minute rows join up, but not across apps, kinds, states or gaps`() {
        val t = at("2026-12-28T03:00:00")
        fun u(min: Int, state: UseState = BACKGROUND, kind: SensorKind = LOCATION, pkg: String = "a.b", ms: Long? = null) = SensorUse(pkg, kind, t + min * 60_000L, ms, state)
        val joined = DumpParsers.join(listOf(u(2), u(0), u(1), u(1), u(5), u(1, ON_SCREEN), u(1, kind = CAMERA), u(1, pkg = "c.d"), u(10, ms = 60_000), u(11, ms = 60_000), u(13, ms = 60_000)))
        assertEquals(
            setOf(
                u(0, ms = 120_000), u(5), u(1, ON_SCREEN), u(1, kind = CAMERA), u(1, pkg = "c.d"), u(10, ms = 120_000), u(13, ms = 60_000),
            ), joined.toSet(),
        )
        assertEquals(joined.sortedByDescending { it.atMs }, joined)
    }

    @Test fun `the last use folds into the history row for the same minute`() {
        val t = at("2026-12-28T03:12:00")
        val joined = DumpParsers.join(listOf(SensorUse("a.b", MICROPHONE, t, 60_000, SERVICE), SensorUse("a.b", MICROPHONE, t + 34_120, 9_000, SERVICE)))
        assertEquals(listOf(SensorUse("a.b", MICROPHONE, t, 60_000, SERVICE)), joined)
        val live = SensorUse("a.b", MICROPHONE, t + 30_000, null, UNKNOWN, running = true)
        assertEquals(listOf(live, joined[0]), DumpParsers.join(joined + live + live))
    }

    // ---- Services --------------------------------------------------------------------------------

    @Test fun `services running now`() {
        val r = DumpParsers.services(SERVICES.lineSequence(), now)
        assertNull(r.cutShort)
        assertEquals(
            listOf(
                RunningService("com.example.recorder", "com.example.recorder.CaptureService", true, now - 11_524_010, setOf("microphone", "specialUse")),
                RunningService("com.example.fourteen", "org.other.Sync", true, now - 60_000, setOf("location")),
                RunningService("com.example.plain", "com.example.plain.Bound:one", false, now - 5_000, emptySet()),
            ), r.value(),
        )
    }

    @Test fun `services in the short layout, and none at all`() {
        val short = DumpParsers.services("""
            ACTIVITY MANAGER SERVICES (dumpsys activity services)
              User 0 active services:
              * ServiceRecord{3f2a1b7 u0 com.example.a/.S}
                app=ProcessRecord{9d0c2e1 12044:com.example.a/u0a245}
                created=-2m0s0ms started=true connections=0
        """.dump(), now)
        assertEquals(listOf(RunningService("com.example.a", "com.example.a.S", false, now - 120_000)), short.value())
        assertEquals(emptyList(), DumpParsers.services("ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)".lineSequence(), now).value())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, DumpParsers.services("ACTIVITY MANAGER SERVICES (dumpsys activity services)".dump(), now).why())
    }

    // ---- Jobs ------------------------------------------------------------------------------------

    @Test fun `scheduled jobs, and nothing after the list`() {
        val r = DumpParsers.jobs("""
            Settings:
              min_ready_non_active_jobs_count=5

            Registered 4 jobs:
              JOB #u0a245/11: 5b1c0aa com.example.recorder/.UploadJob
                u0a245 tag=*job*/com.example.recorder/.UploadJob
                Source: uid=u0a245 user=0 pkg=com.example.recorder
                JobInfo:
                  Service: com.example.recorder/.UploadJob
                  PERIODIC: interval=+15m0s0ms flex=+5m0s0ms
                  PERSISTED
                  Requires: charging=false batteryNotLow=false deviceIdle=false
                Ready: false (job=false user=true)
              JOB androidx.work.systemjobscheduler:u0a99/4: 77ad310 @androidx.work.systemjobscheduler@com.example.mail/androidx.work.impl.background.systemjob.SystemJobService
                Source: uid=u0a99 user=0 pkg=com.example.mail
                  Service: com.example.mail/androidx.work.impl.background.systemjob.SystemJobService
              JOB #1000/3: 1 android/com.android.server.content.SyncJobService
                Source: uid=u10a12 user=10 pkg=com.example.sync
                  Service: android/com.android.server.content.SyncJobService
              JOB #1000/4: 2 android/com.android.server.content.SyncJobService
                Source: uid=u10a12 user=10 pkg=com.example.sync
                  Service: android/com.android.server.content.SyncJobService

            ConnectivityController:
              Source: uid=u0a1 user=0 pkg=com.example.not.a.job
        """.dump())
        assertNull(r.cutShort)
        assertEquals(
            listOf(
                SelfWake("com.example.recorder", "Scheduled job: UploadJob", 900_000, null, survivesRestart = true),
                SelfWake("com.example.mail", "Scheduled job", null, null, survivesRestart = false),
                SelfWake("com.example.sync", "Scheduled job: SyncJobService", null, null, survivesRestart = false),
            ), r.value(),
        )
    }

    @Test fun `a job list that is short, empty or new`() {
        val short = DumpParsers.jobs("Registered 9 jobs:\n  JOB #u0a1/1: 1 a.b/.J\n    Source: uid=u0a1 user=0 pkg=a.b".lineSequence())
        assertEquals(1, short.value().size)
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, short.cutShort)
        assertEquals(emptyList(), DumpParsers.jobs("Registered 0 jobs:\n  None.".lineSequence()).value())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, DumpParsers.jobs("Registered 9 jobs:\n  Task a.b/.J".lineSequence()).why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, DumpParsers.jobs("Jobs: 9".lineSequence()).why())
    }

    // ---- Alarms ------------------------------------------------------------------------------------

    @Test fun `alarms that repeat, joined to how often they went off`() {
        val text = """
            RTC_WAKEUP #1: Alarm{8a7c1f type 0 origWhen 1798427524118 whenElapsed 99 com.example.recorder}
              tag=*walarm*:com.example.recorder/.PingReceiver
              type=RTC_WAKEUP origWhen=2026-12-28 12:01:00.000 window=0 repeatInterval=60000 count=0 flags=0x0
            ELAPSED #2: Alarm{8a7c20 type 3 when 5 com.example.clock}
              tag=*alarm*:TICK
              window=+1s repeatInterval=0 count=0 flags=0x0

            Top Alarms:
              +1m2s120ms running, 480 wakeups, 480 alarms: u0a245:com.example.recorder
                *walarm*:com.example.recorder/.PingReceiver

            Alarm Stats:
            u0a245:com.example.recorder +1m2s120ms running, 480 wakeups:
              +1m2s120ms 480 wakes 480 alarms, last -4m10s2ms:
                *walarm*:com.example.recorder/.PingReceiver
            *ACTIVE* u0a99:com.example.mail +4s2ms running, 3 wakeups:
              *ACTIVE* +4s2ms 3 wakes 9 alarms, last -1h0m2s1ms:
                *walarm*:com.example.mail.SYNC
            1000:android 0 running, 0 wakeups:
              0 0 wakes 2 alarms, last --:
                *alarm*:TIME_TICK

            Statistics: 1000:not.an.app +1s running, 9 wakeups:
        """
        val expected = listOf(
            SelfWake("com.example.recorder", "Alarm: PingReceiver", 60_000, 480, false),
            SelfWake("com.example.mail", "Alarm: SYNC", null, 9, false),
            SelfWake("android", "Alarm: TIME_TICK", null, 2, false),
        )
        assertEquals(DumpResult(Reading.Read(expected)), DumpParsers.alarms(text.dump()))
        // Android 8 to 11 indent the whole dump by two more.
        assertEquals(DumpResult(Reading.Read(expected)), DumpParsers.alarms(text.dump().map { "  $it".trimEnd() }))
    }

    @Test fun `alarms without their counts, and an unknown layout`() {
        val half = DumpParsers.alarms("RTC #1: Alarm{8a type 0 when 9 a.b}\n  tag=*alarm*:X\n  window=0 repeatInterval=5000 count=0".lineSequence())
        assertEquals(listOf(SelfWake("a.b", "Alarm: X", 5_000, null, false)), half.value())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, half.cutShort)
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, DumpParsers.alarms("Alarm Stats:\n  a.b woke 5 times".lineSequence()).why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, DumpParsers.alarms("Current Alarm Manager state:".lineSequence()).why())
    }

    // ---- Screen, camera and mic logs -----------------------------------------------------------------

    @Test fun `who is capturing the screen`() {
        fun screen(s: String) = DumpParsers.screenCapture(s.lineSequence())
        val top = "MEDIA PROJECTION MANAGER (dumpsys media_projection)\nMedia Projection: \n"
        assertEquals(listOf("com.example.cast"), screen(top + "(com.example.cast, uid=10245): TYPE_SCREEN_CAPTURE").value())
        assertEquals(listOf("com.example.cast"), screen(top + "Projection:\n    packageName: com.example.cast\n    uid: 10245\n    something new: 4").value())
        assertEquals(emptyList(), screen(top + "null").value())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, screen(top).why())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, screen(top + "Session{com.example.cast}").why())
    }

    @Test fun `camera log pairs each start with its stop`() {
        val r = DumpParsers.camera("""
            Active Camera Clients:
            []
            == Camera service events log (most recent at top): ==
              12-28 11:59:00 : CONNECT device 0 client for package com.example.recorder (PID 12044)
              12-27 19:44:31 : DISCONNECT device 1 client for package com.example.chat (PID 9001)
              12-27 19:44:02 : REJECT device 0 client for package com.example.chat (PID 9001), reason: (in use)
              12-27 19:44:01 : CONNECT device 1 client for package com.example.chat (PID 9001)
              12-27 19:00:00 : USER_SWITCH previous allowed user IDs: <None>, current allowed user IDs: 0
              ...

            Camera 0 information:
        """.dump(), now, zone).value()
        assertEquals(
            listOf(
                SensorUse("com.example.recorder", CAMERA, now - 60_000, null, UNKNOWN),
                SensorUse("com.example.chat", CAMERA, at("2026-12-27T19:44:01"), 30_000, UNKNOWN),
            ), r,
        )
        assertEquals(emptyList(), DumpParsers.camera("== Camera service events log (most recent at top): ==\n  [no events yet]".lineSequence(), now, zone).value())
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, DumpParsers.camera("Number of camera devices: 2".lineSequence(), now, zone).why())
    }

    @Test fun `a log from December read in January belongs to last year`() {
        val january = at("2027-01-01T00:10:00")
        val log = "Prior client events (most recent at top):\n  12-31 23:50:00 : CONNECT device 0 client for package a.b (PID 1)"
        assertEquals(january - 1_200_000, DumpParsers.camera(log.lineSequence(), january, zone).value().single().atMs)
    }

    @Test fun `mic log leaves out apps that only got silence`() {
        val r = DumpParsers.recordings("""
            Events log: recording activity received by AudioService
              12-28 03:12:04:118 rec start riid:215 uid:10245 session:801 src:MIC not silenced pack:com.example.recorder
              12-28 03:12:05:118 rec update riid:215 uid:10245 session:801 src:MIC not silenced pack:com.example.recorder
              12-28 03:13:04:118 rec stop riid:215 uid:10245 session:801 src:MIC not silenced pack:com.example.recorder
              12-28 03:40:10:551 rec start riid:223 uid:10099 session:809 src:VOICE_RECOGNITION silenced pack:com.example.notes
              12-28 03:50:00:000 rec start riid:-1 uid:10100 session:900 src:MIC pack:com.example.native
              12-28 03:50:01:000 rec stop riid:-1 uid:10100 session:900 src:MIC

            Events log: something else
              12-28 03:50:00:000 rec start riid:9 uid:1 session:1 src:MIC pack:com.example.no
        """.dump(), now, zone).value()
        assertEquals(
            listOf(
                SensorUse("com.example.native", MICROPHONE, at("2026-12-28T03:50:00"), 1_000, UNKNOWN),
                SensorUse("com.example.recorder", MICROPHONE, at("2026-12-28T03:12:04") + 118, 60_000, UNKNOWN),
            ), r,
        )
        assertEquals(WhyNot.FORMAT_NOT_RECOGNISED, DumpParsers.recordings("Audio routes".lineSequence(), now, zone).why())
    }

    @Test fun `Android's short durations`() {
        val d = DumpParsers::duration
        assertEquals(93_784_005L, d("+1d2h3m4s5ms"))
        assertEquals(-250_002L, d("-4m10s2ms"))
        assertEquals(0L, d("0"))
        assertEquals(5L, d("5ms"))
        listOf("--", "", "+", "5", "+5x", "soon", "99999999999999999999ms").forEach { assertNull(d(it), it) }
    }

    @Test fun `only what is needed is read, so a huge dump stops early`() {
        var read = 0
        val endless = generateSequence(0) { it + 1 }.map { i ->
            read++
            when (i) { 0 -> "Registered 1 jobs:"; 1 -> "  JOB #u0a1/1: 1 a.b/.J"; 2 -> "    Source: uid=u0a1 user=0 pkg=a.b"; else -> "Controllers:" }
        }
        assertEquals(1, DumpParsers.jobs(endless).value().size)
        assertTrue(read < 10)
    }

    // ---- Cut short, or written to mislead ------------------------------------------------------------

    @Test fun `a dump that breaks half way is never taken as whole`() {
        val start = "AppOps Service state:\n  Uid u0a1:\n    Package a.b:\n      READ_SMS (allow):\n        null=[\n          Access: [bg-s] 2026-12-28 11:00:00.000 (-1h0m0s0ms)\n        ]\n"
        // Binder.doDump, then dumpsys itself: old wording, new wording, and mid-line because errors have their own stream.
        for (end in listOf(
            "\nException occurred while dumping:\njava.util.ConcurrentModificationException\n\tat android.util.ArrayMap.x(ArrayMap.java:1)",
            "Security exception: no", "Error with service 'appops' while dumping: DEAD_OBJECT", "    Package com.exaError with service 'appops' while dumping: DEAD_OBJECT",
            "Error in poll while dumping service appops : Bad", "Failed to read while dumping service appops: Bad", "Error with poll while dumping service appops : Bad",
        )) {
            val r = DumpParsers.appOps((start + end).lineSequence(), now, zone)
            assertEquals(1, r.value().latest!!.size, end)
            assertEquals(WhyNot.FAILED, r.cutShort, end)
        }
        assertEquals(WhyNot.FAILED, DumpParsers.screenCapture("Media Projection: \n\nException occurred while dumping:\njava.lang.X".lineSequence()).why())
    }

    @Test fun `Android 17 writes the start and the end of one use as two rows, and only the second has the length`() {
        val h = ops("""
            UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|ACCESS_TIME|ACCESS_COUNTS|REJECT_COUNTS|DURATION|UID_STATE|OP_FLAGS|ATTRIBUTION_CHAIN_ID|ATTRIBUTION_FLAGS
            10245|com.example.recorder|default:0|RECORD_AUDIO|null|2026-12-28 03:12:07.250|0|0|10800500|bg|s|-1|0
            10245|com.example.recorder|default:0|RECORD_AUDIO|null|2026-12-28 03:12:07.250|1|0|0|bg|s|-1|0
            10245|com.example.recorder|default:0|CAMERA|null|2026-12-28 03:13:00.000|0|4|0|bg|s|-1|0
        """).value().history!!
        assertEquals(listOf(SensorUse("com.example.recorder", MICROPHONE, at("2026-12-28T03:12:07") + 250, 10_800_500, BACKGROUND)), DumpParsers.join(h))
    }

    @Test fun `a line break inside an attribution tag can't hide or move a use`() {
        val table = ops("UID|PACKAGE_NAME|DEVICE_ID|OP_NAME|ATTRIBUTION_TAG|UID_STATE|OP_FLAGS|ATTR_FLAGS|CHAIN_ID|ACCESS_TIME|DURATION\n" +
            "10245|com.example.odd|default:0|CAMERA|a\nb\n|bg|s|0|-1|2026-12-28 03:12:00.000|60000\n" +
            "10246|com.example.next|default:0|CAMERA|null|bg|s|0|-1|2026-12-28 03:13:00.000|60000")
        assertEquals(listOf("com.example.odd", "com.example.next"), table.value().history!!.map { it.packageName })
        assertNull(table.cutShort)
        val tree = ops("""
            Discrete accesses:
              Largest chain id: 12
              Uid: 10245
                Package: com.example.odd
                  RECORD_AUDIO
                    Attribution: x
            VIBRATE
            Package: com.example.honest
                      Access [bg-s] at 2026-12-28 03:12:00.000 for 60000 milliseconds 
                  CAMERA
                    Attribution: null
                      Access [bg-s] at 2026-12-28 03:14:00.000
        """)
        assertEquals(listOf("com.example.odd" to MICROPHONE, "com.example.odd" to CAMERA), tree.value().history!!.map { it.packageName to it.what })
        val latest = ops("""
            AppOps Service state:
              Uid u0a245:
                Package com.example.odd:
                  RECORD_AUDIO (allow): 
                    x
                Package com.example.honest:
            =[
                      Access: [bg-s] 2026-12-28 11:00:00.000 (-1h0m0s0ms)
                    ]
        """)
        assertEquals(listOf("com.example.odd"), latest.value().latest!!.map { it.packageName })
    }

    @Test fun `a use still going keeps how it was used, and a go-between is not named`() {
        val r = ops("""
            AppOps Service state:
              Uid u0a245:
                Package com.example.recorder:
                  RECORD_AUDIO (allow): 
                    null=[
                      Access: [top-s] 2026-12-27 12:00:00.000 (-1d0h0m0s0ms) duration=+2m0s0ms
                      Access: [bg-s] 2026-12-28 11:55:00.000 (-5m0s0ms) duration=+5m0s0ms
                      Running start at: +5m0s0ms
                    ]
                Package com.example.speech:
                  RECORD_AUDIO (allow): 
                    null=[
                      Access: [fgsvc-tp] 2026-12-28 11:55:00.000 (-5m0s0ms) duration=+5m0s0ms
                      Running start at: +5m0s0ms
                    ]
        """).value().latest!!
        assertEquals(
            listOf(
                SensorUse("com.example.recorder", MICROPHONE, now - 86_400_000, 120_000, ON_SCREEN),
                SensorUse("com.example.recorder", MICROPHONE, now - 300_000, 300_000, BACKGROUND, running = true),
            ), r,
        )
    }

    @Test fun `short uses with quiet minutes between them don't become one long one`() {
        val t = at("2026-12-28T03:00:00")
        val blips = (0..30 step 2).map { SensorUse("a.b", MICROPHONE, t + it * 60_000L, 60_000, BACKGROUND) }
        assertEquals(blips.asReversed(), DumpParsers.join(blips))
    }

    @Test fun `an app can't talk its own service off the list`() {
        val r = DumpParsers.services("""
            ACTIVITY MANAGER SERVICES (dumpsys activity services)
              User 0 active services:
              * ServiceRecord{3f u0 com.example.odd/com.example.odd. Capture c:com.example.odd}
                intent={act=x
                app=null
                isForeground=false foregroundId=0 types=0x00000000 foregroundNoti=null
                createTime=-1s0ms
              * ServiceRecord{4 u0 com.example.honest/.Sync}
             cmp=com.example.odd/. Capture}
                packageName=com.example.odd
                app=ProcessRecord{9d0c2e1 12044:com.example.odd/u0a245}
                isForeground=true foregroundId=77 types=0x00000080 foregroundNoti=null
                createTime=-3h0m0s0ms startingBgTimeout=--
        """.dump(), now).value()
        assertEquals(listOf(RunningService("com.example.odd", "com.example.odd. Capture", true, now - 10_800_000, setOf("microphone"))), r)
    }

    @Test fun `an alarm's name can't pass for another app's alarm`() {
        val r = DumpParsers.alarms("""
            RTC_WAKEUP #1: Alarm{8a7c1f type 0 origWhen 1798427524118 whenElapsed 99 com.example.odd}
              tag=*walarm*:Alarm{1 com.example.honest}
              type=RTC_WAKEUP origWhen=2026-12-28 12:01:00.000 window=0 repeatInterval=60000 count=0 flags=0x0

            Alarm Stats:
        """.dump()).value()
        assertEquals(listOf("com.example.odd" to 60_000L), r.map { it.packageName to it.everyMs })
    }

    private companion object {
        /** Android 14 prints types without 0x. The notification text is the app's own and tries to pass for another record. */
        val SERVICES = """
            ACTIVITY MANAGER SERVICES (dumpsys activity services)
              Last ANR service:
              ServiceRecord{1 u0 com.example.gone/.Old}
                packageName=com.example.gone
                app=ProcessRecord{9d0c2e1 1:com.example.gone/u0a1}
              User 0 active services:
              * ServiceRecord{3f2a1b7 u0 com.example.recorder/.CaptureService c:com.example.recorder}
                intent={cmp=com.example.recorder/.CaptureService}
                packageName=com.example.recorder
                app=ProcessRecord{9d0c2e1 12044:com.example.recorder/u0a245}
                a_new_key=1
                isForeground=true foregroundId=77 types=0x40000080 foregroundNoti=Notification(channel=x types=0x00000008 vis=PRIVATE)
                isForeground=false foregroundId=0 types=0x00000000 foregroundNoti=null
                createTime=-3h12m4s10ms startingBgTimeout=--
                createTime=-1s0ms startingBgTimeout=--
                Bindings:
                * IntentBindRecord{8a CREATE}:
                  intent={act=x}
              * ServiceRecord{4 u10 com.example.fourteen/org.other.Sync}
                app=ProcessRecord{9d 1:com.example.fourteen/u10a2}
                isForeground=true foregroundId=1 types=00000008 foregroundNoti=null
                createTime=-1m0s0ms startingBgTimeout=--
              * ServiceRecord{5 u0 com.example.waiting/.Later}
                app=null
                createTime=-1m0s0ms startingBgTimeout=--
              * ServiceRecord{6 u0 com.example.plain/.Bound:one}
                app=ProcessRecord{9d 1:com.example.plain/u0a3}
                createTime=-5s0ms startingBgTimeout=--

              Connection bindings to services:
              * ConnectionRecord{77 u0 CR com.example.plain/.Bound:@1}
                createTime=-9h0m0s0ms
        """.trimIndent()
    }
}
