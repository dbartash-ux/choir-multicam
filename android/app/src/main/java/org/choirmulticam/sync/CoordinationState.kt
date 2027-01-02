package org.choirmulticam.sync

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.choirmulticam.capture.RecordingService

enum class Role { NONE, HOST, CLIENT }

/** One phone as the UI shows it. Filled by the host from [HostSession.participants]. */
data class ParticipantUi(
    val deviceId: String,
    val label: String,
    val position: String,
    val ready: Boolean,
    val hostOffsetMs: Double?,
    val rttMs: Double?,
    val stopped: Boolean,
    val sizeBytes: Long,
)

/** A host beacon heard by a client phone. */
data class FoundHost(
    val sessionId: String,
    val host: String,
    val port: Int,
    val hostLabel: String,
    val heardAtMs: Long,
)

/**
 * Shared state between [org.choirmulticam.capture.RecordingService] (which owns
 * the sockets and the camera) and [org.choirmulticam.ui.RecordScreen].
 *
 * Like [org.choirmulticam.capture.Recorder] for Phase 1: the UI observes, the
 * service updates. The UI starts a role by sending an intent to the service so
 * everything lives under the foreground service that already holds the camera.
 */
object Coordination {

    private val _state = MutableStateFlow(CoordinationUiState())
    val state: StateFlow<CoordinationUiState> = _state.asStateFlow()

    internal fun update(transform: (CoordinationUiState) -> CoordinationUiState) = _state.update(transform)
    internal fun reset() { _state.value = CoordinationUiState() }

    // ---- intents the UI sends to the service (it owns the sockets) -----------

    fun startHost(context: Context, positionLabel: String) = send(
        context,
        RecordingService.ACTION_HOST_SESSION,
        putExtra = { putExtra(RecordingService.EXTRA_POSITION_LABEL, positionLabel) },
    )

    fun hostArm(context: Context) = send(context, RecordingService.ACTION_HOST_ARM)

    fun hostStart(context: Context) = send(context, RecordingService.ACTION_HOST_START)

    fun hostMark(context: Context, label: String, kind: String) = send(
        context,
        RecordingService.ACTION_HOST_MARK,
        putExtra = {
            putExtra(RecordingService.EXTRA_MARK_LABEL, label)
            putExtra(RecordingService.EXTRA_MARK_KIND, kind)
        },
    )

    fun hostStop(context: Context) = send(context, RecordingService.ACTION_HOST_STOP)

    fun discoverHosts(context: Context, positionLabel: String) = send(
        context,
        RecordingService.ACTION_CLIENT_DISCOVER,
        putExtra = { putExtra(RecordingService.EXTRA_POSITION_LABEL, positionLabel) },
    )

    fun connectHost(context: Context, host: FoundHost, positionLabel: String) = send(
        context,
        RecordingService.ACTION_CLIENT_CONNECT,
        putExtra = {
            putExtra(RecordingService.EXTRA_HOST_ADDRESS, host.host)
            putExtra(RecordingService.EXTRA_HOST_PORT, host.port)
            putExtra(RecordingService.EXTRA_HOST_LABEL, host.hostLabel)
            putExtra(RecordingService.EXTRA_HOST_SESSION_ID, host.sessionId)
            putExtra(RecordingService.EXTRA_POSITION_LABEL, positionLabel)
        },
    )

    fun disarmClient(context: Context) = send(context, RecordingService.ACTION_CLIENT_DISARM)

    /** Leaves whatever role this phone is in; releases camera and sockets. */
    fun leave(context: Context) = send(context, RecordingService.ACTION_RELEASE)

    private fun send(
        context: Context,
        action: String,
        putExtra: Intent.() -> Unit = {},
    ) {
        val intent = Intent(context, RecordingService::class.java).setAction(action).apply(putExtra)
        ContextCompat.startForegroundService(context, intent)
    }
}

data class CoordinationUiState(
    val role: Role = Role.NONE,
    // ---- host ----
    val hostSessionId: String? = null,
    val hostPort: Int? = null,
    val hostPhase: HostPhase = HostPhase.IDLE,
    val participants: List<ParticipantUi> = emptyList(),
    val songMarkers: List<HostMarker> = emptyList(),
    val t0HostNanos: Long? = null,
    val manifestUri: String? = null,
    // ---- client ----
    val hosts: List<FoundHost> = emptyList(),
    val connectedHost: FoundHost? = null,
    val clientSessionId: String? = null,
    val clientOffsetMs: Double? = null,
    val clientRttMs: Double? = null,
    val clientArmed: Boolean = false,
    // ---- shared ----
    val message: String? = null,
)
