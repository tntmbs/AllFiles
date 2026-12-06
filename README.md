# AllFiles

An Android app that opens, views and edits almost any file — in Hebrew and English, free, with no ads.

## What it opens

| Kind | Files | What you can do |
|---|---|---|
| Text and code | txt, md, json, xml, html, kt, java, py, js, log, … (any encoding) | View with syntax colours, edit, undo/redo, find/replace, Markdown preview, print |
| Tables | csv, tsv | Table view, edit cells, add/delete rows and columns |
| PDF | pdf | View, search, select text; annotate and fill forms (Android 11+ with a recent system update) |
| Word | docx (edit), doc, rtf, odt (view) | Edit paragraphs with **bold / italic / underline**, add/delete paragraphs |
| Excel | xlsx, xls (edit), ods (view) | Edit cells (text, numbers, formulas), add/delete rows, several sheets |
| PowerPoint | pptx (edit text), ppt, odp (view) | Edit the text of text boxes |
| Images | jpg, png, webp, gif, bmp, heic, avif, svg, ico | Zoom, EXIF info; rotate, flip and crop, save as JPG/PNG/WEBP/BMP |
| Audio and video | mp3, m4a, aac, ogg, opus, flac, wav, mid, mp4, mkv, webm, 3gp, … | Player; audio keeps playing in the background |
| Archives | zip, jar, rar, 7z, tar, gz, tgz, bz2, xz | Browse, open a file inside, extract (also password-protected) |
| Databases | sqlite/db, mdb/accdb | Browse tables (read-only) |
| Others | epub (reader), vcf (contacts → add to phone), ics (events → add to calendar), ttf/otf (font preview) | |
| Anything else | | Hex viewer, *Open as text*, *Open with another app*, *Share* |

Plus: **Edit with AI** (fix spelling, shorten, translate, …) for text, CSV, Word, Excel and PowerPoint files,
printing, recent files, light/dark theme, optional account (e-mail or Google), notifications and in-app updates.

## Build

Requirements: Android Studio (2026.1 or newer) with the Android SDK. The project uses AGP 9.5, Kotlin 2.4,
Gradle 9.6, `compileSdk` 37.1 (downloaded automatically on the first build), `minSdk` 28 (Android 9).

```powershell
.\gradlew.bat assembleDebug
```

```powershell
.\gradlew.bat testDebugUnitTest
```

```powershell
.\gradlew.bat assembleRelease
```

* Debug APK: `app\build\outputs\apk\debug\app-debug.apk`. Install it with
  `adb install -r app\build\outputs\apk\debug\app-debug.apk` (USB debugging on).
* If `gradlew` says `JAVA_HOME is not set`, point it at Android Studio's JDK first:
  `$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"`.
* The app builds and runs **without any setup**. Accounts, AI and announcements simply stay off until you do
  the optional steps below.

## Optional setup (all free)

You create the accounts yourself; nothing here needs a credit card.

### 1. Firebase (accounts + announcements)

1. Go to <https://console.firebase.google.com> → **Add project** → name it (e.g. *AllFiles*). Google Analytics
   isn't needed.
2. In the project: **Build → Authentication → Get started**. Under *Sign-in method* enable **Email/Password**
   and **Google** (for Google, pick a support e-mail and save).
3. **Project settings (⚙) → General → Your apps → Android icon**. Package name: `com.allfiles.app`.
   Add the **SHA-1** fingerprints (needed for Google sign-in):

```powershell
.\gradlew.bat signingReport
```

   Copy the `SHA1` of the `debug` variant (and later of your release key, see RELEASING.md).
4. Download **google-services.json** and put it in the `app` folder (`app\google-services.json`). It is
   git-ignored. Rebuild: sign-in now works.
5. Announcements: **Engage → Messaging → New campaign → Notifications**, target *Topic* `announcements`
   (everyone), `announcements_he` (Hebrew users) or `announcements_en` (English users).
6. Optional but recommended: in *Authentication → Settings → User actions*, keep *Email enumeration protection*
   on, and under *Templates* you can translate the verification e-mail.

### 2. AI editing (Cloudflare Worker)

