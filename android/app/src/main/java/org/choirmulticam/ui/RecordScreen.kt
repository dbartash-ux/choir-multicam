package org.choirmulticam.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import org.choirmulticam.capture.Phase
import org.choirmulticam.capture.Recorder
import org.choirmulticam.session.TakeIndex
import java.util.Locale

/**
 * Phase 1 single-phone recorder: preview, arm/start/stop, and the list of takes
 * already saved to MediaStore. Landscape-only (see AndroidManifest).
 */
@Composable
fun RecordScreen() {
    val context = LocalContext.current
    val state by Recorder.state.collectAsState()
    var position by remember { mutableStateOf("centre-wide") }
    var granted by remember { mutableStateOf(hasPermissions(context)) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted = hasPermissions(context) }
    LaunchedEffect(Unit) { if (!granted) permissionLauncher.launch(requiredPermissions()) }

    val previewRef = remember { mutableStateOf<PreviewView?>(null) }
    // The service, not the UI, decides when the preview surface may be handed
    // to CameraX (see CameraRecorder.setUiSurfaceProvider). The UI only says
    // whether it has a surface at all.
    DisposableEffect(Unit) {
        onDispose { Recorder.detachUiSurface(previewRef.value?.surfaceProvider) }
    }

    Row(
        modifier = Modifier.fillMaxSize().padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black)) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).also { view ->
                        previewRef.value = view
                        Recorder.attachUiSurface(view.surfaceProvider)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            if (state.preview == null) {
                Text("no preview", color = Color.White, modifier = Modifier.align(Alignment.Center))
            }
        }

        Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
            PhaseBadge(state.phase)
            Spacer(Modifier.height(8.dp))
            Text(formatElapsed(state.elapsedMs), style = MaterialTheme.typography.headlineSmall)

            Spacer(Modifier.height(8.dp))
            Controls(
                phase = state.phase,
                granted = granted,
                position = position,
                onPositionChange = { position = it },
            )

            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { Recorder.playChirp(context) }, modifier = Modifier.fillMaxWidth()) {
                Text("Play calibration chirp")
            }
            if (state.phase != Phase.IDLE) {
                TextButton(onClick = { Recorder.release(context) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Done — release camera")
                }
            }

            state.error?.let {
                Spacer(Modifier.height(8.dp))
                Text("Error: $it", color = MaterialTheme.colorScheme.error)
            }
            state.issues.forEach { Text("issue: $it", style = MaterialTheme.typography.bodySmall) }

            state.sessionId?.let {
                Spacer(Modifier.height(8.dp))
                Text("session: $it", style = MaterialTheme.typography.bodySmall)
            }
            state.takeId?.let { Text("take: $it", style = MaterialTheme.typography.bodySmall) }
            state.videoUri?.let { Text("video: $it", style = MaterialTheme.typography.bodySmall) }
            state.sidecarUri?.let { Text("sidecar: $it", style = MaterialTheme.typography.bodySmall) }

            Spacer(Modifier.height(12.dp))
            SavedTakes(state.phase)
        }
    }
}

@Composable
private fun Controls(phase: Phase, granted: Boolean, position: String, onPositionChange: (String) -> Unit) {
    val context = LocalContext.current
    when (phase) {
        Phase.IDLE, Phase.SAVED, Phase.ERROR -> {
            OutlinedTextField(
                value = position,
                onValueChange = onPositionChange,
                label = { Text("Position label") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { Recorder.arm(context, position) },
                enabled = granted,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Arm") }
        }

        Phase.PREPARING, Phase.FINALIZING -> LinearProgressIndicator(Modifier.fillMaxWidth())

        Phase.ARMED -> Button(
            onClick = { Recorder.start(context) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Start recording") }

        Phase.RECORDING -> Button(
            onClick = { Recorder.stop(context) },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Stop") }
    }
}

@Composable
private fun PhaseBadge(phase: Phase) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(phase.name, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

@Composable
private fun SavedTakes(phase: Phase) {
    val context = LocalContext.current
    val takes = remember(phase) {
        runCatching { TakeIndex.list(context.contentResolver) }.getOrDefault(emptyList())
    }
    if (takes.isEmpty()) return
    Text("Saved takes", style = MaterialTheme.typography.titleSmall)
    takes.forEach { take ->
        Text(
            "${take.displayName} · ${take.relativePath} · ${take.sizeBytes / 1_048_576} MB · ${take.durationMs / 1000} s",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun requiredPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
        )
    } else {
        arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
    }

private fun hasPermissions(context: Context): Boolean = requiredPermissions().all {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

private fun formatElapsed(ms: Long): String {
    val totalSeconds = ms / 1000
    return String.format(Locale.US, "%02d:%02d", totalSeconds / 60, totalSeconds % 60)
}
