# Claude Extractor — Android Native

**Status: development alpha 0.2. Source-only handoff; not a verified production release.**

A native Android application built with Kotlin, Jetpack Compose, Material 3, Room and WorkManager. Minimum supported OS is Android 10 (API 29). It does not use a WebView, Playwright, Claude credential automation, or service-protection bypasses.

## Implemented in this source snapshot

- Compose dashboard, conversation list/detail, operation log, settings, persistent dark/light appearance, and a persistent Arabic/English UI switch with explicit RTL/LTR layout direction.
- User-directed import through Android Storage Access Framework; JSON and ZIP inputs are accepted.
- Android `SEND` / `SEND_MULTIPLE` share intents for JSON and ZIP files.
- Parser for the original V2 desktop envelope (`{"meta": ..., "messages": [...]}`) and common `messages` / `chat_messages` JSON variants.
- Import of V2 `attachments/` and `artifacts/` binary files from ZIP archives; per-file SHA-256 verification; attachment records stored in Room.
- Attachment content encrypted at rest; saved attachments can be opened through Android's `FileProvider` after integrity verification.
- Room storage for conversation metadata, ordered messages, attachment metadata and operation logs; database migrations from alpha schema versions 1, 2 and 3.
- Port of the desktop V2 fingerprint-v2 canonical JSON/SHA-256 algorithm, including HTML, code blocks, links, images, files and artifacts. Original source message indices are retained so gaps remain detectable after export/re-import. A source fingerprint mismatch is flagged rather than silently accepted.
- Android-normalized content hash is no longer substituted for a source V2 hash when the source provides a valid V2 fingerprint; import verification warnings are retained in the operation log.
- Preservation guard: an existing saved message sequence must remain present, in order, in a replacement import; smaller or divergent imports are rejected.
- Search across decrypted conversation titles and message content.
- Markdown, HTML, JSON and TXT exporters; JSON retains HTML, code-block, link and attachment metadata.
- User-created folders by moving conversations into named folders.
- ZIP backup and restore, including attachment bytes, SHA-256 manifest validation, and portable AES-256-GCM encryption using a user passphrase (PBKDF2-HMAC-SHA256, 210,000 iterations). The passphrase is never stored by the app.
- Existing unencrypted alpha ZIP backups can still be restored; the operation log marks them as legacy unencrypted backups.
- ZIP import/restore limits for entry count, expanded sizes, duplicate names and unsafe paths.
- AES-GCM encryption of conversation titles, source URLs, message bodies/Markdown/HTML/rich metadata, attachment names/references and attachment binary files, using an Android Keystore key. Existing alpha plaintext database fields are read compatibly and encrypted on the next import/update.
- No outbound network permission; conversation content is not sent to an external server.
- GitHub Actions workflow to run JVM unit tests and build debug/release APK artifacts.

## Important feature boundaries

- Android does **not** run the desktop Playwright browser monitor, account manager, DPAPI, automatic account switching, or the desktop two-pass DOM completeness proof. Android imports only data explicitly selected or shared by the user.
- A local file cannot prove that Claude's remote conversation history is complete. Imports without independently verifiable completeness evidence remain `unconfirmed`; detected structural gaps or fingerprint mismatches are marked `partial`.
- The original desktop V2 fingerprint is verified when `fingerprint_version=2` and its source hash is present. This is a content-integrity check, not proof that the source contains every remote message.
- JSON/Markdown/HTML/TXT exports contain attachment metadata and availability status. The password-protected full ZIP backup is the format that carries the binary attachment payloads.
- Rich HTML export is deliberately escaped for safety; it does not reproduce arbitrary original DOM rendering, interactive artifacts, or embedded scripts.
- Local database fields and attachment payloads are encrypted with an Android Keystore key, but Room's SQLite file is not SQLCipher-encrypted as a whole. Some structural metadata (record IDs, counts, timestamps, role, MIME type and SHA-256) remains visible in the private app database.
- A backup is portable because it uses a passphrase-derived AES-256-GCM key. If the passphrase is lost, the backup cannot be decrypted. Legacy alpha backups are unencrypted and should be re-exported.
- Main navigation, dashboard, detail, settings and primary dialogs have Arabic/English labels with RTL/LTR switching. Some operation/error notices and log details remain Arabic; complete string-resource localization and accessibility review are still outstanding.
- No APK has yet been built or installed in this development environment. The GitHub workflow is provided so a repository push can perform the real Android SDK/Gradle build and upload APK artifacts.

## Build on GitHub Actions

1. Upload this project to a GitHub repository (root should contain `settings.gradle.kts`).
2. Push to `main` / `master`, or run **Actions → Android CI → Run workflow**.
3. The workflow installs Android SDK 35 and Gradle 8.9, runs `:app:testDebugUnitTest`, then builds debug and release APKs.
4. Download `claude-extractor-android-apks` from the workflow run's Artifacts section.

Without signing secrets, the release APK is **unsigned**. To sign it in GitHub Actions, configure these repository secrets:

- `ANDROID_KEYSTORE_BASE64` — base64-encoded release keystore file.
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

Never commit a keystore, signing password, or `local.properties` file. Keep a secure offline copy of the keystore; losing it prevents future updates under the same signing identity.

## Local build

Install Android Studio stable, JDK 17, Android SDK Platform 35 and Build Tools 35.0.0. With Gradle 8.9 available:

```bash
gradle --no-daemon :app:testDebugUnitTest
gradle --no-daemon :app:assembleDebug
gradle --no-daemon :app:assembleRelease
```

The repository intentionally does not contain a release keystore or Gradle wrapper JAR. The GitHub workflow provisions Gradle directly.

## Import from desktop V2

For attachments, choose a ZIP containing `conversation.json` and its sibling `attachments/` and/or `artifacts/` directories. Importing only `conversation.json` preserves attachment metadata but cannot restore binary files that were not included in the selected input.
