# Session format and control protocol (v1)

This is the **contract** between the Android app and the editor. It is
deliberately versioned (`schemaVersion: 1`) and schema-checked in CI
(`android/app/src/test/java/org/choirmulticam/SessionContractTest.kt`).
Change the schemas and the samples together, in the same commit.

---

## 1. On-phone artefacts (written by the app, MediaStore-visible)

| Artefact | Where | Notes |
|---|---|---|
| `clip.mp4` | `Movies/ChoirMulticam/<sessionId>/<deviceDir>/clip.mp4` | H.264 + AAC, fixed 30 fps, 1920x1080 landscape (activity is `sensorLandscape`) |
| `take.json` | `Download/ChoirMulticam/<sessionId>/<deviceDir>/take.json` | per-clip sidecar, schema below |
| `session.log` | `Download/ChoirMulticam/<sessionId>/<deviceDir>/session.log` | on-device diagnostics (not part of the contract; ignore in the editor) |
| `manifest.json` | `Download/ChoirMulticam/<sessionId>/manifest.json` | written once by the **host** at STOP |

`<deviceDir>` is **`<deviceId[0:8]>-<label slug>`**, e.g. `a1b2c3d4-pixel-7`.
The id prefix is not cosmetic: two phones of the same model share `Build.MODEL`,
so without it both would write into the same MediaStore folder when the trees
are merged on the workstation.

The two roots are separate only because MediaStore will not accept a non-media
file in the Movies collection. `tools/pull-sessions.sh` merges them back into
one folder per device when pulling.

> Why MediaStore and not `getExternalFilesDir()`: on Android 11+ the
> `Android/data/<pkg>/` tree is invisible to file managers and MTP. MediaStore
> files are real files on shared storage, so both `adb pull` and USB
> drag-and-drop work with zero extra code.

## 2. Session folder as the editor sees it

`tools/pull-sessions.sh <sessionId>` produces:

```
sessions/<sessionId>/
├── manifest.json
├── a1b2c3d4-pixel-7/clip.mp4        <- the host phone
├── a1b2c3d4-pixel-7/take.json
├── ffffeeee-pixel-7/clip.mp4        <- each client phone (deviceDir = 8-char id + label)
└── ffffeeee-pixel-7/take.json
```

The editor's `ingest` step compares this tree against `manifest.json` and
reports missing clips / size mismatches **before** any rendering starts.

## 3. `take.json` — one per clip

Schema: `protocol/take.schema.json`. Sample: `protocol/samples/take.sample.json`.

Field semantics that matter:

- `clock.elapsedRealtimeNanosAtStart/Stop` — monotonic clock of **this phone**
  (`SystemClock.elapsedRealtimeNanos()`), captured on `VideoRecordEvent.Start`
  and on `Finalize`. Never wall-clock: phones' wall clocks drift and can jump.
- `clock.hostOffsetMs` — `hostClock - localClock` in ms, from the NTP-style
  exchange with the host. `rttMs` records the quality of that estimate.
  Used for coarse ordering only; the audio markers give the real alignment.
- `clock.estHostEpochMsAtStart` — host wall-clock estimate at start, for
  ordering/naming and human display; not used for sync.
- `video.rotation` — the *display* rotation at capture time (what CameraX was
  told to target). It is **not** an instruction to rotate the clip: the S22
  Ultra test wrote `rotation: 90` while the MP4 has an identity `tkhd` matrix
  and a 1920x1080 landscape stream. The editor reads rotation from the file
  itself (tkhd matrix / ffprobe `rotate`) and treats this field as
  informational.
- `issues` — free-form non-fatal problems (`audio-focus-lost`,
  `thermal-throttle`, `clock-sync-stale`, ...). The editor should surface them
  and may refuse to use a clip flagged with a hard issue as the master audio.

## 4. `manifest.json` — one per session, written by the host

Schema: `protocol/manifest.schema.json`. Sample:
`protocol/samples/manifest.sample.json`.

- `chirps[]` — the two calibration markers the host played:
  - `label: "A"` — right after START;
  - `label: "B"` — right before STOP.
  `hostElapsedNanos` is the host's monotonic timestamp of playback start;
  `hostEpochMs` the wall-clock equivalent. Two markers let the editor solve
  for both offset **and** sample-clock drift (a 50 ppm mismatch is ~90 ms over
  30 min).
- `songMarkers[]` — operator taps (song start/end) or auto-detected hints; the
  editor uses them as high-priority cut hints and as chapters.
