# editor/ — automated editing pipeline (Phase 3+)

Python 3 + FFmpeg. Not written yet; this file records what it will be so the
app side stops at the right boundary.

## Planned modules

| Module | Job |
|---|---|
| `ingest.py` | validate `sessions/<id>/` against `manifest.json`; report missing clips / size mismatches |
| `sync.py` | extract mono 48 kHz WAV per clip, matched-filter chirp A and B, solve offset + drift (fallback: envelope cross-correlation) → `sync.json` |
| `detect.py` | short-time RMS + spectral flux across all clips → song regions (min 10 s, ≥6 dB above adaptive floor, ≥3 s gaps), onset/beat grid → `songs.json` |
| `audio.py` | pick master mic (SNR, clipping), high-pass 80 Hz, `afftdn`, two-pass `loudnorm` I=-16 LUFS TP=-1.5 |
| `cutlist.py` | per-song shot list: onset-snapped cuts, 8–15 s shots, rotate cameras, weight wide shots → `edit.json` |
| `render.py` | per-shot trim + `zoompan` (render 2× then downscale to kill shimmer), normalise to 1920x1080@30, concat with `xfade` / hard cuts, `-movflags +faststart` |
| `proxy.py` | cached 720p/360p proxies so cut logic can be iterated in seconds |
| `cli.py` | `choir-edit run|sync|detect|cut|render --session DIR [--proxy] [--from edit.json]` |

## Design rules

- Analysis works on **audio + JSON only** — video is touched only at render time.
  (Keeps memory/disk tiny and iteration fast.)
- `edit.json` is both output and input: hand-edit a cut time, re-run with
  `--from edit.json`, render again.
- Pinned `ffmpeg`/`ffprobe` on PATH; locate with `CHOIR_FFMPEG` if needed.

## Status

Phase 3. Set up with `uv` or a plain venv (`numpy`, `scipy`, later `jsonschema`);
`jsonschema` will validate the protocol schemas a second time, on the Python
side, in CI.
