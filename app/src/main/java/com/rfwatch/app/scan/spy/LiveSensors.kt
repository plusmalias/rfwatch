package com.rfwatch.app.scan.spy

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.location.GnssStatus
import android.location.LocationManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import com.rfwatch.core.cs.spy.LiveSensorTracker
import com.rfwatch.core.cs.spy.LiveSensorsNow
import com.rfwatch.core.cs.spy.OwnUse
import com.rfwatch.core.cs.spy.SensorKind
import com.rfwatch.core.cs.spy.WhyNot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Whether the camera, microphone and GPS chip are in use right now. It only listens: it opens none of them and
 * asks for no permission. Android doesn't tell an app who is using them, so neither do we.
 *
 * While it is collected and something else has GPS on, Android's Privacy dashboard lists RF Watch as having
 * used location, so collect [inUseNow] only while its card is on screen. Monitoring uses location anyway.
 */
class LiveSensors(context: Context) {
    private val context = context.applicationContext

    fun inUseNow(): Flow<LiveSensorsNow> = watching(TICK_MS, everySatellite = true).distinctUntilChanged().conflate().flowOn(Dispatchers.Default)

    /**
     * For the diary, which listens for as long as monitoring runs: every answer, also when nothing changed, and none left out.
     * It asks far less often than the card does, because each time costs battery.
     */
    internal fun forDiary(): Flow<LiveSensorsNow> = watching(DIARY_TICK_MS, everySatellite = false).buffer(Channel.UNLIMITED).flowOn(Dispatchers.Default)

    private fun watching(tickMs: Long, everySatellite: Boolean): Flow<LiveSensorsNow> = callbackFlow {
        val thread = HandlerThread("rfwatch-live").apply { start() }
        val handler = Handler(thread.looper)
        val tracker = LiveSensorTracker(SystemClock.elapsedRealtime())
        fun look() { trySend(tracker.now(SystemClock.elapsedRealtime(), ownUse())) }
        fun tell() {
            look()
            // Whether it is for us, or for a call, can come a moment later than the sensor itself.
            if (tickMs > LOOK_AGAIN_MS) handler.postDelayed(::look, LOOK_AGAIN_MS)
        }

        val stopCamera = watchCamera(tracker, handler, ::tell)
        val stopMicrophone = watchMicrophone(tracker, handler, ::tell)
        // Our own use, a missed GPS stop and a permission given meanwhile come without a callback.
        launch {
            // Started and stopped in one place, so that closing the screen just as it starts can't leave it listening.
            var stopGps: (() -> Unit)? = null
            try {
                while (isActive) {
                    if (stopGps == null) stopGps = watchGps(tracker, handler, everySatellite, ::tell)
                    look()
                    delay(tickMs)
                }
            } finally {
                runCatching { stopGps?.invoke() }
            }
        }
        awaitClose {
            listOf(stopCamera, stopMicrophone).forEach { stop -> runCatching { stop?.invoke() } }
            thread.quitSafely()
        }
    }

    // Each returns how to stop watching, or null after telling the tracker why it can't watch.

    private fun watchCamera(tracker: LiveSensorTracker, handler: Handler, tell: () -> Unit): (() -> Unit)? = watch(tracker, SensorKind.CAMERA) {
        val cameras = context.getSystemService(CameraManager::class.java)
        if (cameras == null || cameras.cameraIdList.isEmpty()) return@watch null
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(cameraId: String) { tracker.camera(cameraId, inUse = true); tell() }
            override fun onCameraAvailable(cameraId: String) { tracker.camera(cameraId, inUse = false); tell() }
        }
        cameras.registerAvailabilityCallback(callback, handler)
        return@watch { cameras.unregisterAvailabilityCallback(callback) }
    }

    private fun watchMicrophone(tracker: LiveSensorTracker, handler: Handler, tell: () -> Unit): (() -> Unit)? = watch(tracker, SensorKind.MICROPHONE) {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) return@watch null
        fun count(all: List<AudioRecordingConfiguration>) {
            val muted = if (Build.VERSION.SDK_INT >= 29) all.count { it.isClientSilenced } else 0
            tracker.recordings(active = all.size - muted, muted = muted)
        }
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) { count(configs); tell() }
        }
        audio.registerAudioRecordingCallback(callback, handler)
        // It only reports changes. If asking fails, the tracker has heard nothing and says so.
        handler.post { runCatching { count(audio.activeRecordingConfigurations) }; tell() }
        return@watch { audio.unregisterAudioRecordingCallback(callback) }
    }

    @SuppressLint("MissingPermission") // checked first
    private fun watchGps(tracker: LiveSensorTracker, handler: Handler, everySatellite: Boolean, tell: () -> Unit): (() -> Unit)? {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            tracker.cantWatch(SensorKind.LOCATION, WhyNot.NEEDS_PERMISSION)
            return null
        }
        return watch(tracker, SensorKind.LOCATION) {
            val location = context.getSystemService(LocationManager::class.java)
            if (location == null || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS)) return@watch null
            val callback = object : GnssStatus.Callback() {
                override fun onStarted() { tracker.gpsSign(SystemClock.elapsedRealtime()); tell() }
                override fun onStopped() { tracker.gpsStopped(); tell() }
                override fun onSatelliteStatusChanged(status: GnssStatus) { tracker.gpsSign(SystemClock.elapsedRealtime()); if (everySatellite) tell() }
            }
            check(location.registerGnssStatusCallback(callback, handler))
            return@watch { location.unregisterGnssStatusCallback(callback) }
        }
    }

    /** [start] returns null when this phone doesn't have the sensor. */
    private fun watch(tracker: LiveSensorTracker, kind: SensorKind, start: () -> (() -> Unit)?): (() -> Unit)? {
        val stop = runCatching(start).getOrElse { tracker.cantWatch(kind, WhyNot.FAILED); return null }
        if (stop == null) tracker.cantWatch(kind, WhyNot.NOT_ON_THIS_PHONE) else tracker.canWatch(kind)
        return stop
    }

    /** Android lets an app ask whether it is itself using a sensor, from version 11. */
    private fun ownUse(): OwnUse {
        val ops = context.getSystemService(AppOpsManager::class.java)
        fun using(vararg names: String): Boolean? =
            if (Build.VERSION.SDK_INT < 30) null
            else runCatching { names.any { ops.isOpActive(it, Process.myUid(), context.packageName) } }.getOrNull()
        return OwnUse(
            camera = using(AppOpsManager.OPSTR_CAMERA),
            microphone = using(AppOpsManager.OPSTR_RECORD_AUDIO),
            location = using(AppOpsManager.OPSTR_MONITOR_LOCATION, AppOpsManager.OPSTR_MONITOR_HIGH_POWER_LOCATION),
        )
    }

    private companion object {
        const val TICK_MS = 2_000L
        const val DIARY_TICK_MS = 30_000L
        const val LOOK_AGAIN_MS = 3_000L
    }
}
