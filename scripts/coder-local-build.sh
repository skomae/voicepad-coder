#!/usr/bin/env bash
# Builds one VoicePad Coder project on this Mac and hands the APK to the phone.
#
#   scripts/coder-local-build.sh <slug>
#
# The app exports the project to the phone's shared folder as
# exports/<slug>.tar.gz ("Build > Build on this Mac"); this pulls it, builds an
# *unsigned* release APK, and copies it back to
# apk/<slug>-<versionCode>.apk. Tap Install on the project card: the phone signs
# the APK with its own key (the only one that exists) and updates the app in
# place. Nothing here installs or uninstalls anything.
#
# There is no keystore to configure: CI uploads unsigned APKs too, and the phone
# signs both, so a CI build and a local build replace each other.
set -euo pipefail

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

echo "== building unsigned release (versionCode $VP_VERSION_CODE)"
./gradlew assembleRelease --no-daemon

APK="app/build/outputs/apk/release/app-release-unsigned.apk"
[ -f "$APK" ] || { echo "no unsigned APK at $APK" >&2; exit 1; }

DEST="$SHARED/apk/$SLUG-$VP_VERSION_CODE.apk"
echo "== copying to the phone: $DEST"
"${ADB[@]}" shell mkdir -p "$SHARED/apk"
"${ADB[@]}" push "$APK" "$DEST"

echo "== built $WORK/$SLUG/$APK"
echo "== VoicePad Coder will sign $DEST with the phone's key and install it in place."
echo "== Open VoicePad Coder → the app's card → Install (reopen the screen if it was already open)."
