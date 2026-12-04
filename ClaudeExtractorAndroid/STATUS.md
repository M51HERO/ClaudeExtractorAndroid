# Android implementation status — alpha 0.2

**Current status: expanded native source with attachment preservation, local at-rest encryption, portable encrypted backups and CI workflow. Not a verified production release.**

## Work added in this continuation

- Added Room attachment records with schema migrations 1→2→3→4.
- Added import of desktop V2 ZIP `attachments/` and `artifacts/` payloads, with path traversal/duplicate-entry/ZIP-bomb checks, SHA-256 validation, encrypted local file persistence and cleanup on failed transactions.
- Added attachment list/detail UI and safe opening through `FileProvider` after decrypting and re-verifying the payload.
- Added rich message fields for original HTML, code-block JSON and link JSON, with encrypted persistence and JSON export preservation.
- Ported desktop V2 fingerprint-v2 canonical JSON serialization and SHA-256 computation; added a cross-language expected-digest unit-test fixture.
- Added source fingerprint mismatch and source completeness warning handling.
- Added source message-index persistence so non-contiguous source indices remain visible after Android JSON export and re-import.
- Added Android Keystore AES-GCM field/file encryption. Titles, URLs, message content/rich fields, attachment names/references and attachment bytes are encrypted at rest. Existing alpha plaintext values remain readable for migration compatibility.
- Added portable password-protected backups using PBKDF2-HMAC-SHA256 (210,000 iterations) and AES-256-GCM; password is requested at backup/restore and is not persisted.
- Backup now snapshots Room records in a transaction, includes attachment bytes, and verifies all entry digests on restore.
- Added GitHub Actions build/test workflow and optional release signing through repository secrets.
- Added persistent Arabic/English UI selection and RTL/LTR layout direction, plus persistent dark/light appearance.

## Checks actually performed here

- Original desktop Python regression suite: **77 passed, 43 skipped, 22 subtests passed**.
- `ConversationParser.kt` Kotlin syntax compilation against minimal `org.json` API stubs: **passed**. This checks syntax only; it does not execute parser behavior.
- `Exporters.kt` Kotlin syntax compilation against minimal data/JSON stubs: **passed**. This checks syntax only; it does not execute export behavior.
- `ExtractorRepository.kt` Kotlin syntax/type compilation against minimal Android/Room/data stubs and coroutines: **passed**. This is not a real Android Gradle compile.
- `LocalCrypto.kt` Kotlin syntax compilation against minimal Android Keystore/Base64 stubs: **passed**. This does not execute Android Keystore or cryptographic round trips.
- `MainActivity.kt` Kotlin parser/syntax check (no syntax diagnostics): **passed**; Compose type-checking still requires Android Gradle build.
- Android manifest, FileProvider XML and theme XML parsing: **passed**.
- Static inspection of Room migrations and GitHub workflow: completed.
- Full Android Gradle build, JVM unit-test execution, emulator/device tests and signed release build: **not run in this environment** (Android SDK/Gradle are unavailable here).

## Still outstanding before production acceptance

- Execute the GitHub Actions workflow and fix any Gradle/KSP/Android compiler errors it reveals.
- Verify the V2 fingerprint test against the actual Python implementation and representative real desktop exports, including images, multiple attachments, tool roles and non-ASCII text.
- Add repository/database/backup crypto instrumentation tests and failure/recovery tests.
- Test import and restore of large real ZIP archives and corrupted/truncated attachments.
- Verify attachment opening across Android file handlers and MIME types.
- Complete localization of all operation/error notices and move remaining UI literals into Android string resources.
- Complete accessibility, Android 10–15 screen/device matrix, lifecycle/process-death and install/upgrade/uninstall tests.
- Decide whether whole-file SQLCipher encryption is required; the current implementation encrypts sensitive columns and attachment payloads but not the complete SQLite file.
- Produce and verify a signed release APK using the user's private release keystore. No signing key is included in this repository.

Do not label or distribute this alpha as a production-complete product until the outstanding build and device checks pass.
