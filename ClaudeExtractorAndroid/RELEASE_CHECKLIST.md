# Android release acceptance checklist

## Build and CI
- [ ] GitHub Actions `:app:testDebugUnitTest` passes.
- [ ] `:app:assembleDebug` passes.
- [ ] `:app:assembleRelease` passes.
- [ ] Release APK signature verified with `apksigner verify --verbose --print-certs`.
- [ ] Signing keystore and passwords are stored outside the repository and backed up securely.

## Import and integrity
- [ ] Import a real desktop V2 `conversation.json`.
- [ ] Import a real desktop V2 ZIP containing `attachments/` and `artifacts/`.
- [ ] Compare V2 fingerprint with Python `conversation_fingerprint` for ASCII and Arabic fixtures.
- [ ] Detect malformed messages, gaps, duplicate messages and fingerprint mismatches.
- [ ] Ensure smaller/divergent re-imports do not overwrite saved conversations.
- [ ] Test large ZIP limits, duplicate paths, path traversal and corrupted attachment hashes.

## Persistence and security
- [ ] Verify message/title/source URL fields are ciphertext in Room storage.
- [ ] Verify attachment files are encrypted at rest and decrypt only after SHA-256 validation.
- [ ] Verify portable backup password protection and wrong-password rejection.
- [ ] Verify restore preserves messages, folders and attachment bytes.
- [ ] Verify legacy unencrypted alpha backup warning.
- [ ] Verify no password or message content appears in logs.
- [ ] Verify app has no network permission and no content upload path.

## UX and platform
- [ ] Import through SAF and Android share intents.
- [ ] Open saved images, PDFs and text artifacts with compatible apps.
- [ ] Export Markdown, HTML, JSON and TXT.
- [ ] Test search, folders, delete, backup, restore and operation log.
- [ ] Test Android 10, 11, 12, 13, 14 and 15.
- [ ] Test small phones, large phones and tablets; dark/light mode; persisted Arabic/English and RTL/LTR.
- [ ] Test process death, low storage, interrupted import and interrupted export.
- [ ] Test install, upgrade and uninstall/reinstall behavior.

## Current release state
- [ ] **Not accepted yet.** The source is alpha 0.2; no APK has been built or installed in this environment.
