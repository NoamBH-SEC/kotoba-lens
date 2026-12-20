# Release signing and the key change

Until version 2.0.129 the app was signed with a key that was kept in this repository
(`app/app/kotobalens.keystore.b64`) with a default password. The repository is public, so anyone could sign
an APK that phones would accept as an update. The key file and the default passwords are gone from the
current code, and releases now move to a new key that only you hold.

## How the change works

Android can't simply switch keys: a phone only installs an update signed by the same key, unless the update
carries a *rotation proof* (a "lineage") signed by the old key that names the new one. So every release APK
is signed like this (by `.github/scripts/sign-with-rotation.sh` in the release job):

| Phone | Sees | Result |
| --- | --- | --- |
| Android 9 and later | the new key, plus the proof that the old key handed over to it | updates normally; from then on it accepts only the new key, because the old key gets no "rollback" right |
| Android 8 (the app's minimum) | the old key | updates normally; Android 8 can't rotate keys, so on Android 8 an APK signed with the old key alone would still be accepted |
| Galaxy Watch (Wear OS 3+, Android 11+) | the new key, with the proof | same as Android 9+ |

The release job checks all of this on every build and fails if anything doesn't match.

The old key stays in the git history. Rewriting history would not make it secret again (it was published in
the releases and in clones), so history is not rewritten.

## One-time setup (on your own computer)

You need a JDK (for `keytool`) and Android SDK build-tools 33 or later (for `apksigner`, e.g.
`~/Library/Android/sdk/build-tools/36.0.0/apksigner` on a Mac, `~/Android/Sdk/build-tools/36.0.0/apksigner`
on Linux). Do this in a private folder outside the repository, and keep `release.p12` and its password
somewhere safe (a password manager and an offline backup): **if the new key is lost, no update can ever be
installed over the app again.**

```bash
mkdir -p ~/kotoba-keys && cd ~/kotoba-keys
APKSIGNER=~/Android/Sdk/build-tools/36.0.0/apksigner   # adjust to where yours is

# 1. The old key, from the repository's history (its password was "kotobalens", also in the history)
git -C /path/to/Kotoba-Lens show 0f096d1:app/app/kotobalens.keystore.b64 | base64 -d > legacy.keystore

# 2. A new key. keytool asks for a new password (type it, it isn't shown); use a long random one
keytool -genkeypair -keystore release.p12 -storetype PKCS12 -alias kotobalens-release \
  -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Kotoba Lens"

# 3. The rotation proof, old key -> new key (asks for both passwords)
"$APKSIGNER" rotate --out lineage.bin \
  --old-signer --ks legacy.keystore --ks-key-alias kotobalens \
  --new-signer --ks release.p12 --ks-key-alias kotobalens-release

# Check it: two signers, the old one first, "Has rollback capability: false" for both
"$APKSIGNER" lineage --in lineage.bin --print-certs
```

## GitHub secrets

In the repository, **Settings → Secrets and variables → Actions → New repository secret**. With the GitHub
CLI the file contents never appear on screen (`gh secret set NAME` with no value asks for it without
echoing it):

```bash
cd ~/kotoba-keys
base64 < release.p12  | tr -d '\n' | gh secret set RELEASE_KEYSTORE_BASE64 -R NoamBH-SEC/Kotoba-Lens
base64 < legacy.keystore | tr -d '\n' | gh secret set LEGACY_KEYSTORE_BASE64 -R NoamBH-SEC/Kotoba-Lens
base64 < lineage.bin  | tr -d '\n' | gh secret set SIGNING_LINEAGE_BASE64 -R NoamBH-SEC/Kotoba-Lens
gh secret set RELEASE_KEYSTORE_PASSWORD -R NoamBH-SEC/Kotoba-Lens   # the new password
gh secret set RELEASE_KEY_PASSWORD      -R NoamBH-SEC/Kotoba-Lens   # the same (PKCS12 uses one password)
gh secret set RELEASE_KEY_ALIAS         -R NoamBH-SEC/Kotoba-Lens   # kotobalens-release
gh secret set LEGACY_KEYSTORE_PASSWORD  -R NoamBH-SEC/Kotoba-Lens   # kotobalens
gh secret set LEGACY_KEY_PASSWORD       -R NoamBH-SEC/Kotoba-Lens   # kotobalens
gh secret set LEGACY_KEY_ALIAS          -R NoamBH-SEC/Kotoba-Lens   # kotobalens
```

Older secrets named `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`, if you ever
added them, are no longer used and can be deleted.

Without these secrets the release job stops with a message naming the missing ones. It never falls back to
another key. Debug builds, tests and lint need none of them.

## Building a release on your own computer

The Gradle build reads `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` from the
environment (never from files in the repository) and signs with the new key. To add the rotation, run
`.github/scripts/sign-with-rotation.sh` on the APKs afterwards with the `NEW_*`, `OLD_*` and `LINEAGE_FILE`
variables it lists at its top. An APK signed with only the new key will **not** install over an existing
installation.

## Later

Android 8 can't check the new key's rotation proof, so the old key has to stay in the APKs for as long as the
app supports Android 8 (`minSdk = 26`). If the app's minimum is ever raised to Android 9 (`minSdk = 28`), the
old key can be left out: sign with the new key and the lineage only.
