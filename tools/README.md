# tools/

Helper scripts for the operator and for diagnosing sync. Nothing here is part of
the APK.

| Script | Status | Job |
|---|---|---|
| `pull-sessions.sh` | ✅ Phase 1/2 | `adb pull` both MediaStore roots for a session from every connected phone into `sessions/<sessionId>/<deviceDir>/`, then verify every take in `manifest.json` is present with the right size; exits non-zero on a missing/short clip |
| `check-sync.py` | Phase 3 (lives in `editor/`) | report the chirp A/B offsets found in each clip's audio (needs `ffmpeg` + `numpy`/`scipy`) — the quick "are the phones in sync?" diagnostic |
| `setup-arm64-aapt2.sh` | ✅ | qemu aapt2 shim for local Android builds on ARM64 Linux (CI does not need it) |

## pull-sessions.sh

```bash
# phones reachable via USB, or: adb pair <ip>:<port> && adb connect <ip>:5555
tools/pull-sessions.sh 2026-12-27_1830_evensong              # -> sessions/<sessionId>/
tools/pull-sessions.sh 2026-12-27_1830_evensong --serial 192.168.1.42:5555
tools/pull-sessions.sh 2026-12-27_1830_evensong --dry-run
```

It pulls `Movies/ChoirMulticam/<session>/` and `Download/ChoirMulticam/<session>/`
into one folder (the `<deviceDir>` names are unique per phone, and the Download
tree carries `manifest.json`), then cross-checks the manifest. Tested with a fake
`adb` against a synthetic remote tree.

## How the MVP gets files off the phones (ADR-001)

Either

```bash
# one-time per phone: Settings > Developer options > Wireless debugging > Pair
adb pair 192.168.x.y:37xxx
adb connect 192.168.x.y:5555
tools/pull-sessions.sh 2026-12-27_1830_evensong
```

or plain USB/MTP drag-and-drop into `sessions/<sessionId>/<device>/`, keeping
the layout: one folder per device with `clip.mp4` + `take.json`, plus
`manifest.json` at the session root.

## Disk note

1080p30 ≈ 4.5 GB per phone-hour. The container has ~6 GB free: pull **one phone
at a time**, or point `sessions/` at a USB drive / ChromeOS shared folder
(`/mnt/chromeos/MyFiles/...`).