See **[server/README.md](server/README.md)**: get free Mistral / Groq keys, deploy the Worker, then set
`allfiles.aiServerUrl` in `gradle.properties`. The API keys stay on Cloudflare only — never in the app or git.
AI editing needs a signed-in account with a confirmed e-mail (Firebase, step 1).

### 3. Releases and in-app updates

See **[RELEASING.md](RELEASING.md)**: create the signing key, add GitHub secrets, and push a `v…` tag.
GitHub Actions builds the signed APK and publishes it with `version.json`; installed apps find it within a day.

## Project layout

```
app/src/main/java/com/allfiles/app/
  AllFilesApp.kt, MainActivity.kt   app start, "Open with" / share intents, notification taps
  data/                              Room (recents), DataStore (settings), copies of received files
  files/                             type detection, encodings, CSV, syntax colours, safe saving, print
    office/ archive/ image/ db/ misc/   readers/writers for each format family (no UI)
  auth/                              Firebase e-mail + Google sign-in
  ai/                                AI request models, HTTP client, background job (WorkManager)
  notify/                            channels, weekly tips, FCM announcements
  update/                            GitHub update check, download + SHA-256, PackageInstaller
  media/                             background playback service (Media3)
  ui/home, ui/file, ui/auth, ui/settings, ui/viewers/*   screens
app/src/main/res/values/strings.xml     English
app/src/main/res/values-iw/strings.xml  Hebrew
app/libs/poi-android-6.0.0.jar          Apache POI for Android (rebuild: tools/build-poi.ps1)
app/src/test/                           unit tests
server/                                 Cloudflare Worker for AI editing (TypeScript)
.github/workflows/                      CI (tests) and Release (signed APK + version.json)
```

## Libraries (all free and open source)

| Library | License | Why |
|---|---|---|
| AndroidX (AppCompat, Core, Activity, Lifecycle, Navigation, Room, DataStore, WorkManager, SplashScreen, Print, DocumentFile, ExifInterface, Credentials) | Apache 2.0 | Android building blocks |
| Jetpack Compose + Material 3 (+ extended icons), Material Components | Apache 2.0 | UI |
| AndroidX PDF | Apache 2.0 | PDF viewer and editor |
| Apache POI 6 (via poi-on-android) and its dependencies (XMLBeans, Commons, Aalto XML, SparseBitSet, Log4j API, curvesapi BSD-3) | Apache 2.0 | Word, Excel, PowerPoint |
| Media3 / ExoPlayer (+ MIDI module with JSyn) | Apache 2.0 | Audio and video |
| android-libarchive (libarchive, BSD-2) | Apache 2.0 | Archives |
| Jackcess | Apache 2.0 | Access databases |
| Coil 3 (+ GIF, SVG) | Apache 2.0 | Images |
| commonmark-java (+ GFM tables) | BSD-2 | Markdown |
| Firebase Auth + Cloud Messaging, Google Identity | Apache 2.0 | Accounts and announcements |
| OkHttp, kotlinx.serialization, kotlinx.coroutines | Apache 2.0 | Networking, JSON, background work |
| Server: jose, zod | MIT | Firebase token check, request validation |

## How saving works (never lose data)

* Edits stay in memory until **Save**. Save writes to a temp file first, then copies it over the original with
  `openOutputStream(uri, "wt")` (truncate).
* **Save as copy** is always available. If the file isn't writable, it is the only option.
* Files picked with the system picker keep a persistable permission, so Recents work after a restart.
* Files received from other apps (`ACTION_VIEW` / `ACTION_SEND`) are copied into the app (up to 100 MB, at
  most 500 MB in total, oldest deleted first).
* AI changes are shown as a preview first; **Apply** puts them in the editor (with **Undo**), and nothing is
  written until you save.

## Privacy

* Files never leave the phone, except the text you choose to send with **Edit with AI** (a one-time notice
  explains this). The AI server keeps nothing.
* No ads, no analytics. Accounts are optional and can be deleted in Settings.

## Windows build note

On some Windows PCs every folder carries the "read-only" attribute, and JDK 25 (bundled with current
Android Studio) refuses to delete read-only folders, so rebuilds fail with `AccessDeniedException`.
The root `build.gradle.kts` clears that attribute on the build folders before each build.
