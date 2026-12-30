# Releasing AllFiles

AllFiles is distributed as an APK on **GitHub Releases**. The app checks
`https://github.com/<owner>/<repo>/releases/latest/download/version.json` once a day (and from
Settings → *Check for updates*), downloads the new APK, checks its SHA-256, and hands it to Android's installer.
Android always asks the user before installing, and refuses an update that isn't signed with the same key.

Everything here is free: GitHub (public repository), GitHub Actions and GitHub Releases.

---

## One-time setup

### 1. Create the release signing key (keystore)

The keystore proves updates come from you. **If you lose it (or its passwords) you can never update the app
again** — users would have to uninstall and reinstall. Back it up in two safe places (e.g. a password manager
and an encrypted USB stick). Never commit it; `.gitignore` already blocks `*.jks`, `*.keystore` and
`keystore.properties`.

In PowerShell, from the project root (uses Android Studio's Java):

```powershell
& "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe" -genkeypair -v -keystore allfiles-release.jks -alias allfiles -keyalg RSA -keysize 4096 -validity 10000
```

It asks for a password and your name (anything is fine for the name questions). Use a long password.

### 2. Tell Gradle about it (for local release builds)

Create `keystore.properties` in the project root (next to `gradle.properties`):

```properties
storeFile=allfiles-release.jks
storePassword=the password you chose
keyAlias=allfiles
keyPassword=the password you chose
```

Now `.\gradlew.bat assembleRelease` makes `app\build\outputs\apk\release\app-release.apk` signed with your key.
Without this file the release build is signed with the debug key (fine for testing, but it can't update a
properly signed install).

### 3. Set the update repository

In `gradle.properties` set your repository (not a secret):

```properties
allfiles.updateRepo=your-github-name/AllFiles
```

(The GitHub Actions release build sets this automatically from the repository it runs in.)

### 4. Add the secrets to GitHub

On GitHub: your repository → **Settings → Secrets and variables → Actions**.

**Secrets** (tab *Secrets* → *New repository secret*):

| Name | Value |
|---|---|
| `ALLFILES_KEYSTORE_BASE64` | The keystore file as base64 (command below) |
| `ALLFILES_KEYSTORE_PASSWORD` | Keystore password |
| `ALLFILES_KEY_ALIAS` | `allfiles` |
| `ALLFILES_KEY_PASSWORD` | Key password |
| `GOOGLE_SERVICES_JSON_BASE64` | `app\google-services.json` as base64. Without it, sign-in, AI and announcements would be off, so the release stops. |

To get the base64 text and copy it to the clipboard:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("allfiles-release.jks")) | Set-Clipboard
```

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("app\google-services.json")) | Set-Clipboard
```

**Variables** (tab *Variables* → *New repository variable*):

| Name | Value |
|---|---|
| `AI_SERVER_URL` | Your Cloudflare Worker address, e.g. `https://allfiles-ai.<you>.workers.dev` (see `server/README.md`). Without it the release stops. |

> `google-services.json` is not really secret (it ships inside every APK), but it is kept out of git so the
> repository can be public without your Firebase project in it.

### 5. Android developer verification

From 2026 Google requires apps installed on certified Android phones — including APKs from GitHub — to come from
a **verified developer**. Do this once, before your first public release:

1. Go to the **Android Developer Console** (<https://developer.android.com/developer-verification>) and sign in
   with the Google account you want to publish under.
2. Choose the account type for distributing outside Google Play. Individual / hobby developers can use the free
   option; follow the on-screen identity check (ID and contact details).
3. **Register the package name** `com.allfiles.app` and prove you own it by uploading an APK signed with your
   release key (build one with step 2), or by adding the key's SHA-256 fingerprint. Get the fingerprint with:

```powershell
& "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe" -list -v -keystore allfiles-release.jks -alias allfiles
```

4. Wait for the confirmation e-mail. Until it arrives, testers can still install with developer options /
   `adb install`.

The rules and the exact steps may change; the page above always has the current version.

---

## Every release

1. **Bump the version** in `gradle.properties`:
   * `allfiles.versionCode` – add 1 (the app compares this number).
   * `allfiles.versionName` – e.g. `0.2.0`.
2. **Write what's new** in `release-notes/en.md` and `release-notes/he.md` (shown in the app's update screen).
3. **Commit and push** to `main` and wait for the *CI* workflow to pass (tab *Actions*).
4. **Tag and push the tag** (it must be `v` + versionName):

```powershell
git tag v0.2.0
```

```powershell
git push origin v0.2.0
```

5. The *Release* workflow builds the signed APK, makes `version.json` (with the APK's SHA-256) and publishes the
   GitHub release. Phones get the update notification within a day; *Settings → Check for updates* finds it at
   once.
6. **Tell every phone right away** (optional, needs the one-time key below):

```powershell
node tools/send-update-push.mjs
```

   Each phone checks GitHub at once and shows the update notification (only if *Check for updates* is on).

   One-time key: Firebase console → *Project settings* → *Service accounts* → *Generate new private key*. Save it as
   `%USERPROFILE%\.allfiles\firebase-service-account.json`, **outside this repo**. Never commit it.

### If something goes wrong

* **"Tag does not match"** – the tag and `allfiles.versionName` differ. Delete the tag
  (`git tag -d v0.2.0` and `git push origin :refs/tags/v0.2.0`), fix, and tag again.
* **Bad release** – publish a fixed one with a higher `versionCode`. Don't delete a release people already
  downloaded unless it is harmful.
* **"The downloaded file didn't pass the safety check"** – the APK on the release doesn't match `version.json`.
  Re-run the workflow, don't upload files by hand.

### Building a release on your own computer

With `keystore.properties` in place:

```powershell
.\gradlew.bat assembleRelease -Pallfiles.updateRepo=your-github-name/AllFiles
```

To publish by hand you would also need to make `version.json` yourself; the workflow is easier and safer.
