# Architecture

Multi-camera, multi-phone recording for choir performances, with automated
editing. This document is the reference for the stack choice, the components and
the phased plan.

## 1. Stack

| Layer | Choice | Why |
|---|---|---|
| App | **Kotlin + Android SDK, CameraX, Jetpack Compose** | only stack with first-class Camera2 hardware control, long-running foreground services, a monotonic clock, raw sockets and `AudioTrack` |
| App build | **Gradle (Kotlin DSL) via `./gradlew`, built in GitHub Actions** | Android Studio is impractical on a 2.7 GB ARM64 Chromebook; the runner has the SDK and 16 GB RAM |
| Editing | **Python 3 + FFmpeg, outside the APK** | the alignment/cut logic is research — needs a fast edit-run loop; FFmpegKit upstream is retired; no battery/thermal cost on the phone |

Rejected: Flet, BeeWare/Briefcase, Kivy (none expose sustained camera recording
or Camera2 control on Android); Flutter/React Native (viable but add a plugin
layer for camera/socket for no benefit here); on-device FFmpeg (retired upstream,
slow on phones, and it would put the algorithm behind an APK rebuild).

Upgrade path if Python-on-device is ever wanted: Chaquopy, for analysis only.

## 2. Components

### 2.1 Recorder (`capture/`)

- CameraX `VideoCapture` + `Recorder`, fixed **1920x1080 @ 30 fps**, ~10 Mbps,
  H.264 + AAC 48 kHz. `minSdk 29` (Android 10) — needed for `MediaStore.Downloads`
  sidecars and `foregroundServiceType="camera|microphone"`.
- `Camera2Interop` for `CONTROL_AE_TARGET_FPS_RANGE=[30,30]` and AWB lock; AE
  stays automatic (venue lighting changes), optionally locked by the operator.
  AWB is locked ~1.5 s after arming, once AE/AWB have converged.
- Activity is locked to `sensorLandscape`, so every phone records landscape
  1920x1080 — the shape the editor normalises to.
- Foreground service, types `camera|microphone` (+ `dataSync` only when
  upload returns). Started from the foreground, with a persistent notification.
  It is a `LifecycleService` and CameraX binds to **its** lifecycle, not the
  activity's — CameraX releases the camera when its lifecycle owner drops below
  STARTED, which would stop a take the moment the screen goes off.
- **One long take per phone per session.** No per-song start/stop: fewer
  start jitters, no missed starts. Cuts happen in post from markers.
  Storage ≈ 4.5 GB/h/phone → pre-flight free-space check (≥ 2× estimate).
- Output: `clip.mp4` to MediaStore `Movies/ChoirMulticam/<session>/<device>/`,
  sidecar `take.json` to `Download/ChoirMulticam/<session>/<device>/`
  (see `docs/session-format.md` for why).
- Records `SystemClock.elapsedRealtimeNanos()` on `VideoRecordEvent.Start` and
  on `Finalize`.
- **Screen-off handling** — from the Phase 1 device runs on a Galaxy S22 Ultra
  (One UI 8 / Android 16): with `Preview` bound to the session, the video track
  stopped ~2.5 s after the display turned off and never recovered, while audio
  ran on (run 1: 2 010 video frames in 30 min; run 2 with a *declined* preview
  surface: encoder bytes frozen at 10 017 509 and `CameraState error=4` on
  wake). So `startVideoOnly()` **unbinds the `Preview` use case before
  recording starts**: a video-only session has no display-dependent surface to
  lose. Framing happens while ARMED (preview bound); during RECORDING the
  `session.log` byte counter proves whether frames are flowing. Confirmed on the
  same phone in run 3: bytes kept growing (~10 Mbps) across a 14 s screen-off
  window, `FINALIZE error=0`, `issues=[]`.
- **`session.log`** — on-device diagnostics next to `take.json` (device info,
  screen state, `CameraState` transitions, encoder byte counter every 5 s,
  stall/resume markers, finalize). The Phase 1 setup has no `adb logcat`, so
  this is the log.
