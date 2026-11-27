#!/usr/bin/env bash
# Builds one VoicePad Coder project on this Mac and installs it on the phone.
#
#   scripts/coder-local-build.sh <slug>
#
# The app exports the project to the phone's shared folder as
# exports/<slug>.tar.gz ("Build > Build on this Mac"); this pulls it, builds a
# release APK with the same keystore CI uses, and installs it over the old one.
#
# Signing: set the same four values the GitHub workflows use, either in the
# environment or in ~/.voicepad-coder/keystore.env:
#
#   VP_KEYSTORE_PATH=/path/to/release.jks
#   VP_KEYSTORE_PASSWORD=…
#   VP_KEY_ALIAS=…
#   VP_KEY_PASSWORD=…
#
# Without them the APK is debug-signed: it installs fine the first time, but a
# later CI build (release-signed) of the same app can't install over it.
set -euo pipefail

SLUG="${1:?usage: coder-local-build.sh <slug>}"
SHARED="${CODER_SHARED:-/sdcard/Documents/VoicePadCoder}"
WORK="${CODER_BUILD_DIR:-$HOME/.voicepad-coder-build}"
JAVA="${VOICEPAD_JAVA_HOME:-/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home}"
ANDROID_SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB=(adb)
[ -n "${ANDROID_SERIAL:-}" ] && ADB+=( -s "$ANDROID_SERIAL" )

[ -f "$HOME/.voicepad-coder/keystore.env" ] && . "$HOME/.voicepad-coder/keystore.env"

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

if [ -n "${VP_KEYSTORE_PATH:-}" ]; then
  echo "== signing with $VP_KEYSTORE_PATH"
else
  echo "== no keystore: debug-signed (first install only)"
fi

echo "== building (versionCode $VP_VERSION_CODE)"
./gradlew assembleRelease --no-daemon

APK="app/build/outputs/apk/release/app-release.apk"
[ -f "$APK" ] || { echo "no APK at $APK" >&2; exit 1; }

echo "== installing"
"${ADB[@]}" install -r "$APK"
echo "== done: $WORK/$SLUG/$APK"
