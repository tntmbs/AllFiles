# AllFiles build progress

All 6 phases are written and committed in one commit (owner's request, 2026-12-06).

## Status
- Phases 1–6 compile. 54 unit tests pass. Debug and R8 release builds succeed.
- Checked on the emulator: Phase 1 fully. Release build: starts, home screen, opens a .docx (via "Open with"),
  shows the Edit / Print / Share / **Edit with AI** buttons.
- **Not yet checked on a device:** most Phase 2–6 screens (PDF annotate, Excel/PowerPoint editing, images,
  media, archives, databases, epub/vcf/ics/fonts, sign-in, AI flow end to end, update install).
  The emulator's system file picker froze, then the emulator closed, so testing stopped there.

## What each phase added
1. Base app, text/code editor, CSV/TSV, hex viewer.
2. PDF (androidx.pdf; annotate/forms need SDK extension 18) and Office: docx edit (B/I/U), xlsx/xls edit,
   pptx text edit, doc/rtf/odt/ods/odp/ppt view (`files/office`, `ui/viewers/office`, `ui/viewers/pdf`).
3. Images (rotate/flip/crop/save), Media3 player + background audio, archives (libarchive), Access/SQLite,
   epub, vcf, ics, fonts.
4. Firebase sign-in (optional google-services.json), notification channels, weekly tips, FCM topics.
5. `server/` Cloudflare Worker (Mistral → Groq → Gemini), AI edit UI (`ui/file/AiEdit.kt`) + WorkManager job
   (`ai/`), preview → Apply → Undo; hooks in each editor's view model (`aiPayload` / `applyAi` / `undoAi`).
6. Release signing (keystore.properties or CI env vars), updater (`update/`: version.json, SHA-256,
   PackageInstaller, daily check), Settings → Check for updates, RELEASING.md, GitHub Actions (ci, release),
   README, tools/build-poi.ps1, licenses list.

## Owner's manual steps (see README.md, server/README.md, RELEASING.md)
1. Firebase project + `app/google-services.json` (+ SHA-1s) → accounts and announcements.
2. Mistral/Groq keys → deploy the Worker → `allfiles.aiServerUrl` in gradle.properties.
3. Release keystore + GitHub secrets/variables + Android developer verification → push a `v…` tag.

## Build notes
- `$env:JAVA_HOME="C:\Program Files\Android\Android Studio1\jbr"` then `.\gradlew.bat assembleDebug`.
- Folders here get a read-only flag; root build.gradle.kts clears it. If mergeDebugResources can't delete a
  folder, remove `app\build\intermediates\incremental`. KSP "snapshots differ": `gradlew --stop` and delete
  `app\build\kspCaches`.
- In strings.xml apostrophes must be escaped as \'. Don't reuse library resource names (pdf_edit_note clashed).
- In `app/build.gradle.kts`, `java.*` names clash with Gradle's `java` extension: use imports.
