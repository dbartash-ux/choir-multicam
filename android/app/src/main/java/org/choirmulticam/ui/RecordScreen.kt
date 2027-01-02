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
import org.choirmulticam.sync.Coordination
import org.choirmulticam.sync.FoundHost
import org.choirmulticam.sync.HostPhase
import org.choirmulticam.sync.Role
import java.util.Locale

/**
 * Recorder UI. Phase 1's single-phone flow is the "Solo" mode; Phase 2 adds
 * the two coordination roles (host / client), all in the same landscape screen.
 * Landscape-only (see AndroidManifest).
 */
@Composable
fun RecordScreen() {
    val context = LocalContext.current
    val state by Recorder.state.collectAsState()
    val coord by Coordination.state.collectAsState()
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

        Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
            PhaseBadge(state.phase)
            Spacer(Modifier.height(8.dp))
            Text(formatElapsed(state.elapsedMs), style = MaterialTheme.typography.headlineSmall)

            Spacer(Modifier.height(8.dp))
            PositionField(position) { position = it }

            Spacer(Modifier.height(8.dp))
            RolePicker(
                coord = coord,
                enabled = granted,
                position = position,
                onHost = { Coordination.startHost(context, position) },
                onClient = { Coordination.discoverHosts(context, position) },
                onSolo = { Coordination.disarmClient(context); Recorder.arm(context, position) },
            )

            when (coord.role) {
                Role.HOST -> HostPanel(coord)
                Role.CLIENT -> ClientPanel(coord, position)
                Role.NONE -> SoloControls(state, granted, position)
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { Recorder.playChirp(context) }, modifier = Modifier.fillMaxWidth()) {
                Text("Play calibration chirp")
            }
            if (state.phase != Phase.IDLE || coord.role != Role.NONE) {
                TextButton(
                    onClick = {
                        if (coord.role != Role.NONE) Coordination.leave(context) else Recorder.release(context)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Done — release camera") }
            }

            state.error?.let {
                Spacer(Modifier.height(8.dp))
                Text("Error: $it", color = MaterialTheme.colorScheme.error)
            }
            coord.message?.let {
                Spacer(Modifier.height(4.dp))
                Text("• $it", style = MaterialTheme.typography.bodySmall)
            }
            state.issues.forEach { Text("issue: $it", style = MaterialTheme.typography.bodySmall) }

            state.sessionId?.let {
                Spacer(Modifier.height(8.dp))
                Text("session: $it", style = MaterialTheme.typography.bodySmall)
            }
            state.takeId?.let { Text("take: $it", style = MaterialTheme.typography.bodySmall) }
            state.videoUri?.let { Text("video: $it", style = MaterialTheme.typography.bodySmall) }
            state.sidecarUri?.let { Text("sidecar: $it", style = MaterialTheme.typography.bodySmall) }
            coord.manifestUri?.let { Text("manifest: $it", style = MaterialTheme.typography.bodySmall) }

            Spacer(Modifier.height(12.dp))
            SavedTakes(state.phase)
        }
    }
}

