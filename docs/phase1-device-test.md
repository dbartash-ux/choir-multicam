# Phase 1 device test — procedure and findings

Phase 1 has no emulator: the recorder is verified on a real phone. This file is
the procedure, what to copy back, and what the two runs so far found.

Device used: **Samsung Galaxy S22 Ultra (SM-S908U), One UI 8.0, Android 16
(API 36)**. Adb is not available on the ARM64 Chromebook (Google ships
`platform-tools` as x86-64 only), so files move over **USB/MTP via the Files
app**: copy from `Android device/Internal storage/...` and paste into
**Linux files** (or any folder shared with Linux).

## Procedure

1. Install `debug-latest`:
   https://github.com/dbartash-ux/choir-multicam/releases/download/debug-latest/app-debug.apk
   (Installs over the previous build since the fixed debug key, see
   `android/keystore/README.md`.)
2. Open **Choir Multicam** → grant Camera + Microphone (+ Notifications on 13+).
3. Type a `Position label` → **Arm** → badge `PREPARING` → `ARMED`, preview visible.
4. **Start recording** → `RECORDING`, timer runs, one chirp plays.
5. 10 s with the screen on → **press power** (screen off) → wait **60–90 s** →
   wake → 10 s → **Stop** → `SAVED`.
6. Copy these three files and send them back:
   - `Movies/ChoirMulticam/<sessionId>/<deviceDir>/clip.mp4`
   - `Download/ChoirMulticam/<sessionId>/<deviceDir>/take.json`
   - `Download/ChoirMulticam/<sessionId>/<deviceDir>/session.log`  ← the only log there is

`<sessionId>` is `YYYY-MM-DD_HHMM`, `<deviceDir>` is `<deviceId[0:8]>-<model slug>`
(both shown on screen after Arm and in `session.log`).

## Reading `session.log`

One line per event: `<elapsedRealtimeMs> <event>`. What matters:

| line | meaning |
|---|---|
| `ARM manufacturer=… model=… sdk=…` | device + session identity |
| `free-storage=<n>MB` | storage pre-flight result |
| `cameraState=OPENING` → `OPEN` | camera bound |
| `awbLocked=true` | white balance frozen after the settle delay |
| `START videoOnly=true` | recording requested; preview was unbound first |
| `record-start recordedDurationNanos=0` | `VideoRecordEvent.Start` fired |
| `status bytes=<n> stalled=…` | encoder byte counter every 5 s — **must keep growing** |
| `display interactive=false/true` | screen on/off transitions |
| `VIDEO STALLED at <n>s` / `video resumed` | `VideoStallDetector` (3 s without new bytes) |
| `FINALIZE error=<n> bytes=<m>` | recording finished; `error=0` is success |
| `saved video=… sidecar=… issues=[…]` | MediaStore URIs + `take.json` issues |
| `cameraState=OPEN error=<code>` | CameraX `CameraState` error (4 = fatal) |

`status bytes` freezing while `stalled=true` means the video track stopped
producing frames — the audio track is separate and keeps recording.

## Run 1 — 30-minute soak, app v0.1 (2026-12-31)

Session on the phone: clip 148 738 720 bytes, 1854.06 s.

| | |
|---|---|
| Audio | 86 894 AAC frames → continuous 0:00–30:54 |
| Video | **2 010 frames** of ~55 600 expected; 67 sync samples |
| Timeline | video 0:00–0:30, gap 0:30–12:50, video 12:50–13:20, gap 13:20–30:47, video 30:47–30:54 |

Video frames arrived **exactly while the display was on**. Root cause direction:
the `PreviewView` surface is destroyed when the display turns off, which stalls
the camera session; audio (`AudioRecord`) is unaffected.

## Run 2 — 3-minute retest, app v0.1 with "decline the preview surface" (2027-01-01_1701)

`session.log` excerpt:

```
496199063 START
496204370 status bytes=6318150
496206884 display interactive=false
496209392 status bytes=10017509        <- still flowing 2.5 s after screen-off
496210395 VIDEO STALLED at 11s bytes=10017509
496226025 cameraState=OPEN error=4     <- fatal after preview re-attached on wake
496236943 FINALIZE error=0 bytes=10017509
```

Declining the `Preview` surface (`SurfaceRequest.willNotProvideSurface()`) was
**not** enough, and re-attaching the preview on wake produced
`ERROR_CAMERA_FATAL_ERROR`. `take.json` recorded `issues: ["video-stalled@11s"]`
and `wbLocked: true` as expected. Detector and diagnostics worked.

Also checked from the run-1 clip: `tkhd` matrix is identity, stream is
1920x1080 landscape — `take.json` `rotation: 90` is the *display* rotation, not
a rotation to apply (see `docs/session-format.md` §3).

## Fix in progress — video-only recording session

`CameraRecorder.startVideoOnly()` unbinds the `Preview` use case before
`prepareRecording`, so the camera session has no display-dependent surface while
recording. Preview stays available while `ARMED` for framing; during
`RECORDING` the UI shows "no preview".

**Retest criterion:** in `session.log`, `status bytes=` must keep growing across
`display interactive=false` for the whole screen-off window.

If it still stalls, the remaining variant is binding video-only from the very
first moment (no preview at all).
