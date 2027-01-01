package org.choirmulticam.capture

import android.content.Context
import android.content.Intent
import androidx.camera.core.Preview
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.choirmulticam.core.Ids
import java.time.LocalDateTime

enum class Phase { IDLE, PREPARING, ARMED, RECORDING, FINALIZING, SAVED, ERROR }

data class RecorderUiState(
    val phase: Phase = Phase.IDLE,
    val sessionId: String? = null,
    val takeId: String? = null,
    val positionLabel: String = "",
    val elapsedMs: Long = 0,
    val videoUri: String? = null,
    val sidecarUri: String? = null,
    val issues: List<String> = emptyList(),
    val error: String? = null,
    val preview: Preview? = null,
)

/**
 * Single source of truth for the recording UI. The activity only sends intents
 * to [RecordingService] and observes [state]; the camera lives in the service
 * so that recording survives the activity being stopped (screen off).
 */
object Recorder {

    private val _state = MutableStateFlow(RecorderUiState())
    val state: StateFlow<RecorderUiState> = _state.asStateFlow()

    /**
     * The activity's `PreviewView` surface provider while it is on screen. The
     * service — not the UI — decides when it is safe to hand this to CameraX;
     * see CameraRecorder.setUiSurfaceProvider.
     */
    @Volatile
    var uiSurfaceProvider: Preview.SurfaceProvider? = null
        private set

    fun attachUiSurface(provider: Preview.SurfaceProvider?) {
        uiSurfaceProvider = provider
    }

    fun detachUiSurface(provider: Preview.SurfaceProvider?) {
        if (uiSurfaceProvider === provider) uiSurfaceProvider = null
    }

    internal fun update(transform: (RecorderUiState) -> RecorderUiState) = _state.update(transform)
    internal fun reset() { _state.value = RecorderUiState() }

    /** Creates a fresh session id and asks the service to bind the camera. */
    fun arm(context: Context, positionLabel: String) {
        send(
            context,
            RecordingService.ACTION_ARM,
            sessionId = Ids.newSessionId(LocalDateTime.now()),
            positionLabel = positionLabel,
        )
    }

    fun start(context: Context) = send(context, RecordingService.ACTION_START)

    fun stop(context: Context) = send(context, RecordingService.ACTION_STOP)

    /** Unbinds the camera, stops the foreground service, clears state. */
    fun release(context: Context) = send(context, RecordingService.ACTION_RELEASE)

    fun playChirp(context: Context): Boolean = ChirpPlayer.play(context)

    private fun send(
        context: Context,
        action: String,
        sessionId: String? = null,
        positionLabel: String? = null,
    ) {
        val intent = Intent(context, RecordingService::class.java).setAction(action)
        sessionId?.let { intent.putExtra(RecordingService.EXTRA_SESSION_ID, it) }
        positionLabel?.let { intent.putExtra(RecordingService.EXTRA_POSITION_LABEL, it) }
        ContextCompat.startForegroundService(context, intent)
    }
}