- **Stall detection** — `VideoStallDetector` flags `video-stalled@<sec>s` in
  `take.json` `issues` when `numBytesRecorded` stops growing for 3 s.
- **Storage pre-flight** — `StatFs` at Arm: refuses below 1 GiB, warns below
  4 GiB (`low-storage:<n>MB` issue).

### 2.2 Coordination (`sync/`)

- **Discovery**: UDP broadcast beacon :8765 every 1 s (mDNS/NSD is flaky on
  some OEM ROMs; broadcast is one file of code and always works on a hotspot).
- **Control**: TCP, newline-delimited JSON, port 8766 (`sync/LineTransport.kt`).
  LAN-only, both ends ours: no WebSocket handshake and no extra dependency.
- **Clock**: NTP-style 4-timestamp exchange, a few samples, keep the lowest-RTT
  one. LAN RTT 1–5 ms → offsets good to ~1–3 ms.
- **Session flow**: `ARM` (pre-warm camera, lock AE/AWB) → `START {t0 = now+3s}`
  → host plays chirp **A** → operator taps `MARK` on song boundaries → host
  plays chirp **B** → `STOP`. Messages are listed in `docs/session-format.md` §5.
- **Network**: all phones on the same real network — venue Wi-Fi or a travel
  router. `LocalOnlyHotspot` works for recording but gives clients **no
  internet** (irrelevant while upload is deferred).

### 2.3 Host session (`session/`)

- Mints `sessionId` (`YYYY-MM-DD_HHMM[_label]`).
- Owns the chirp playback (250 ms log sweep 2 kHz→6 kHz via `AudioTrack`,
  max media volume; host placed centre-front, near the choir).
- Collects every client's `take.json` at `STOP` and writes `manifest.json`
  (device registry, chirps, song markers, take list with sizes/durations).
  The manifest is the **transfer checklist**.

### 2.4 Transfer (`tools/pull-sessions.sh`) — the MVP's replacement for upload

Per **ADR-001** there is no cloud upload in the MVP. `adb` over Wireless
debugging (Android 11+) or plain USB drag-and-drop copies
`Movies/ChoirMulticam/<sessionId>/…` and `Download/ChoirMulticam/<sessionId>/…`
into `sessions/<sessionId>/<device>/`, then checks the result against
`manifest.json` and reports missing clips / size mismatches. Idempotent, so an
interrupted pull resumes.

### 2.5 Editing pipeline (`editor/`, Phase 3+) — order matters

1. **Ingest** — validate folder vs `manifest.json`.
2. **Sync** — mono 48 kHz WAV per clip → matched filter on chirp A and B →
   solve offset + drift per camera against the best-SNR reference → `sync.json`.
   Fallback: envelope cross-correlation of the first 30 s of music.
3. **Song detection** — short-time RMS + spectral flux, **max across all
   clips** (so no single mic position decides), adaptive noise floor, ≥ 6 dB
   above floor for ≥ 10 s, ≥ 3 s gaps split songs, pad +1.5 s / +1.0 s.
   `songMarkers` from the host override.
4. **Trim** — cut list per song, drop everything between songs.
5. **Audio master** — best mic (or blend of two), high-pass 80 Hz, `afftdn`,
   de-esser optional, two-pass `loudnorm` to −16 LUFS / −1.5 dBTP, AAC 256 kbps.
6. **Auto-cuts** — cut points snapped to onsets/beat grid; shots 8–15 s;
   rotate cameras (never twice in a row); prefer wide shots on entries.
7. **Render** — per shot: trim, `zoompan` (e.g. 1.00→1.08 ease) rendered at 2×
   and downscaled (kills `zoompan` shimmer), normalise to 1920x1080@30; concat
   with `xfade` 0.5–0.75 s or hard cuts with the audio muxed once from the master.
