package org.choirmulticam.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.util.Log
import androidx.camera.video.VideoRecordEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.choirmulticam.MainActivity
import org.choirmulticam.core.Clock
import org.choirmulticam.core.Ids
import org.choirmulticam.session.SessionLog
import org.choirmulticam.session.TakeClock
import org.choirmulticam.session.TakeFacts
import org.choirmulticam.session.TakeMetadata
import java.time.LocalDateTime

/**
 * Foreground service that owns the camera and the recording.
 *
 * Being a [LifecycleService] is the point: CameraX binds to *this* lifecycle,
 * which stays STARTED while the activity is stopped, so the take keeps running
 * with the screen off (Phase 1 exit criterion).
 */
class RecordingService : LifecycleService() {

    private lateinit var cameraRecorder: CameraRecorder
    private lateinit var powerManager: PowerManager
    private var ticker: Job? = null

    private var sessionId: String = ""
    private var positionLabel: String = "centre-wide"
    private var takeId: String = ""
    private var startNanos: Long = 0L
    private var startEpochMs: Long = 0L
    private val issues = mutableListOf<String>()

    private var diag: SessionLog = SessionLog.noop()
    private val stall = VideoStallDetector(stallAfterMs = STALL_AFTER_MS)
    private var lastInteractive: Boolean? = null
    private var lastBytes: Long = 0L
    private var lastBytesLoggedAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        cameraRecorder = CameraRecorder(this, this)
        powerManager = getSystemService(PowerManager::class.java)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Every startForegroundService() call must be answered with startForeground().
        startForegroundCompat(notificationFor(Recorder.state.value.phase))

        when (intent?.action) {
            ACTION_ARM -> arm(intent)
            ACTION_START -> beginRecording()
            ACTION_STOP -> endRecording()
            ACTION_RELEASE -> release()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ticker?.cancel()
        diag.log("SERVICE destroyed")
        diag.close()
        cameraRecorder.unbind()
        super.onDestroy()
    }

    // ---- commands ---------------------------------------------------------

    private fun arm(intent: Intent) {
        sessionId = intent.getStringExtra(EXTRA_SESSION_ID)
            ?: Ids.newSessionId(LocalDateTime.now())
        positionLabel = intent.getStringExtra(EXTRA_POSITION_LABEL) ?: positionLabel
        takeId = Ids.newTakeId()
        issues.clear()
        stall.reset()
        lastBytes = 0L
        lastBytesLoggedAtMs = 0L

        diag.close()
        diag = SessionLog.open(contentResolver, sessionId, deviceDir)
        diag.log(
            "ARM manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} sdk=${Build.VERSION.SDK_INT} " +
                "session=$sessionId deviceId=${deviceId()} deviceDir=$deviceDir",
        )

        // Storage pre-flight: 1080p30 is ~4.5 GB/hour.
        val free = freeBytes()
        diag.log("free-storage=${free / 1_048_576}MB")
        if (free < MIN_FREE_BYTES) {
            val message = "not enough free space: ${free / 1_048_576} MB (need ${MIN_FREE_BYTES / 1_048_576} MB)"
            diag.log("ARM refused: $message")
            Recorder.update {
                it.copy(phase = Phase.ERROR, sessionId = sessionId, error = message, issues = emptyList())
            }
            notifyState()
            return
        }
        if (free < WARN_FREE_BYTES) {
            issues += "low-storage:${free / 1_048_576}MB"
        }

        Recorder.update {
            it.copy(
                phase = Phase.PREPARING,
                sessionId = sessionId,
                takeId = takeId,
                positionLabel = positionLabel,
                elapsedMs = 0,
                videoUri = null,
                sidecarUri = null,
                issues = issues.toList(),
                error = null,
            )
        }
        notifyState()

        lifecycleScope.launch {
            try {
                val preview = cameraRecorder.bind()
                Recorder.update { it.copy(preview = preview) }
                cameraRecorder.observeCameraState { state -> diag.log("cameraState=$state") }
                cameraRecorder.setUiSurfaceProvider(Recorder.uiSurfaceProvider)
                lastInteractive = powerManager.isInteractive
                diag.log("camera bound interactive=$lastInteractive uiSurface=${Recorder.uiSurfaceProvider != null}")
                startHousekeeping()

                // Let AE/AWB settle before freezing white balance.
                delay(ARM_SETTLE_MS)
                cameraRecorder.lockWhiteBalance()
                diag.log("awbLocked=${cameraRecorder.wbLocked}")
                Recorder.update { it.copy(phase = Phase.ARMED) }
            } catch (t: Throwable) {
                Log.e(TAG, "Arming failed", t)
                diag.log("arm failed: $t")
                Recorder.update { it.copy(phase = Phase.ERROR, error = t.message ?: t.toString()) }
            }
            notifyState()
        }
    }

