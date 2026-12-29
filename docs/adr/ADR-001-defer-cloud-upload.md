# ADR-001 — Defer cloud upload out of the MVP

- **Status:** accepted
- **Date:** 2026-12-27
- **Deciders:** project owner

## Context

The original design had each phone upload its raw clip to a shared Google Drive
folder as soon as the session ended. That requires: Google Cloud project, OAuth
consent screen, AppAuth integration, a fixed signing certificate whose SHA-1 is
registered with Google (CI keystores are ephemeral, so a release keystore must
exist first), a resumable-upload worker with a `dataSync` foreground service,
and a decision about *whose* Google account the volunteer phones sign into
(shared dedicated account vs. host relay vs. per-device accounts).

None of that is needed to prove the two things that are actually hard and
valuable: (1) several phones recording in sync, and (2) an editing pipeline that
aligns and cuts the footage automatically.

## Decision

**No cloud upload in the MVP.** Clips stay on the phones and are transferred
manually to the workstation:

- the app writes clips to **MediaStore** (`Movies/ChoirMulticam/<session>/<device>/`)
  and sidecars to `Download/ChoirMulticam/<session>/<device>/`, so they are real
  files on shared storage, reachable by `adb pull` and by USB/MTP drag-and-drop;
- `tools/pull-sessions.sh <sessionId>` merges them into
  `sessions/<sessionId>/<device>/` and validates the result against
  `manifest.json`;
- the host still collects every client's `take.json` over the control socket at
  STOP, so the complete `manifest.json` exists even if a phone goes missing.

The `android/.../upload/` package is a documented stub. Upload becomes Phase 6
and is re-opened as ADR-002 when the editing pipeline works end-to-end.

## Consequences

**Positive**
- No OAuth, no Google Cloud project, no consent screen, no audit-scope concerns,
  no release-keystore prerequisite for the first working version.
- Fewer permissions and one less background service in the APK.
- The editor is developed against a plain local folder: faster iteration, and
  the same folder can later be fed by a Drive/rclone download step unchanged.
- Fewer moving parts to debug on session day.

**Negative / follow-ups**
- Someone must physically collect the phones (or run `adb pull` over wireless
  debugging) after each session. Documented in `docs/operator-checklist.md`.
- `Android/data/<pkg>/` is not an option for output storage on Android 11+,
  hence the MediaStore layout (extra path handling, `IS_PENDING` lifecycle).
- Disk pressure on the 2.7 GB-RAM Chromebook (7 GB free): pull one phone at a
  time, or keep originals on a USB drive / ChromeOS shared folder; the editor
  works from audio-only analysis and optional low-res proxies.

## Alternatives considered

| Option | Why not now |
|---|---|
| A) One dedicated choir Google account signed in on every phone | Simplest upload code, but puts shared credentials on volunteers' devices and needs the whole OAuth/Drive stack first. Still the most likely Phase 6 choice. |
| B) Host relay — clients push clips to the host over Wi-Fi, host uploads | Avoids shared accounts, needs ~10 GB free on the host and a long-running transfer service. Also defers the editor work. |
| C) Per-device accounts | Most friction at download time; editor would need N sets of credentials. |
