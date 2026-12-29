# tools/

Helper scripts for the operator and for diagnosing sync. Nothing here is part of
the APK.

| Script | Lands in | Job |
|---|---|---|
| `pull-sessions.sh` | Phase 2 | `adb pull` both MediaStore roots for a session from every connected phone into `sessions/<sessionId>/<device>/`, validate counts/sizes against `manifest.json`, idempotent (skip already-pulled files) |
| `check-sync.py` | Phase 2/3 | report the chirp A/B offsets found in each clip's audio (needs `ffmpeg` + `numpy`/`scipy`) — the quick "are the phones in sync?" diagnostic |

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