8. **Output** — `Final/<sessionId>.mp4` (H.264 High, crf 18, `+faststart`),
   chapters/description, thumbnail, and `edit.json` logging every decision
   (hand-editable and re-runnable: `choir-edit render --from edit.json`).

Analysis is **audio + JSON only**; `--proxy` renders from low-res proxies so
cut logic iterates in seconds while final renders use originals.

### 2.6 Upload (Phase 6, deferred)

Documented stub in `android/.../upload/`. When it returns: Google Drive
`drive.file` scope + AppAuth (PKCE), resumable uploads via OkHttp, WorkManager
with a `dataSync` foreground service, `ChoirSessions/<sessionId>/…` layout.
A **fixed release keystore** is a prerequisite (OAuth Android clients are bound
to package + signing SHA-1). Account model still to be decided (see ADR-001).

## 3. Sync design — two independent layers

| Layer | Mechanism | Accuracy | Purpose |
|---|---|---|---|
| Coarse | NTP-style offset + scheduled `t0` | ~5–50 ms | everything starts within the same second; fallback if audio is unusable |
| Fine | **audio chirps** A and B, matched filter | **~1–2 ms** (sample-accurate at 48 kHz) | the actual frame alignment |

- Two markers because audio clocks are not exact: 50 ppm mismatch ≈ 90 ms over
  30 min. A and B give the drift, corrected by resampling.
- Within one phone, audio and video come from the same encoder clock — there is
  no intra-clip A/V drift to fix. Only *between* phones.

## 4. Phased plan

| Phase | Scope | Exit criteria | Est. |
|---|---|---|---|
| **0. Skeleton + CI** ✅ | repo, hand-written Gradle project, `android.yml`, hello Compose APK, protocol schemas + contract test | APK from the `debug-latest` release installs & opens on 2 phones; `testDebugUnitTest` green | ½ day |
| **1. Single-phone recorder** ✅ | CameraX 1080p30 `Recorder`, FGS `camera\|microphone`, fixed 30 fps + AWB lock, MediaStore output, `take.json`, chirp player, take list | 30 min screen-off take → `clip.mp4` + `take.json` pulled by `adb`, chirp audible, phone stays cool | 2–3 days |
| **2. Multi-device sync** | UDP discovery + WebSocket control + `ClockSync` + `ARM/START/STOP/MARK` + host/client UI + manifest aggregation; `tools/pull-sessions.sh`, `tools/check-sync.py` | 3 phones start within 0.5 s; both chirps on every phone; pulled folder matches manifest | 3–4 days |
| **3. Editor MVP** | ingest, sync (chirp matched filter + drift), detect songs, trim, loudnorm; audio-only analysis + `--proxy` | one command → per-song synced, trimmed, normalised video; offsets **< 5 ms**; runs on the Chromebook | 3–4 days |
| **4. Auto-cuts** | onset-snapped cut list, camera rotation, `zoompan` at 2× + downscale, `xfade`, chapters, `edit.json` override loop | one command → multi-cam song with smooth pans, cuts on musical boundaries | 4–6 days |
| **5. Hardening** | fixed release keystore + signed release on tag, onboarding/permissions, thermal & storage warnings, OEM battery guidance, operator one-pager | a choir member runs a 4-phone session from the checklist alone | 2–3 days |
| **6. Upload (later)** | ADR-002: Drive `drive.file` + resumable uploader + `dataSync` FGS | clips appear in one Drive folder unattended | 2–3 days |

First end-to-end multi-cam song lands at the end of Phase 3.

## 5. Development environment (ARM64 Chromebook, 2.7 GB RAM)

**Primary path: CI builds the APK** (`.github/workflows/android.yml`):
`testDebugUnitTest` → `assembleDebug` → artifact + rolling `debug-latest`
prerelease → install from the release page in the phone browser. Tag `v*` also
attaches the APK to a versioned release.

Optional local toolchain (as installed on the dev machine in Phase 0):

