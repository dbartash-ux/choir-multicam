# Choir Multicam

Record a choir performance on several Android phones at once, sync the footage,
and hand the result to an automated editing pipeline that produces a cut,
colour-matched, loudness-normalised multi-camera video.

**Status: Phase 2 — multi-device sync (implementation landed, on-phone test pending).**
The single-phone recorder (Phase 1) works: arm, record 1080p30 to
`Movies/ChoirMulticam/`, write `take.json`, play the calibration chirp. The
Phase 2 wiring is in the app: **Solo / Host / Join** modes on the recorder
screen, UDP host discovery, TCP control channel (ARM / START / MARK / STOP), NTP clock sync, chirps A/B scheduled by the host, and `manifest.json` written
at STOP. The 3-phone exit test (start within 0.5 s, both chirps, pulled folder
= manifest) still has to be run on real phones. The editor is Phase 3+.

## Repository layout

```
choir-multicam/
├── android/                 Android app (Kotlin + Jetpack Compose, CameraX in Phase 1)
│   ├── app/src/main/java/org/choirmulticam/
│   └── app/src/test/java/org/choirmulticam/   JVM unit tests (incl. protocol contract)
├── protocol/                THE CONTRACT between app and editor
│   ├── take.schema.json     take.json (one per clip, written by the phone)
│   ├── manifest.schema.json manifest.json (written by the host per session)
│   └── samples/             sample payloads validated by CI
├── editor/                  Python + FFmpeg editing pipeline (Phase 3+)
├── tools/                   helper scripts (adb pull, sync diagnostics)
├── docs/                    architecture, session format, operator checklist, ADRs
└── .github/workflows/       CI: tests + APK build + rolling debug release
```

## Building the APK

The APK is built in **GitHub Actions** — the intended workflow on an ARM64
Chromebook, where Android Studio is not practical.

- push to `main` (or run the workflow manually) → the **`debug-latest` prerelease**
  is refreshed with `app-debug.apk`. Open that release page on the phone and tap
  the asset to install.
- `debug-latest` is a moving tag: the same download URL always serves the newest
  build.
- tag `v*` → the same APK is attached to that versioned release.
- every run also uploads an `app-debug-apk` artifact and runs the unit tests,
  which include the protocol contract check.

### Optional local build

Only if you want to compile offline (needs JDK 17 + the Android SDK; slow on a
low-RAM box):

```bash
cd android
./gradlew :app:testDebugUnitTest
```

On **ARM64** (this Chromebook) one extra step is required: Google ships `aapt2`
for x86-64 only, so resource processing needs a QEMU shim:

```bash
tools/setup-arm64-aapt2.sh         # one-time, ~35 MB download
cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug \
    -Pandroid.aapt2FromMavenOverride="$HOME/opt/aapt2-shim/aapt2"
```

CI (x86-64) needs none of this. See `docs/architecture.md` §5 for the toolchain
install and the measured timings.

## Installing on the phone during development

Debug builds are signed with a fixed debug key committed to the repo
(`android/keystore/README.md`), so each `debug-latest` APK installs **over** the
previous one. (CI's default debug keystore changes every run, which used to
force an uninstall before every install.)

1. **No-cable path (recommended):** open the `debug-latest` release page in the
   phone's browser, download the APK, allow "install unknown apps".
2. **adb over Wireless debugging** (Android 11+):
   ```bash
   adb pair 192.168.x.y:37xxx   # code from Settings > Developer options > Wireless debugging
   adb connect 192.168.x.y:5555
   adb install -r android/app/build/outputs/apk/debug/app-debug.apk
   adb logcat | grep -i choir
   ```

## How the pieces fit together

See `docs/architecture.md` for the full design and the phased plan, and
`docs/session-format.md` for the wire/file format contract.
