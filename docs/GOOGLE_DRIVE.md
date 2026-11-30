# Google Drive backup

Settings → Storage → "Back up to Google Drive" copies the user's text data to an `OpenMemo` folder in their
Google Drive, with the Google account already on the phone (`storage/DriveSync.kt`):

- `about-me.json`, and per day / meeting / call: `notes.md`, `digest.json`, `answers.json`, `tasks-done.json`,
  `timeline.json`, `transcript.txt`; the AI's own notes under `notes/`. Audio stays on the phone.
- Every 30 minutes and on "Sync now". Only changed files are uploaded (`drive-index.json` in the app's private
  files keeps each file's Drive id and modified time).
- Two-way for these files: a file edited in Drive replaces the phone's copy at the next sync (if both changed, the
  phone's copy wins); a file deleted on the phone (the AI deleting a note, old raw transcripts) goes to Drive's trash.
  Files added to the folder by hand aren't seen: `drive.file` only covers files the app created.
- Scope `drive.file`: the app sees only the files it created.

## One-time Google Cloud setup

Google only lets an app ask for Drive access when a Google Cloud project knows the app. Without this the
switch shows a sign-in error (`DEVELOPER_ERROR` / code 10).

1. In [Google Cloud Console](https://console.cloud.google.com/), create a project (or use one).
2. APIs & Services → Library → **Google Drive API** → Enable.
3. APIs & Services → OAuth consent screen: External, app name "OpenMemo", add your Google account as a
   **test user**, and add the scope `.../auth/drive.file`.
4. APIs & Services → Credentials → Create credentials → **OAuth client ID** → type **Android**:
   - Package name: `com.openmemo.glasses`
   - SHA-1 of the signing certificate. Debug builds:
     `keytool -list -v -keystore ~/.android/debug.keystore -storepass android | grep SHA1`

No client id goes into the app: Google matches the package name and SHA-1.
