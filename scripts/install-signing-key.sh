#!/usr/bin/env bash
set -euo pipefail
# Never enable shell tracing here: this input contains the private signing key.
if [[ -z "${DEBUG_KEYSTORE_BASE64:-}" ]]; then
  echo '::error::CUSTOMCURSOR_DEBUG_KEYSTORE_BASE64 is required. Refusing an incompatible APK.'
  exit 1
fi
umask 077
signing_file=${CUSTOMCURSOR_KEYSTORE_FILE:-${RUNNER_TEMP:?An explicit signing path is required}/customcursor-signing/debug.keystore}
mkdir -p "$(dirname "$signing_file")"
printf '%s' "$DEBUG_KEYSTORE_BASE64" | base64 --decode > "$signing_file"
unset DEBUG_KEYSTORE_BASE64
expected=$(tr -d '[:space:]' < signing-certificate.sha256)
actual=$(keytool -exportcert -keystore "$signing_file" \
  -storepass android -alias androiddebugkey | sha256sum | cut -d ' ' -f 1)
if [[ "$actual" != "$expected" ]]; then
  echo '::error::Signing certificate differs from the pinned permanent certificate.'
  exit 1
fi
echo "Permanent signing certificate SHA-256: $actual"
if [[ -n "${GITHUB_ENV:-}" ]]; then
  printf 'CUSTOMCURSOR_KEYSTORE_FILE=%s\n' "$signing_file" >> "$GITHUB_ENV"
fi