@Composable
private fun PositionField(position: String, onPositionChange: (String) -> Unit) {
    OutlinedTextField(
        value = position,
        onValueChange = onPositionChange,
        label = { Text("Position label") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun RolePicker(
    coord: org.choirmulticam.sync.CoordinationUiState,
    enabled: Boolean,
    position: String,
    onHost: () -> Unit,
    onClient: () -> Unit,
    onSolo: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        RoleButton("Solo", coord.role == Role.NONE, enabled) { onSolo() }
        RoleButton("Host", coord.role == Role.HOST, enabled) { onHost() }
        RoleButton("Join", coord.role == Role.CLIENT, enabled) { onClient() }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.RoleButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(onClick = onClick, enabled = enabled, modifier = Modifier.weight(1f)) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.weight(1f)) { Text(label) }
    }
}

@Composable
private fun SoloControls(state: org.choirmulticam.capture.RecorderUiState, granted: Boolean, position: String) {
    val context = LocalContext.current
    Spacer(Modifier.height(8.dp))
    when (state.phase) {
        Phase.IDLE, Phase.SAVED, Phase.ERROR -> {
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
private fun HostPanel(coord: org.choirmulticam.sync.CoordinationUiState) {
    val context = LocalContext.current
    Spacer(Modifier.height(8.dp))
    Text("Host: ${coord.hostSessionId ?: ""} :${coord.hostPort ?: 0}", style = MaterialTheme.typography.titleSmall)
    Text("phase ${coord.hostPhase.name}", style = MaterialTheme.typography.bodySmall)

    Spacer(Modifier.height(6.dp))
    Button(onClick = { Coordination.hostArm(context) }, modifier = Modifier.fillMaxWidth()) {
        Text("Arm all phones")
    }
    Spacer(Modifier.height(4.dp))
    Button(
        onClick = { Coordination.hostStart(context) },
        // Clients must all be ready — and there must be at least one phone ready
        // (the host itself is always recording too, so zero clients is allowed
        // once the host camera is ARMED).
        enabled = coord.hostPhase == HostPhase.ARMED &&
            (coord.participants.isEmpty() || coord.participants.all { it.ready }),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Start recording (t0 = now + 3 s)") }
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { Coordination.hostMark(context, "Song ${coord.songMarkers.count { it.kind == "song-start" } + 1}", "song-start") },
            enabled = coord.hostPhase == HostPhase.RECORDING,
            modifier = Modifier.weight(1f),
        ) { Text("Song start") }
        OutlinedButton(
            onClick = { Coordination.hostMark(context, "Song ${coord.songMarkers.count { it.kind == "song-start" }}", "song-end") },
            enabled = coord.hostPhase == HostPhase.RECORDING && coord.songMarkers.any { it.kind == "song-start" },
            modifier = Modifier.weight(1f),
        ) { Text("Song end") }
    }
    Spacer(Modifier.height(4.dp))
    Button(
        onClick = { Coordination.hostStop(context) },
        enabled = coord.hostPhase == HostPhase.RECORDING || coord.hostPhase == HostPhase.ARMED,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Stop all") }

    Spacer(Modifier.height(8.dp))
    Text("Phones (${coord.participants.size})", style = MaterialTheme.typography.titleSmall)
    if (coord.participants.isEmpty()) {
        Text("waiting for phones to join…", style = MaterialTheme.typography.bodySmall)
    }
    coord.participants.forEach { p ->
        val status = when {
            p.stopped -> "stopped ${p.sizeBytes / 1_048_576} MB"
            p.ready -> "ready"
            else -> "joined"
        }
        val clock = p.hostOffsetMs?.let { " · offset %.1f ms · rtt %.1f ms".format(it, p.rttMs ?: 0.0) }.orEmpty()
        Text("${p.label} (${p.position.ifEmpty { "?" }}) — $status$clock", style = MaterialTheme.typography.bodySmall)
    }
    if (coord.songMarkers.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text("Markers: ${coord.songMarkers.size}", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ClientPanel(coord: org.choirmulticam.sync.CoordinationUiState, position: String) {
    val context = LocalContext.current
    Spacer(Modifier.height(8.dp))
    val connected = coord.connectedHost
    if (connected != null) {
        Text("Connected to ${connected.hostLabel}", style = MaterialTheme.typography.titleSmall)
        Text("session ${coord.clientSessionId ?: ""}", style = MaterialTheme.typography.bodySmall)
        coord.clientOffsetMs?.let {
            Text(
                "clock offset %.2f ms · rtt %.2f ms".format(it, coord.clientRttMs ?: 0.0),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            if (coord.clientArmed) "armed — waiting for START" else "not armed yet",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = { Coordination.disarmClient(context) }, modifier = Modifier.fillMaxWidth()) {
            Text("Disconnect")
        }
    } else {
        Text("Hosts on this network", style = MaterialTheme.typography.titleSmall)
        if (coord.hosts.isEmpty()) {
            Text("searching… (host must be in Host mode)", style = MaterialTheme.typography.bodySmall)
        }
        coord.hosts.forEach { host -> HostRow(host, position) }
        Spacer(Modifier.height(4.dp))
        OutlinedButton(onClick = { Coordination.discoverHosts(context, position) }, modifier = Modifier.fillMaxWidth()) {
            Text("Search again")
        }
    }
}

@Composable
private fun HostRow(host: FoundHost, position: String) {
    val context = LocalContext.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(host.hostLabel.ifEmpty { host.host }, style = MaterialTheme.typography.bodyMedium)
            Text("${host.host}:${host.port}", style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = { Coordination.connectHost(context, host, position) }) { Text("Join") }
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
