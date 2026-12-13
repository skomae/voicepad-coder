#!/usr/bin/env bash
# Builds one VoicePad Coder project on this Mac and hands the APK to the phone.
#
#   scripts/coder-local-build.sh <slug>
#
# The app exports the project to the phone's shared folder as
# exports/<slug>.tar.gz ("Build > Build on this Mac"); this pulls it, builds a
# release APK, signs it with the VoicePad Coder key, and copies it back to
# apk/<slug>-<versionCode>.apk. Tap Install on the project card: the phone
# installs it exactly as built (it no longer signs anything itself).
#
# Signing needs the same key the GitHub Build app workflow uses (the
# VPC_KEYSTORE_B64 / VPC_KEYSTORE_PASSWORD repo secrets), as a PKCS12 file:
#   CODER_KEYSTORE=/path/coder-signing.p12 CODER_KEYSTORE_PASSWORD=... \
#     scripts/coder-local-build.sh <slug>
# Without it, build on GitHub instead: the release workflow signs there.
set -euo pipefail
: "${CODER_KEYSTORE:?set CODER_KEYSTORE (and CODER_KEYSTORE_PASSWORD) to the VoicePad Coder signing key, or build on GitHub}"
: "${CODER_KEYSTORE_PASSWORD:?set CODER_KEYSTORE_PASSWORD for $CODER_KEYSTORE}"

SLUG="${1:?usage: coder-local-build.sh <slug>}"
SHARED="${CODER_SHARED:-/sdcard/Documents/VoicePadCoder}"
WORK="${CODER_BUILD_DIR:-$HOME/.voicepad-coder-build}"
JAVA="${VOICEPAD_JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
ANDROID_SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB=(adb)
[ -n "${ANDROID_SERIAL:-}" ] && ADB+=( -s "$ANDROID_SERIAL" )

mkdir -p "$WORK"
echo "== pulling $SHARED/exports/$SLUG.tar.gz"
"${ADB[@]}" pull "$SHARED/exports/$SLUG.tar.gz" "$WORK/$SLUG.tar.gz"

rm -rf "$WORK/$SLUG"
mkdir -p "$WORK/$SLUG"
tar xzf "$WORK/$SLUG.tar.gz" -C "$WORK/$SLUG"
chmod +x "$WORK/$SLUG/gradlew"

cd "$WORK/$SLUG"
export JAVA_HOME="$JAVA"
export ANDROID_HOME="$ANDROID_SDK"
# Version must go up, or the install is a downgrade. Minutes since the epoch
# match what the app and CI use, so any of the three can follow any other.
export VP_VERSION_CODE="${VP_VERSION_CODE:-$(( $(date +%s) / 60 ))}"
export VP_VERSION_NAME="${VP_VERSION_NAME:-local.$VP_VERSION_CODE}"

echo "== building release (versionCode $VP_VERSION_CODE)"
./gradlew assembleRelease --no-daemon

APK="app/build/outputs/apk/release/app-release-unsigned.apk"
[ -f "$APK" ] || { echo "no unsigned APK at $APK" >&2; exit 1; }

BT="$(ls -d "$ANDROID_SDK"/build-tools/* | sort -V | tail -1)"
SIGNED="app/build/outputs/apk/release/app-release.apk"
echo "== signing with $CODER_KEYSTORE"
"$BT/apksigner" sign --ks "$CODER_KEYSTORE" --ks-type PKCS12 --ks-key-alias coder \
  --ks-pass env:CODER_KEYSTORE_PASSWORD --key-pass env:CODER_KEYSTORE_PASSWORD \
  --min-sdk-version 26 --v1-signing-enabled false \
  --out "$SIGNED" "$APK"
APK="$SIGNED"

DEST="$SHARED/apk/$SLUG-$VP_VERSION_CODE.apk"
echo "== copying to the phone: $DEST"
"${ADB[@]}" shell mkdir -p "$SHARED/apk"
"${ADB[@]}" push "$APK" "$DEST"

echo "== built $WORK/$SLUG/$APK"
echo "== VoicePad Coder installs $DEST as built and updates the app in place."
echo "== Open VoicePad Coder → the app's card → Install (reopen the screen if it was already open)."