```bash
# 1. JDK 17 (apt on Debian 11 works if the ChromeOS repo key is not expired;
#    otherwise the Adoptium tarball — no sudo needed):
sudo apt-get install -y openjdk-17-jdk-headless ffmpeg adb
# or: curl -L https://api.adoptium.net/v3/binary/latest/17/ga/linux/aarch64/jdk/hotspot/normal/eclipse | tar xz -C ~/opt
# 2. Android SDK (Java-only cmdline-tools; arch-independent)
#    https://dl.google.com/android/repository/commandlinetools-linux-*_latest.zip -> ~/android-sdk/cmdline-tools/latest
sdkmanager --sdk_root=$HOME/android-sdk --licenses
sdkmanager --sdk_root=$HOME/android-sdk "platforms;android-35" "build-tools;35.0.0"
# 3. android/local.properties (git-ignored):  sdk.dir=/home/<you>/android-sdk
# 4. cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

**Local builds on ARM64 need an aapt2 shim.** Google ships `aapt2` for x86-64
only, so on arm64 `:app:processDebugResources` dies with
`aapt2: 1: Syntax error: "(" unexpected` (the kernel can't exec the x86-64 ELF
and the shell tries to parse it). `tools/setup-arm64-aapt2.sh` installs a
`qemu-x86_64` shim plus a small glibc sysroot and prints the
`-Pandroid.aapt2FromMavenOverride="$HOME/opt/aapt2-shim/aapt2"` flag to pass
(the path must end in `aapt2` — AGP checks the name).

Measured on the dev Chromebook (2.7 GB RAM, 6 cores, cold Gradle every run):
`:app:testDebugUnitTest` is green (all 4 contract tests) and
`:app:assembleDebug` gets through configuration, resources (aapt2 via the
shim) and `compileDebugKotlin`, but it died twice during
`:app:dexBuilderDebug` when the container restarted under memory pressure —
so **CI is the primary APK path**; local builds are for tests/quick checks.

`android/gradle.properties` is tuned for the low-RAM box: no daemon, serial
execution, `-Xmx1400m`, in-process Kotlin compilation. If it still thrashes,
add a swapfile (`sudo fallocate -l 2G /swapfile && sudo swapon /swapfile`).
Crostini's network is NAT'd, so phones can't reach the container — use `adb`
over Wireless debugging (outbound) and real phones for the multi-device tests;
no emulator.

## 6. Known risks

- **Android 14/15**: FGS must be started from the foreground; declare
  `foregroundServiceType="camera|microphone"` and the matching permissions;
  `POST_NOTIFICATIONS` (13+), `NEARBY_WIFI_DEVICES` (13+); `dataSync` is
  time-limited on 15.
- **OEM process killers**: battery-optimisation exemption prompt + "don't swipe
  away, keep the screen on, don't charge while recording" (heat).
- **Thermals**: 40 min of 1080p30 throttles mid-range phones — fixed 30 fps,
  1080p not 4K.
- **Audio interruptions**: calls/notifications can kill the audio track → DND /
  airplane+Wi-Fi during the session; record `issues` in `take.json`.
- **Cross-phone look**: lock AWB, same fps/resolution, focus at infinity; colour
  matching in the editor is a Phase 4/5 item.
- **Chirp audibility** on every phone: host speaker at max volume, centre-front;
  test once with all phones before the session.
- **Storage**: 4.5 GB/h/phone; pre-flight check + pull/process one phone at a
  time on the Chromebook.

## 7. Conventions

- Package root `org.choirmulticam`; modules by feature: `capture/`, `sync/`,
  `session/`, `upload/`, `ui/`, `core/`.
- JVM unit tests only in `android/app/src/test` (no Robolectric / instrumentation
  in the MVP — CI would need an emulator).
- The protocol is the contract: bump `schemaVersion` / `v` for breaking changes,
  update `protocol/samples/` in the same commit; CI enforces conformance.
- Decisions that change the plan go in `docs/adr/ADR-NNN-*.md`.


