# WonderPilot for Android

A native Android source project for the YouTube agent skill. It uses Google
Play services `AuthorizationClient` and direct YouTube Data API v3 / Analytics
API v2 HTTPS calls. No backend server and no client secret are required in the
app.

## Included features

- Standard `AuthorizationClient` Google account selection and OAuth permission flow
- Live dashboard with channel totals, all uploaded videos, and channel-period analytics
- Channel name, subscriber count, video count, views, and uploads playlist
- My videos and YouTube search
- Video details and statistics
- Title, description, tags, and category editing
- Thumbnail selection and upload
- Private video upload with resumable transfer
- Scheduling a new upload or an existing private video
- Comment listing and replies
- Explicit public-publishing confirmation
- Readable video analytics and audience-retention curve output

Every write action has a confirmation dialog. New uploads always send
`privacyStatus=private`; scheduling also keeps the video private until its
scheduled time. Public publishing requires a separate confirmation.

## Google Cloud setup

Use the same Google Cloud project as the desktop CLI, or create a new one.

1. Enable **YouTube Data API v3** and **YouTube Analytics API**.
2. Open **APIs & Services → Credentials → Create Credentials → OAuth client ID**.
3. Choose **Android** as the application type.
4. Enter package name:

   ```text
   com.brahmatejavalli.youtubeagent
   ```

5. Add the SHA-1 certificate fingerprint for the debug keystore and, when
   building a release, the release signing certificate. The debug fingerprint
   can be printed with Android Studio or with:

   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore \
     -alias androiddebugkey -storepass android -keypass android
   ```

6. Configure the OAuth consent screen and add the channel owner's Google
   account as a test user if the app is still in testing mode.

The desktop `credentials.json` is for the Python CLI. The Android app needs the
Android OAuth client registration above; do not embed a client secret in the
APK. Access tokens are held in memory only, and the selected account email is
stored locally for reconnection.

## Build

Requirements: JDK 17, Android SDK 35, and Android Studio (or a compatible
command-line Android SDK installation).

```bash
cd android
./gradlew assembleDebug
```

The debug APK is generated at:

```text
android/app/build/outputs/apk/debug/app-debug.apk
```

Install it on an Android 8.0+ device with Google Play services:

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Then open the app, tap **Connect Google**, choose the channel owner's account,
and approve the requested YouTube and Analytics scopes.

## Safety and limitations

- Uploads and all other YouTube API operations require internet access.
- Scheduling requires an ISO date-time with a timezone, such as
  `2026-12-31T18:00:00Z`.
- YouTube only permits `publishAt` for a private video that has never been
  published. A previously public video cannot be scheduled again through this
  field.
- The app does not store a refresh token or OAuth client secret. If Google
  authorization is unavailable, check the Android client package name and
  SHA-1 registration.
- The live dashboard requires Google authorization and the YouTube Data and
  Analytics APIs. It does not use sample or fabricated statistics.
- Launch does not initialize Google authorization or start YouTube API requests;
  networking begins only after Connect or a data/action button is pressed.
- If Google authorization cancels before the consent screen, check the Android
  OAuth client's package name and SHA-1 against the installed APK. Diagnostic
  logs use the `WonderPilot` and `WonderPilotAuth` tags.
- The Android source project still needs an on-device test in Android Studio or
  on a physical device; compilation alone does not verify OAuth or API behavior.