- `devices[].takes[]` — `takeId`, `file`, `sizeBytes`, `durationMs`. This is the
  **transfer checklist**: the editor fails loudly on a missing clip.

### Chirp definition (v1)
Logarithmic sine sweep, 250 ms, 2 kHz → 6 kHz, 0.8 amplitude, 10 ms raised-cosine
fade in/out, played at maximum media volume. Detected in the editor with a
matched filter against a locally generated copy of the same sweep, so the phone
needs no chirp asset — it synthesises it in `AudioTrack`.

## 5. Control protocol (host ↔ clients)

Transport: TCP, **one JSON object per line** (newline-delimited), port `8766`
(`sync/LineTransport.kt`). Both ends are this app and the traffic never leaves
the LAN, so a WebSocket handshake would buy nothing; framing is just `\n`.
Discovery: UDP broadcast to `255.255.255.255:8765` every second while the host
is armed/recording.

```jsonc
// host -> 255.255.255.255:8765 every 1 s
{ "t": "BEACON", "v": 1, "sessionId": "2026-12-27_1830_evensong", "port": 8766,
  "hostDeviceId": "…", "hostLabel": "Pixel 8 (centre)" }
```

| `t` | dir | payload | meaning |
|---|---|---|---|
| `HELLO` | C→H | `deviceId, deviceLabel, position, protocolVersion` | client joins |
| `HELLO_ACK` | H→C | `sessionId, role:"client", clockSyncRequired:true` | accepted |
| `PING` | C→H | `t1` (client monotonic ns) | clock sync probe |
| `PONG` | H→C | `t1, t2, t3` (host ns) | client computes offset/RTT |
| `ARM` | H→C | `sessionId, config{width,height,fps,bitrateBps}` | pre-warm camera, lock AWB |
| `ARM_ACK` | C→H | `deviceId, ready, hostOffsetMs?, rttMs?, error?` | ready check |
| `START` | H→C | `t0` (host monotonic ns) | schedule `recorder.start()` at that host time |
| `STARTED` | C→H | `deviceId, elapsedRealtimeNanosAtStart` | camera actually started |
| `MARK` | H→C | `label, kind, hostEpochMs` | song start/end (operator tap) |
| `STOP` | H→C | `t1` (host monotonic ns) | finalize clip |
| `STOPPED` | C→H | `deviceId, take, sizeBytes, durationMs` | clip closed; sidecar pushed to host for the manifest |
| `ABORT` | H→C | `reason` | discard current take |
| `ERROR` | both | `code, message` | surfaced in the UI |

Timing intent: `START` is sent **~3 s before `t0`**. Clients convert
`t0HostElapsedNanos` with their own `hostOffsetMs`. Target jitter at start is
< 0.5 s; the audio markers do the sample-accurate alignment in post, so the
radio never has to be perfect.

How the host schedules the two markers (implementation: `sync/ChirpPlan.kt`,
`capture/RecordingService.kt`):

- Every phone (host included) calls `recorder.start()` **200 ms before `t0`**
  (`START_MARGIN_NS`) so the first encoded frame is on the clock at `t0`.
- **Chirp A**: the host plays it at `t0 + 500 ms` (host clock) and records
  `manifest.chirps[A]`. It is *not* sent as a `MARK`.
- **Chirp B**: on the operator's STOP, the host plays B, then waits
  `250 ms (chirp) + 400 ms (tail)` before sending `STOP` and stopping its own
  recorder — so B is fully inside every clip.
- `manifest.json` is written by the host **when both** (a) the host's own take
  is finalized and (b) every client has sent `STOPPED` (i.e. the session is
  `STOPPED`), into `Download/ChoirMulticam/<sessionId>/manifest.json`.
- The host's own phone is always one of the cameras: it is armed when the host
  session starts and its take is `devices[0]` (`role: "host"`) in the manifest.
- Role wiring: `RecordingService` owns the sockets (`HostServer` /
  `HostSession` / `BeaconBroadcaster` for host; `BeaconListener` /
  `ClientAgent` for client) and the `Coordination` state flow is what the UI
  observes (`ui/RecordScreen.kt`: Solo / Host / Join).

## 6. Versioning rules

- `schemaVersion` (files) and `v` (messages) are integers, currently `1`.
- Additive optional fields are allowed within a version; the editor must ignore
  unknown optional fields. **Required** fields and the meaning of existing ones
  never change without bumping the version.
- `additionalProperties: false` in the schemas is intentional: it catches typos
  at the boundary early. Relax it if you need forward-compatible payloads.

