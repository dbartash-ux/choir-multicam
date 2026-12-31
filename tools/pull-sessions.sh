#!/usr/bin/env bash
# ---------------------------------------------------------------------------
# Pull one session off every connected phone and check it against manifest.json.
#
#   tools/pull-sessions.sh <sessionId> [--serial <adb-serial>] [--out <dir>] [--dry-run]
#
# For each device it pulls both MediaStore roots into one folder:
#   /sdcard/Movies/ChoirMulticam/<sessionId>/.    -> <out>/<sessionId>/
#   /sdcard/Download/ChoirMulticam/<sessionId>/.  -> <out>/<sessionId>/
# The trees merge cleanly because each phone's folder is named
# <deviceId[0:8]>-<label>, which is unique per phone, and the Download tree
# also carries the host's manifest.json.
#
# Then it verifies every take listed in manifest.json is present with the
# expected size, and exits non-zero if something is missing or short.
#
# Phones must be reachable by adb: over USB, or over Wireless debugging
#   adb pair <ip>:<port>   # code from Developer options > Wireless debugging
#   adb connect <ip>:5555
#
# Requires: adb. Uses python3 for the manifest check if available.
# ---------------------------------------------------------------------------
set -euo pipefail

usage() {
  sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
  exit "${1:-0}"
}

SESSION=""
SERIAL=""
OUT="sessions"
DRY_RUN=0

while [ $# -gt 0 ]; do
  case "$1" in
    -h|--help) usage 0 ;;
    --serial) SERIAL="${2:?--serial needs a value}"; shift 2 ;;
    --out) OUT="${2:?--out needs a value}"; shift 2 ;;
    --dry-run) DRY_RUN=1; shift ;;
    -*) echo "unknown option: $1" >&2; usage 1 ;;
    *) SESSION="$1"; shift ;;
  esac
done

[ -n "$SESSION" ] || { echo "error: sessionId is required" >&2; usage 1; }

if ! command -v adb >/dev/null 2>&1; then
  echo "error: adb not found on PATH (Debian: sudo apt-get install adb)" >&2
  exit 1
fi

# --- which phones ------------------------------------------------------------
if [ -n "$SERIAL" ]; then
  SERIALS="$SERIAL"
else
  SERIALS="$(adb devices | awk 'NR>1 && $2 == "device" { print $1 }')"
fi

if [ -z "$SERIALS" ]; then
  echo "error: no adb devices. Connect a phone (USB or 'adb connect <ip>:5555') and retry." >&2
  adb devices >&2 || true
  exit 1
fi

DEST="$OUT/$SESSION"
echo "session : $SESSION"
echo "into    : $DEST"
echo "devices : $(echo $SERIALS | tr '\n' ' ')"
mkdir -p "$DEST"

# --- pull --------------------------------------------------------------------
pulled_any=0
for serial in $SERIALS; do
  for root in Movies Download; do
    remote="/sdcard/$root/ChoirMulticam/$SESSION/."
    if [ "$DRY_RUN" = 1 ]; then
      echo "would pull $serial:$remote -> $DEST/"
      continue
    fi
    if adb -s "$serial" pull "$remote" "$DEST/" >/dev/null 2>&1; then
      echo "pulled  $serial:/sdcard/$root/ChoirMulticam/$SESSION"
      pulled_any=1
    else
      echo "warn    $serial: nothing at /sdcard/$root/ChoirMulticam/$SESSION"
    fi
  done
done

if [ "$DRY_RUN" = 1 ]; then
  exit 0
fi

if [ "$pulled_any" = 0 ]; then
  echo "error: nothing was pulled for $SESSION — wrong session id, or the phone was locked?" >&2
  exit 1
fi

# --- verify against the manifest --------------------------------------------
if ! command -v python3 >/dev/null 2>&1; then
  echo "python3 not found: skipping manifest verification"
  exit 0
fi

python3 - "$DEST" <<'PY'
import json
import os
import re
import sys

session_dir = sys.argv[1]
manifest_path = os.path.join(session_dir, "manifest.json")

if not os.path.exists(manifest_path):
    print("manifest.json not found in %s — skipping verification" % session_dir)
    sys.exit(0)


def slug(value):
    return re.sub(r"[^a-z0-9]+", "-", (value or "").strip().lower()).strip("-")


manifest = json.load(open(manifest_path))
problems = 0
checked = 0

for device in manifest.get("devices", []):
    prefix = slug(device.get("deviceId", ""))[:8] or "nodevice"
    label = device.get("label", device.get("deviceId", "?"))
    for take in device.get("takes", []):
        checked += 1
        found = None
        for root, _dirs, files in os.walk(session_dir):
            if os.path.basename(root).startswith(prefix) and take["file"] in files:
                found = os.path.join(root, take["file"])
                break
        if found is None:
            print("MISSING  %-28s %s" % (label, take["file"]))
            problems += 1
            continue
        actual = os.path.getsize(found)
        expected = take.get("sizeBytes")
        if expected is not None and actual != expected:
            print("SIZE     %-28s %s: %d bytes on disk, %d in manifest" % (label, take["file"], actual, expected))
            problems += 1
            continue
        sidecar = os.path.join(os.path.dirname(found), "take.json")
        sidecar_note = "" if os.path.exists(sidecar) else "  (no take.json next to it)"
        print("ok       %-28s %s (%.0f MB)%s" % (label, take["file"], actual / 1048576.0, sidecar_note))

print("%d of %d takes present%s" % (checked - problems, checked, "" if problems == 0 else " — PROBLEMS ABOVE"))
sys.exit(1 if problems else 0)
PY
