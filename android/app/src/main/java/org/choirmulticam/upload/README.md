# upload/ — deferred (see docs/adr/ADR-001-defer-cloud-upload.md)

No cloud upload in the MVP. Clips stay on the phone in MediaStore and are
pulled to the workstation with `tools/pull-sessions.sh`.

When upload returns (Phase 6, ADR-002), this package gets:
- `DriveAuth.kt` — AppAuth (PKCE) against Google Drive, scope `drive.file` only
  (not a restricted scope → no Google audit);
- `DriveApi.kt` — `files?uploadType=resumable` over OkHttp, `ChoirSessions/<sessionId>/…`
  folder layout, `manifest.json` + per-device clips;
- `UploadWorker.kt` — WorkManager unique work per file, resumable session URI
  persisted so a killed process resumes; `dataSync` foreground service with a
  progress notification (Android 15 caps `dataSync` at 6 h → chunk + requeue).

Prerequisite: a **fixed release keystore** (OAuth Android clients are bound to
package name + signing SHA-1; CI's ephemeral debug keystore changes every run).