    private fun freeBytes(): Long = runCatching {
        StatFs(filesDir.absolutePath).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    private fun beginRecording() {
        if (Recorder.state.value.phase != Phase.ARMED) {
            Log.w(TAG, "START ignored in phase ${Recorder.state.value.phase}")
            return
        }
        val options = MediaStoreSink.videoOutputOptions(contentResolver, sessionId, deviceDir)
        Recorder.update { it.copy(phase = Phase.RECORDING, elapsedMs = 0, error = null) }
        notifyState()
        diag.log("START videoOnly=true")
        lifecycleScope.launch {
            try {
                cameraRecorder.startVideoOnly(options) { event -> onVideoEvent(event) }
                // The preview edge is gone from the session now; tell the UI.
                Recorder.update { it.copy(preview = null) }
                // In Phase 2 the host plays marker A here, synchronised across
                // phones; for the single-phone milestone a local chirp already
                // gives Phase 3 something to detect.
                ChirpPlayer.play(this@RecordingService)
                diag.log("record start requested, chirp played")
            } catch (t: Throwable) {
                Log.e(TAG, "Start failed", t)
                diag.log("start failed: $t")
                Recorder.update { it.copy(phase = Phase.ERROR, error = t.message ?: t.toString()) }
                notifyState()
            }
        }
    }

    private fun endRecording() {
        if (Recorder.state.value.phase != Phase.RECORDING) return
        diag.log("STOP requested")
        Recorder.update { it.copy(phase = Phase.FINALIZING) }
        notifyState()
        cameraRecorder.stop()
    }

    private fun release() {
        ticker?.cancel()
        diag.log("RELEASE")
        diag.close()
        cameraRecorder.unbind()
        Recorder.reset()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---- recording events -------------------------------------------------

    private fun onVideoEvent(event: VideoRecordEvent) {
        when (event) {
            is VideoRecordEvent.Start -> {
                startNanos = Clock.elapsedRealtimeNanos()
                startEpochMs = Clock.epochMs()
                Recorder.update { it.copy(phase = Phase.RECORDING, elapsedMs = 0) }
                diag.log("record-start recordedDurationNanos=${event.recordingStats.recordedDurationNanos}")
                notifyState()
            }

            is VideoRecordEvent.Status -> {
                val stats = event.recordingStats
                lastBytes = stats.numBytesRecorded
                Recorder.update { it.copy(elapsedMs = stats.recordedDurationNanos / 1_000_000) }
            }

            is VideoRecordEvent.Finalize -> finalizeTake(event)

            else -> Unit
        }
    }

    private fun finalizeTake(event: VideoRecordEvent.Finalize) {
        ticker?.cancel()
        val stopNanos = Clock.elapsedRealtimeNanos()
        diag.log("FINALIZE error=${event.error} bytes=$lastBytes stalled=${stall.isStalled}")
        if (event.hasError()) {
            issues += "finalize-error-${event.error}"
            Log.w(TAG, "Finalize error ${event.error}", event.cause)
        }

        val videoUri = event.outputResults.outputUri
        val facts = TakeFacts(
            sessionId = sessionId,
            takeId = takeId,
            deviceId = deviceId(),
            deviceLabel = deviceLabel,
            role = "host",
            file = "clip.mp4",
            positionLabel = positionLabel,
            config = CaptureConfig(),
            rotation = cameraRecorder.targetRotationDegrees(),
            clock = TakeClock(
                elapsedRealtimeNanosAtStart = startNanos,
                elapsedRealtimeNanosAtStop = stopNanos,
                estHostEpochMsAtStart = startEpochMs,
            ),
            exposureLocked = false,
            wbLocked = cameraRecorder.wbLocked,
            issues = issues.toList(),
        )

        val sidecarUri = runCatching {
            MediaStoreSink.writeSidecar(
                resolver = contentResolver,
                sessionId = sessionId,
                deviceDir = deviceDir,
                json = TakeMetadata.toJson(facts).toString(2),
            )
        }.onFailure { Log.e(TAG, "Could not write take.json", it) }.getOrNull()

        Recorder.update {
            it.copy(
                phase = if (event.hasError()) Phase.ERROR else Phase.SAVED,
                videoUri = videoUri.toString(),
                sidecarUri = sidecarUri?.toString(),
                issues = issues.toList(),
                error = if (event.hasError()) "Finalize error ${event.error}" else null,
            )
        }
        notifyState()
        diag.log("saved video=$videoUri sidecar=$sidecarUri issues=${issues.toList()}")
        diag.close()
    }

    /**
     * Runs from ARM until the take is finalized. It is the only place that
     * watches the display state, so screen-off handling works in every phase
     * (armed, recording, even during the finalize wait).
     */
    private fun startHousekeeping() {
        ticker?.cancel()
        ticker = lifecycleScope.launch {
            while (isActive) {
                delay(TICK_MS)
                val nowMs = Clock.elapsedRealtimeNanos() / 1_000_000

                val interactive = powerManager.isInteractive
                if (interactive != lastInteractive) {
                    lastInteractive = interactive
                    diag.log("display interactive=$interactive")
                }

                // The UI may attach/detach its PreviewView at any time; the
                // setter ignores unchanged providers.
                cameraRecorder.setUiSurfaceProvider(Recorder.uiSurfaceProvider)

                if (Recorder.state.value.phase == Phase.RECORDING) {
                    Recorder.update { it.copy(elapsedMs = it.elapsedMs + TICK_MS) }

                    if (nowMs - lastBytesLoggedAtMs >= BYTES_LOG_MS) {
                        lastBytesLoggedAtMs = nowMs
                        diag.log("status bytes=$lastBytes stalled=${stall.isStalled}")
                    }

                    when (val transition = stall.onBytes(lastBytes, nowMs)) {
                        is VideoStallDetector.Transition.Stalled -> {
                            val atSec = secondsSinceStart(nowMs)
                            issues += "video-stalled@${atSec}s"
                            diag.log("VIDEO STALLED at ${atSec}s bytes=$lastBytes")
                            notifyState()
                        }

                        is VideoStallDetector.Transition.Resumed ->
                            diag.log("video resumed at ${secondsSinceStart(nowMs)}s bytes=$lastBytes")

                        null -> Unit
                    }
                }
            }
        }
    }

    private fun secondsSinceStart(nowMs: Long): Long =
        if (startNanos == 0L) 0L else (nowMs - startNanos / 1_000_000) / 1000

    // ---- device identity ---------------------------------------------------

    private fun deviceId(): String =
        Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"

    private val deviceLabel: String
        get() = Build.MODEL?.takeIf { it.isNotBlank() } ?: "android"

    /** Unique per phone, even when two phones are the same model. */
    private val deviceDir: String
        get() = Ids.deviceDir(deviceId(), deviceLabel)

    // ---- foreground notification -------------------------------------------

    private fun startForegroundCompat(notification: Notification) {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )
    }

    private fun notifyState() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, notificationFor(Recorder.state.value.phase))
    }

    private fun notificationFor(phase: Phase): Notification {
        val s = Recorder.state.value
        val text = when (phase) {
            Phase.IDLE -> "Idle"
            Phase.PREPARING -> "Preparing camera…"
            Phase.ARMED -> "Armed — ${s.sessionId ?: ""}"
            Phase.RECORDING -> "Recording — ${s.sessionId ?: ""} (${s.elapsedMs / 1000} s)"
            Phase.FINALIZING -> "Saving take…"
            Phase.SAVED -> "Saved — ${s.sessionId ?: ""}"
            Phase.ERROR -> "Error: ${s.error ?: "unknown"}"
        }
        val tapIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Choir Multicam")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(tapIntent)
            .build()
    }

    companion object {
        const val ACTION_ARM = "org.choirmulticam.action.ARM"
        const val ACTION_START = "org.choirmulticam.action.START"
        const val ACTION_STOP = "org.choirmulticam.action.STOP"
        const val ACTION_RELEASE = "org.choirmulticam.action.RELEASE"
        const val EXTRA_SESSION_ID = "sessionId"
        const val EXTRA_POSITION_LABEL = "positionLabel"

        private const val TAG = "ChoirService"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val ARM_SETTLE_MS = 1_500L
        private const val TICK_MS = 500L

        /** Video counts as stalled after this long without new bytes (ticker-driven). */
        private const val STALL_AFTER_MS = 3_000L
        private const val BYTES_LOG_MS = 5_000L

        /** Storage pre-flight: 1080p30 is ~4.5 GB per hour. */
        private const val MIN_FREE_BYTES = 1_073_741_824L // 1 GiB
        private const val WARN_FREE_BYTES = 4_294_967_296L // 4 GiB
    }
}
