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
import org.choirmulticam.BuildConfig
import org.choirmulticam.MainActivity
import org.choirmulticam.core.Clock
import org.choirmulticam.core.Ids
import org.choirmulticam.session.HostManifest
import org.choirmulticam.session.ManifestChirp
import org.choirmulticam.session.SessionLog
import org.choirmulticam.session.TakeClock
import org.choirmulticam.session.TakeFacts
import org.choirmulticam.session.TakeMetadata
import org.choirmulticam.sync.BeaconBroadcaster
import org.choirmulticam.sync.BeaconListener
import org.choirmulticam.sync.ChirpPlan
import org.choirmulticam.sync.ClientAgent
import org.choirmulticam.sync.Coordination
import org.choirmulticam.sync.FoundHost
import org.choirmulticam.sync.HostCommand
import org.choirmulticam.sync.HostPhase
import org.choirmulticam.sync.HostServer
import org.choirmulticam.sync.HostSession
import org.choirmulticam.sync.ParticipantUi
import org.choirmulticam.sync.Role
import org.choirmulticam.sync.TakeWire
import org.json.JSONObject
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

    // ---- Phase 2 coordination ----------------------------------------------

    private var role: Role = Role.NONE

    // host role
    private var hostSession: HostSession? = null
    private var hostServer: HostServer? = null
    private var hostBeacon: BeaconBroadcaster? = null
    private val hostChirps = mutableListOf<ManifestChirp>()
    private var hostSessionEpochMs: Long = 0L
    private var hostTakeId: String = ""
    private var hostMarkerJob: Job? = null
    private var hostTakeSaved: Boolean = false

    // client role
    private var beaconListener: BeaconListener? = null
    private var clientAgent: ClientAgent? = null
    private var startJob: Job? = null
    private var clientStoppedSent: Boolean = false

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
            // Phase 2 coordination
            ACTION_HOST_SESSION -> startHostSession(intent)
            ACTION_HOST_ARM -> hostArm()
            ACTION_HOST_START -> hostStart()
            ACTION_HOST_MARK -> hostMark(intent)
            ACTION_HOST_STOP -> hostStop()
            ACTION_CLIENT_DISCOVER -> startClientDiscovery()
            ACTION_CLIENT_CONNECT -> connectClient(intent)
            ACTION_CLIENT_DISARM -> disarmClient()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ticker?.cancel()
        stopCoordination()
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
                onArmed()
            } catch (t: Throwable) {
                Log.e(TAG, "Arming failed", t)
                diag.log("arm failed: $t")
                Recorder.update { it.copy(phase = Phase.ERROR, error = t.message ?: t.toString()) }
                onArmFailed(t)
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
                // In a coordinated session the host owns the markers (it plays
                // chirp A at t0 + 0.5 s, see hostStart). In solo mode keep the
                // Phase 1 behaviour: one chirp on Start gives the editor a
                // marker to detect even for a single phone.
                if (role == Role.NONE) {
                    ChirpPlayer.play(this@RecordingService)
                    diag.log("record start requested, solo chirp played")
                } else {
                    diag.log("record start requested role=$role")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Start failed", t)
                diag.log("start failed: $t")
                Recorder.update { it.copy(phase = Phase.ERROR, error = t.message ?: t.toString()) }
                onStartFailed(t)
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
        stopCoordination()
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
                onRecordingStarted()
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
        val est = clientAgent?.estimate
        val facts = TakeFacts(
            sessionId = sessionId,
            takeId = takeId,
            deviceId = deviceId(),
            deviceLabel = deviceLabel,
            role = if (role == Role.CLIENT) "client" else "host",
            file = "clip.mp4",
            positionLabel = positionLabel,
            config = CaptureConfig(),
            rotation = cameraRecorder.targetRotationDegrees(),
            clock = TakeClock(
                elapsedRealtimeNanosAtStart = startNanos,
                elapsedRealtimeNanosAtStop = stopNanos,
                estHostEpochMsAtStart = startEpochMs,
                hostOffsetMs = if (role == Role.CLIENT) est?.offsetMs else null,
                rttMs = if (role == Role.CLIENT) est?.rttMs else null,
            ),
            exposureLocked = false,
            wbLocked = cameraRecorder.wbLocked,
            issues = issues.toList(),
        )
        val takeJson = TakeMetadata.toJson(facts)

        val sidecarUri = runCatching {
            MediaStoreSink.writeSidecar(
                resolver = contentResolver,
                sessionId = sessionId,
                deviceDir = deviceDir,
                json = takeJson.toString(2),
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
        onTakeSaved(takeJson, lastBytes, (stopNanos - startNanos) / 1_000_000)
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

    // =========================================================================
    // Phase 2: host role
    // =========================================================================

    private fun startHostSession(intent: Intent) {
        stopCoordination()
        val session = Ids.newSessionId(LocalDateTime.now())
        hostSessionEpochMs = Clock.epochMs()
        hostChirps.clear()
        hostTakeSaved = false
        val hs = HostSession(sessionId = session, hostDeviceId = deviceId())
        val server = HostServer(
            session = hs,
            log = { diag.log("host: $it") },
            onSessionComplete = { onHostSessionComplete() },
        )
        val port = runCatching { server.bind() }.getOrElse {
            Log.e(TAG, "Could not bind control port", it)
            Coordination.update { s -> s.copy(role = Role.HOST, message = "host bind failed: ${it.message}") }
            return
        }
        val beacon = BeaconBroadcaster(
            sessionId = session,
            hostDeviceId = deviceId(),
            hostLabel = deviceLabel,
            controlPort = port,
        )
        role = Role.HOST
        hostSession = hs
        hostServer = server
        hostBeacon = beacon
        sessionId = session
        positionLabel = intent.getStringExtra(EXTRA_POSITION_LABEL) ?: positionLabel
        hostTakeId = Ids.newTakeId()
        beacon.start(lifecycleScope)
        Coordination.update {
            it.copy(
                role = Role.HOST,
                hostSessionId = session,
                hostPort = port,
                hostPhase = HostPhase.IDLE,
                participants = emptyList(),
                songMarkers = emptyList(),
                t0HostNanos = null,
                manifestUri = null,
                message = null,
            )
        }
        diag.log("HOST session=$session port=$port")
        // The host phone is one of the cameras: arm its own recorder right away.
        arm(
            Intent(this, RecordingService::class.java)
                .putExtra(EXTRA_SESSION_ID, session)
                .putExtra(EXTRA_POSITION_LABEL, positionLabel),
        )
    }

    private fun hostArm() {
        val server = hostServer ?: return
        val hs = hostSession ?: return
        if (Recorder.state.value.phase == Phase.SAVED) {
            arm(
                Intent(this, RecordingService::class.java)
                    .putExtra(EXTRA_SESSION_ID, hs.sessionId)
                    .putExtra(EXTRA_POSITION_LABEL, positionLabel),
            )
        }
        server.arm()
        publishHostState()
    }

    private fun hostStart() {
        val server = hostServer ?: return
        // Like the clients: START only from ARMED (the host armed its own camera
        // in startHostSession and its AWB lock lands ~1.5 s later).
        if (Recorder.state.value.phase != Phase.ARMED) {
            Coordination.update { it.copy(message = "host not armed (phase ${Recorder.state.value.phase})") }
            return
        }
        val t0 = server.start() ?: return
        diag.log("HOST START t0=$t0")
        publishHostState()
        // The host's own camera starts at t0 - 200 ms, like every client.
        startJob?.cancel()
        startJob = lifecycleScope.launch {
            val waitMs = (t0 - START_MARGIN_NS - Clock.elapsedRealtimeNanos()) / 1_000_000
            if (waitMs > 0) delay(waitMs)
            beginRecording()
            scheduleMarkerA(t0)
        }
    }

    private fun scheduleMarkerA(t0: Long) {
        hostMarkerJob?.cancel()
        hostMarkerJob = lifecycleScope.launch {
            val at = ChirpPlan.markerANanos(t0, Clock.elapsedRealtimeNanos()) ?: return@launch
            val waitMs = (at - Clock.elapsedRealtimeNanos()) / 1_000_000
            if (waitMs > 0) delay(waitMs)
            if (Recorder.state.value.phase == Phase.RECORDING) {
                val playedAt = Clock.elapsedRealtimeNanos()
                ChirpPlayer.play(this@RecordingService)
                hostChirps += ManifestChirp("A", playedAt, Clock.epochMs())
                diag.log("HOST chirp A played at $playedAt")
            }
        }
    }

    private fun hostMark(intent: Intent) {
        val server = hostServer ?: return
        val label = intent.getStringExtra(EXTRA_MARK_LABEL) ?: "mark"
        val kind = intent.getStringExtra(EXTRA_MARK_KIND) ?: "song-start"
        server.mark(label, kind, Clock.epochMs())
        publishHostState()
    }

    private fun hostStop() {
        val server = hostServer ?: return
        hostMarkerJob?.cancel()
        hostMarkerJob = lifecycleScope.launch {
            val now = Clock.elapsedRealtimeNanos()
            if (Recorder.state.value.phase == Phase.RECORDING) {
                ChirpPlayer.play(this@RecordingService)
                hostChirps += ManifestChirp("B", now, Clock.epochMs())
                diag.log("HOST chirp B played at $now")
            }
            val stopAt = ChirpPlan.stopAfterB(now)
            val waitMs = (stopAt - Clock.elapsedRealtimeNanos()) / 1_000_000
            if (waitMs > 0) delay(waitMs)
            server.stop()
            publishHostState()
            endRecording()
        }
    }

    private fun onHostSessionComplete() {
        diag.log("HOST session complete")
        publishHostState()
        maybeWriteManifest()
    }

    private fun maybeWriteManifest() {
        val hs = hostSession ?: return
        if (hs.phase != HostPhase.STOPPED || !hostTakeSaved) return
        if (Coordination.state.value.manifestUri != null) return
        val manifest = HostManifest.from(
            session = hs,
            hostDeviceId = deviceId(),
            hostDeviceLabel = deviceLabel,
            hostPositionLabel = positionLabel,
            hostTakeSizeBytes = lastBytes,
            hostTakeDurationMs = (Clock.elapsedRealtimeNanos() - startNanos) / 1_000_000,
            hostTakeId = hostTakeId,
            hostEpochMsAtStart = hostSessionEpochMs,
            chirps = hostChirps.toList(),
            appVersion = BuildConfig.VERSION_NAME,
        )
        val uri = runCatching {
            MediaStoreSink.writeManifest(contentResolver, hs.sessionId, manifest.toString(2))
        }.onFailure { Log.e(TAG, "Could not write manifest.json", it) }.getOrNull()
        diag.log("HOST manifest=$uri")
        Coordination.update {
            it.copy(
                manifestUri = uri?.toString(),
                message = if (uri == null) "manifest write failed" else null,
            )
        }
    }

    // =========================================================================
    // Phase 2: client role
    // =========================================================================

    private fun startClientDiscovery() {
        if (role == Role.CLIENT && beaconListener != null) return
        stopCoordination()
        role = Role.CLIENT
        val listener = BeaconListener()
        beaconListener = listener
        listener.start(lifecycleScope) { beacon ->
            Coordination.update { s ->
                val others = s.hosts.filterNot {
                    it.host == beacon.host && it.port == beacon.port && it.sessionId == beacon.sessionId
                }
                s.copy(
                    role = Role.CLIENT,
                    hosts = (listOf(
                        FoundHost(
                            sessionId = beacon.sessionId,
                            host = beacon.host,
                            port = beacon.port,
                            hostLabel = beacon.hostLabel,
                            heardAtMs = beacon.receivedAtMs,
                        ),
                    ) + others).take(8),
                )
            }
        }
        Coordination.update { it.copy(role = Role.CLIENT, message = "searching for a host…") }
        diag.log("CLIENT discovery started")
    }

    private fun connectClient(intent: Intent) {
        val host = intent.getStringExtra(EXTRA_HOST_ADDRESS) ?: return
        val port = intent.getIntExtra(EXTRA_HOST_PORT, 0)
        if (port == 0) return
        val hostLabel = intent.getStringExtra(EXTRA_HOST_LABEL) ?: host
        val hostSessionId = intent.getStringExtra(EXTRA_HOST_SESSION_ID) ?: ""

        stopClientOnly()
        role = Role.CLIENT
        val connected = FoundHost(hostSessionId, host, port, hostLabel, System.currentTimeMillis())
        positionLabel = intent.getStringExtra(EXTRA_POSITION_LABEL) ?: positionLabel
        sessionId = hostSessionId
        clientStoppedSent = false

        val agent = ClientAgent(
            deviceId = deviceId(),
            deviceLabel = deviceLabel,
            position = positionLabel,
            log = { diag.log("client: $it") },
        )
        clientAgent = agent
        val ok = agent.connect(host, port) { command -> handleHostCommand(command) }
        Coordination.update {
            it.copy(
                role = Role.CLIENT,
                connectedHost = if (ok) connected else null,
                clientSessionId = hostSessionId,
                clientOffsetMs = agent.estimate?.offsetMs,
                clientRttMs = agent.estimate?.rttMs,
                clientArmed = false,
                message = if (ok) "connected to $hostLabel" else "connect to $host:$port failed",
            )
        }
        diag.log("CLIENT connect $host:$port ok=$ok position=$positionLabel")
        if (!ok) {
            agent.disconnect()
            clientAgent = null
            return
        }
        pollClientOffset()
    }

    private fun pollClientOffset() {
        lifecycleScope.launch {
            while (isActive && clientAgent != null) {
                delay(500)
                val est = clientAgent?.estimate ?: continue
                Coordination.update { s ->
                    if (s.role != Role.CLIENT) s
                    else s.copy(clientOffsetMs = est.offsetMs, clientRttMs = est.rttMs)
                }
            }
        }
    }

    private fun handleHostCommand(command: HostCommand) {
        when (command) {
            is HostCommand.Arm -> {
                sessionId = command.sessionId.ifEmpty { sessionId }
                Coordination.update { it.copy(clientArmed = false, message = "arming camera…") }
                diag.log("CLIENT ARM session=$sessionId")
                arm(
                    Intent(this, RecordingService::class.java)
                        .putExtra(EXTRA_SESSION_ID, sessionId)
                        .putExtra(EXTRA_POSITION_LABEL, positionLabel),
                )
            }

            is HostCommand.Start -> {
                val t0Client = clientAgent?.clientNanos(command.t0HostNanos)
                diag.log("CLIENT START t0Host=${command.t0HostNanos} t0Client=$t0Client")
                Coordination.update { it.copy(message = "start scheduled") }
                startJob?.cancel()
                startJob = lifecycleScope.launch {
                    val waitMs = if (t0Client == null) 0L
                    else (t0Client - START_MARGIN_NS - Clock.elapsedRealtimeNanos()) / 1_000_000
                    if (waitMs > 0) delay(waitMs)
                    beginRecording()
                }
            }

            is HostCommand.Mark -> {
                diag.log("CLIENT MARK ${command.kind} ${command.label}")
                Coordination.update { it.copy(message = "${command.kind}: ${command.label}") }
            }

            HostCommand.Stop -> {
                diag.log("CLIENT STOP")
                startJob?.cancel()
                endRecording()
            }

            HostCommand.Disconnected -> {
                diag.log("CLIENT disconnected from host")
                Coordination.update { it.copy(connectedHost = null, message = "host disconnected") }
            }
        }
    }

    private fun disarmClient() {
        stopClientOnly()
        role = Role.NONE
        Coordination.reset()
        diag.log("CLIENT disarmed")
    }

    private fun stopClientOnly() {
        startJob?.cancel()
        startJob = null
        clientAgent?.disconnect()
        clientAgent = null
        beaconListener?.stop()
        beaconListener = null
        clientStoppedSent = false
        Coordination.update {
            it.copy(
                connectedHost = null,
                clientSessionId = null,
                clientOffsetMs = null,
                clientRttMs = null,
                clientArmed = false,
            )
        }
    }

    // =========================================================================
    // Phase 2: hooks from the local take into the coordination roles
    // =========================================================================

    private fun onArmed() {
        if (role == Role.CLIENT) {
            clientAgent?.sendArmAck(ready = true)
            Coordination.update { it.copy(clientArmed = true, message = "armed — waiting for START") }
            diag.log("CLIENT ARM_ACK ready")
        }
    }

    private fun onArmFailed(t: Throwable) {
        if (role == Role.CLIENT) {
            val message = t.message ?: t.toString()
            clientAgent?.sendArmAck(ready = false, error = message)
            clientAgent?.sendError("arm-failed", message)
            Coordination.update { it.copy(clientArmed = false, message = "arm failed: $message") }
        }
    }

    private fun onStartFailed(t: Throwable) {
        if (role == Role.CLIENT) {
            clientAgent?.sendError("start-failed", t.message ?: t.toString())
        }
    }

    private fun onRecordingStarted() {
        if (role == Role.CLIENT) {
            clientAgent?.sendStarted(startNanos)
            diag.log("CLIENT STARTED nanos=$startNanos")
        }
    }

    private fun onTakeSaved(takeJson: JSONObject, sizeBytes: Long, durationMs: Long) {
        when (role) {
            Role.CLIENT -> if (!clientStoppedSent) {
                clientStoppedSent = true
                clientAgent?.sendStopped(TakeWire.from(takeJson), sizeBytes, durationMs)
                diag.log("CLIENT STOPPED sent size=$sizeBytes dur=$durationMs")
            }

            Role.HOST -> {
                hostTakeSaved = true
                hostTakeId = takeId
                publishHostState()
                maybeWriteManifest()
            }

            Role.NONE -> Unit
        }
    }

    private fun publishHostState() {
        val hs = hostSession ?: return
        Coordination.update { s ->
            s.copy(
                role = Role.HOST,
                hostPhase = hs.phase,
                t0HostNanos = hs.t0HostNanos,
                participants = hs.participants.map { p ->
                    ParticipantUi(
                        deviceId = p.deviceId,
                        label = p.label.ifEmpty { "android" },
                        position = p.position,
                        ready = p.ready,
                        hostOffsetMs = p.hostOffsetMs,
                        rttMs = p.rttMs,
                        stopped = p.stopped,
                        sizeBytes = p.sizeBytes,
                    )
                },
                songMarkers = hs.songMarkers,
            )
        }
    }

    private fun stopCoordination() {
        hostMarkerJob?.cancel()
        hostMarkerJob = null
        hostBeacon?.stop()
        hostBeacon = null
        hostServer?.close()
        hostServer = null
        hostSession = null
        hostChirps.clear()
        hostTakeSaved = false
        startJob?.cancel()
        startJob = null
        beaconListener?.stop()
        beaconListener = null
        clientAgent?.disconnect()
        clientAgent = null
        clientStoppedSent = false
        role = Role.NONE
        Coordination.reset()
    }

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

        // Phase 2 coordination actions / extras
        const val ACTION_HOST_SESSION = "org.choirmulticam.action.HOST_SESSION"
        const val ACTION_HOST_ARM = "org.choirmulticam.action.HOST_ARM"
        const val ACTION_HOST_START = "org.choirmulticam.action.HOST_START"
        const val ACTION_HOST_MARK = "org.choirmulticam.action.HOST_MARK"
        const val ACTION_HOST_STOP = "org.choirmulticam.action.HOST_STOP"
        const val ACTION_CLIENT_DISCOVER = "org.choirmulticam.action.CLIENT_DISCOVER"
        const val ACTION_CLIENT_CONNECT = "org.choirmulticam.action.CLIENT_CONNECT"
        const val ACTION_CLIENT_DISARM = "org.choirmulticam.action.CLIENT_DISARM"
        const val EXTRA_HOST_ADDRESS = "hostAddress"
        const val EXTRA_HOST_PORT = "hostPort"
        const val EXTRA_HOST_LABEL = "hostLabel"
        const val EXTRA_HOST_SESSION_ID = "hostSessionId"
        const val EXTRA_MARK_LABEL = "markLabel"
        const val EXTRA_MARK_KIND = "markKind"

        /** Clients start 200 ms before t0 so the first frame is on the clock. */
        const val START_MARGIN_NS = 200_000_000L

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
