#!/usr/bin/env bash
# Signs release APKs for the move from the old (published, no longer secret) signing key to the new one.
#
#   sign-with-rotation.sh APK [APK...]
#
# Each APK is re-signed with BOTH keys and the rotation proof ("lineage", made once with `apksigner rotate`):
#   - Android 9 and later (API 28+) see the new key, with proof that the old key handed over to it. Phones that
#     have the app installed update normally, and from then on accept only the new key: an APK signed with the
#     old key alone is refused, because the old key is given no "rollback" right in the lineage.
#   - Android 8 (API 26-27, the app's minimum) can't do key rotation, so it keeps checking the old key's
#     signature. This is unavoidable on those versions; it is why the old key stays in the APK.
#
# Reads everything from the environment (GitHub Actions secrets): never from arguments, so nothing secret is
# printed or kept in the shell history.
#   NEW_KEYSTORE_FILE, NEW_KEYSTORE_PASSWORD, NEW_KEY_ALIAS, NEW_KEY_PASSWORD   the new key
#   OLD_KEYSTORE_FILE, OLD_KEYSTORE_PASSWORD, OLD_KEY_ALIAS, OLD_KEY_PASSWORD   the old key
#   LINEAGE_FILE                                                                 old -> new rotation proof
#   APKSIGNER (optional)                                                         path to apksigner (build-tools 33+)
set -euo pipefail

fail() { echo "sign-with-rotation: $*" >&2; exit 1; }

[ $# -ge 1 ] || fail "give the APKs to sign"
missing=()
for v in NEW_KEYSTORE_FILE NEW_KEYSTORE_PASSWORD NEW_KEY_ALIAS NEW_KEY_PASSWORD \
         OLD_KEYSTORE_FILE OLD_KEYSTORE_PASSWORD OLD_KEY_ALIAS OLD_KEY_PASSWORD LINEAGE_FILE; do
  [ -n "${!v:-}" ] || missing+=("$v")
done
[ ${#missing[@]} -eq 0 ] || fail "not configured: ${missing[*]} (names only; set them from the Actions secrets)"
for f in "$NEW_KEYSTORE_FILE" "$OLD_KEYSTORE_FILE" "$LINEAGE_FILE"; do [ -s "$f" ] || fail "missing or empty file: $(basename "$f")"; done

if [ -z "${APKSIGNER:-}" ]; then
  BT=$(find "${ANDROID_HOME:?ANDROID_HOME not set}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
  APKSIGNER="$BT/apksigner"
fi
[ -x "$APKSIGNER" ] || fail "apksigner not found"

# The SHA-256 of each key's certificate, to check the result (certificates are public; nothing secret here)
cert_sha() {  # keystore, password variable name, alias
  keytool -exportcert -keystore "$1" -storepass:env "$2" -alias "$3" 2>/dev/null | sha256sum | cut -d' ' -f1
}
OLD_SHA=$(cert_sha "$OLD_KEYSTORE_FILE" OLD_KEYSTORE_PASSWORD "$OLD_KEY_ALIAS")
NEW_SHA=$(cert_sha "$NEW_KEYSTORE_FILE" NEW_KEYSTORE_PASSWORD "$NEW_KEY_ALIAS")
[ ${#OLD_SHA} -eq 64 ] && [ ${#NEW_SHA} -eq 64 ] || fail "couldn't read a key's certificate (wrong password or alias?)"
[ "$OLD_SHA" != "$NEW_SHA" ] || fail "the old and new keys are the same"
echo "Old key certificate SHA-256: $OLD_SHA"
echo "New key certificate SHA-256: $NEW_SHA"

# The lineage must be exactly old -> new
LIN=$("$APKSIGNER" lineage --in "$LINEAGE_FILE" --print-certs 2>&1) || fail "the lineage file can't be read"
DIGESTS=$(echo "$LIN" | grep -i "in lineage certificate SHA-256 digest:" | awk '{print tolower($NF)}')
[ "$(echo "$DIGESTS" | head -1)" = "$OLD_SHA" ] || fail "the lineage doesn't start from the old key"
[ "$(echo "$DIGESTS" | tail -1)" = "$NEW_SHA" ] || fail "the lineage doesn't end with the new key"

for apk in "$@"; do
  [ -f "$apk" ] || fail "no such APK: $apk"
  "$APKSIGNER" sign \
    --ks "$OLD_KEYSTORE_FILE" --ks-pass env:OLD_KEYSTORE_PASSWORD --ks-key-alias "$OLD_KEY_ALIAS" --key-pass env:OLD_KEY_PASSWORD \
    --next-signer \
    --ks "$NEW_KEYSTORE_FILE" --ks-pass env:NEW_KEYSTORE_PASSWORD --ks-key-alias "$NEW_KEY_ALIAS" --key-pass env:NEW_KEY_PASSWORD \
    --lineage "$LINEAGE_FILE" \
    --rotation-min-sdk-version 28 \
    "$apk"

  # Check what each Android version will see
  out_new=$("$APKSIGNER" verify --verbose --print-certs --min-sdk-version 28 "$apk")
  out_old=$("$APKSIGNER" verify --verbose --print-certs --min-sdk-version 26 --max-sdk-version 27 "$apk")
  grep -q "Verified using v3 scheme (APK Signature Scheme v3): true" <<<"$out_new" || fail "$apk: no v3 signature"
  # (apksigner's wording changes between versions, e.g. "Signer #1 certificate ..." in 36 and
  # "V3.0 Signer: certificate ..." in 37, so only the stable part of the line is matched)
  grep -q "^Number of signers: 1$" <<<"$out_new" || fail "$apk: Android 9+ should see exactly one signer"
  grep -qi "certificate SHA-256 digest: $NEW_SHA" <<<"$out_new" || fail "$apk: Android 9+ doesn't see the new key"
  if grep -qi "certificate SHA-256 digest: $OLD_SHA" <<<"$out_new"; then fail "$apk: Android 9+ would see the old key"; fi
  grep -qi "certificate SHA-256 digest: $OLD_SHA" <<<"$out_old" || fail "$apk: Android 8 doesn't see the old key"
  if grep -qi "certificate SHA-256 digest: $NEW_SHA" <<<"$out_old"; then fail "$apk: Android 8 would see the new key"; fi
  # The old key must not be allowed to roll back (sign updates on its own) once the new key is in use
  apk_lin=$("$APKSIGNER" lineage --in "$apk" --print-certs 2>/dev/null) || fail "$apk: no lineage in the APK"
  old_block=$(echo "$apk_lin" | awk -v sha="$OLD_SHA" 'tolower($0) ~ "signer #[0-9]+ in lineage certificate sha-256 digest: " sha {p=1; next}
                                                     /^Signer #[0-9]+ in lineage certificate DN/ {p=0} p')
  grep -q "Has rollback capability *: false" <<<"$old_block" || fail "$apk: the old key could still sign updates on its own"
  echo "Signed $apk: Android 9+ -> new key (with rotation proof), Android 8 -> old key"
done
