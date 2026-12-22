<p align="center"><img src="design/logo/kotoba-logo-1024.png" width="200" alt="Kotoba Lens"></p>

# Kotoba Lens

A tiny camera that clips onto my glasses and quietly talks about my day in Japanese.

I'm making my day-to-day life into my Japanese class. When I'm making coffee, the clip notices and says 「コーヒーを入れています。」 in my ear. When I'm walking down the street, it says something like 「今日は人が多いですね。」 or 「あの木は大きくて緑です。」. I hear the English first, so I always know what it means, and the Japanese is pitched at my level, from N5 up to N3.

It's built from a Seeed XIAO ESP32S3 Sense, a small battery and a button, for around $25 to $35 in parts. The clip only looks and listens. An app on my phone does the thinking, using Google's free Gemini models, and plays the voice in my earbuds.

## What it can do

- **Narrate:** one natural Japanese sentence about what I'm doing, or about what's around me when I'm not doing anything in particular.
- **Assistant mode:** tells me what things are, translates signs and menus, and remembers what I ask it to.
- **Timers, reminders and calendar:** set, changed and cancelled by voice, and always confirmed out loud.
- **Finding things:** "remember where I put this" keeps a photo and the place, and I can ask about anything it has seen.
- **Japanese practice:** pronunciation practice with a score and tips, "How do I say…?", quizzes about what's in front of me, and a daily recap.
- **Flashcards:** words from my day go straight into my Kaishi 1.5k deck in AnkiDroid, with audio and the photo from the moment I saw it.
- **Offline:** a simpler mode with Gemini Nano, the AI built into the phone.
- **Updates without a cable:** the app updates itself and the clip from this repository's releases.

## What's in here

| Folder | What it is |
|---|---|
| `firmware/KotobaLens/` | The clip's program (Arduino, ESP32-S3) |
| `app/` | The Android app (Kotlin, Jetpack Compose) |
| `.github/workflows/build.yml` | Builds both in the cloud and publishes a release |
| `.github/workflows/checks.yml` | Tests work in progress and draws every screen, without publishing |
| `CHANGELOG.md` | What changed in each version, in plain words |

The step-by-step build guide is the "Kotoba Lens: Build Plan" document.

## Versions, and going back

Every change is a separate commit with a description of what changed and why, and every build becomes a numbered release (`v2.0.5`, `v2.0.6`, …) listing the changes since the one before.

- **What changed:** the [Releases](../../releases) page, or `CHANGELOG.md`.
- **The clip's firmware went wrong:** in the app, open **Clip → Show earlier versions** and put an earlier version back on the clip.
- **The app went wrong:** Android won't install an older app over a newer one, so undo the change instead. On GitHub, open **Commits**, find the change, and ask Claude to revert it (or revert it yourself). That makes a new build that behaves like the old one, and the app updates to it as usual.
- **Exactly as it was on a given day:** every release keeps its own `KotobaLens.apk` and firmware files. Uninstall the app and install the older APK from that release. This loses the app's settings and history, but not cards already in Anki.

## How a change gets to the phone and the clip

1. A file changes here (Claude edits it, or you edit it on github.com and click **Commit changes**).
2. The **Actions** tab builds everything, in about 5 minutes.
3. In the app, open **Clip → Check for updates**, then tap **Update app** or **Update clip**.

## Keys and privacy

- The Gemini API key lives only in the app's settings, never in this repository.
- Release APKs are signed with a private key kept only in the repository's Actions secrets; nothing to sign with is in the repository. The key moved from the old, published one to a new one with Android's key rotation, so updates keep installing over existing installs. Setup, the secrets to add and how it works: [SIGNING.md](SIGNING.md).
- On Google's free tier, photos sent to Gemini may be used to improve Google's products. Hold the clip's button for 2 seconds to pause it anywhere private.
