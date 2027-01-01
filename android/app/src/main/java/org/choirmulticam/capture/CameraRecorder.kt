package org.choirmulticam.capture

import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.util.Log
import android.util.Range
import android.view.Surface
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Owns the CameraX stack (preview + video capture) for one phone.
 *
 * It is bound to the *service* lifecycle, not the activity's: CameraX releases
 * the camera when its lifecycle owner drops below STARTED, which would stop
 * recording the moment the screen goes off.
 */
class CameraRecorder(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val config: CaptureConfig = CaptureConfig(),
) {

    private val mainExecutor = ContextCompat.getMainExecutor(context)

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var videoCapture: VideoCapture<androidx.camera.video.Recorder>? = null
    private var recording: Recording? = null

    var preview: Preview? = null
        private set

    var wbLocked: Boolean = false
        private set

    private var uiSurfaceProvider: Preview.SurfaceProvider? = null

    /** Binds the back camera with a preview and an FHD video capture. */
    suspend fun bind(): Preview {
        val provider = awaitProvider()
        val recorder = androidx.camera.video.Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(
                    Quality.FHD,
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.HD),
                ),
            )
            .setTargetVideoEncodingBitRate(config.bitrateBps)
            .build()
        val capture = VideoCapture.withOutput(recorder)
        val preview = Preview.Builder().build()

        provider.unbindAll()
        val camera = provider.bindToLifecycle(
            lifecycleOwner,
            CameraSelector.DEFAULT_BACK_CAMERA,
            preview,
            capture,
        )

        this.provider = provider
        this.camera = camera
        this.videoCapture = capture
        this.preview = preview

        // Fixed frame rate so clips from different phones are the same shape.
        // Auto-exposure stays on: venue lighting changes during a rehearsal.
        runCatching {
            Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(
                        CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                        Range(config.fps, config.fps),
                    )
                    .build(),
            )
        }.onFailure { Log.w(TAG, "Could not fix the frame rate", it) }

        // Give the preview edge a provider straight away: the UI's surface if
        // there is one and the display is on, otherwise decline it.
        applyPreviewSurface()
        return preview
    }

    /**
     * The activity's preview surface while it is on screen (null when the
     * activity has none). CameraX asks for a surface on every session change,
     * so this can be swapped at any time.
     */
    fun setUiSurfaceProvider(provider: Preview.SurfaceProvider?) {
        if (provider === uiSurfaceProvider) return
        uiSurfaceProvider = provider
        applyPreviewSurface()
    }

    private fun applyPreviewSurface() {
        val preview = preview ?: return
        val ui = uiSurfaceProvider
        if (ui != null) {
            preview.setSurfaceProvider(mainExecutor, ui)
        } else {
            // No UI surface: decline rather than hang on a dead one.
            preview.setSurfaceProvider(mainExecutor) { request -> request.willNotProvideSurface() }
        }
    }

    /** Reports CameraState transitions (OPEN / CLOSED / PENDING_OPEN …) for the diagnostics log. */
    fun observeCameraState(onState: (String) -> Unit) {
        val camera = camera ?: return
        camera.cameraInfo.cameraState.observe(lifecycleOwner) { state ->
            val error = state.error?.let { " error=${it.code}" }.orEmpty()
            onState("${state.type.name}$error")
        }
    }

    /** Call a moment after [bind] so AE/AWB converge, then freeze white balance. */
    suspend fun lockWhiteBalance() {
        val camera = camera ?: return
        runCatching {
            Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(
                CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                    .build(),
            )
            wbLocked = true
        }.onFailure { Log.w(TAG, "Could not lock white balance", it) }
    }

    /**
     * Start recording **without** the preview edge in the camera session.
     *
     * Device data (Galaxy S22 Ultra, One UI 8 / Android 16): with Preview
     * bound, the video track stopped ~2.5 s after the display turned off and
     * never recovered (audio ran on), and re-attaching the preview on wake
     * produced `CameraState error=4` (fatal). Merely declining the preview
     * surface (run 2) was not enough. So the preview is removed from the
     * session before recording starts: a video-only session has no
     * display-dependent surface to lose. Framing is done while ARMED, when the
     * preview is still bound.
     */
    suspend fun startVideoOnly(
        outputOptions: MediaStoreOutputOptions,
        onEvent: (VideoRecordEvent) -> Unit,
    ): Recording {
        val provider = provider ?: error("CameraRecorder.start() called before bind()")
        val currentPreview = preview
        if (currentPreview != null) {
            provider.unbind(currentPreview)
            preview = null
            delay(VIDEO_ONLY_SETTLE_MS)
        }
        return start(outputOptions, onEvent)
    }

    fun start(outputOptions: MediaStoreOutputOptions, onEvent: (VideoRecordEvent) -> Unit): Recording {
        val capture = videoCapture ?: error("CameraRecorder.start() called before bind()")
        val rec = capture.output
            .prepareRecording(context, outputOptions)
            .withAudioEnabled()
            .start(mainExecutor, Consumer<VideoRecordEvent> { onEvent(it) })
        recording = rec
        return rec
    }

    fun stop() {
        recording?.stop()
    }

    /** Rotation that applies to the recorded stream, in degrees for take.json. */
    fun targetRotationDegrees(): Int = when (videoCapture?.targetRotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    fun unbind() {
        runCatching { recording?.close() }
        recording = null
        provider?.unbindAll()
        provider = null
        camera = null
        videoCapture = null
        preview = null
        wbLocked = false
        uiSurfaceProvider = null
    }

    private suspend fun awaitProvider(): ProcessCameraProvider = suspendCancellableCoroutine { cont ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                try {
                    cont.resume(future.get())
                } catch (t: Throwable) {
                    cont.resumeWithException(t)
                }
            },
            mainExecutor,
        )
    }

    companion object {
        private const val TAG = "ChoirCamera"
        private const val VIDEO_ONLY_SETTLE_MS = 500L
    }
}
