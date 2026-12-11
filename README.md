# Kotoba Lens

A small camera clip and an Android app. The clip sees what you see and the app talks about it in simple, natural Japanese.

- `firmware/KotobaLens/` is the program for the clip (Seeed XIAO ESP32S3 Sense).
- `app/` is the Android app (Kotlin and Jetpack Compose).
- `.github/workflows/build.yml` builds both in the cloud and publishes them as a release.

The full step-by-step guide is the "Japanese Kotoba Lens: Build Plan" document.

## How a change gets to your phone and clip

1. Edit a file on github.com (pencil icon), then **Commit changes**.
2. The **Actions** tab builds everything (about 10 minutes).
3. On the phone, open the app, go to **Clip → Check for updates**, then tap **Update app** or **Update clip**.

## Your keys

- Your Gemini API key goes into the app's Settings, never into this repository.
- `app/app/kotobalens.keystore.b64` (the signing key, stored as text and unpacked by the build) signs the app so each update installs over the last one. Its password is in `app/app/build.gradle.kts`. That is fine for a personal app. If you want your own private key instead, add these secrets under **Settings → Secrets and variables → Actions**:
  - `KEYSTORE_BASE64`
  - `KEYSTORE_PASSWORD`
  - `KEY_ALIAS`
  - `KEY_PASSWORD`

  Switching keys means uninstalling the old app once.
