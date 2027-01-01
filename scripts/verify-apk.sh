#!/bin/sh
set -eu
: "${ANDROID_HOME:?Set ANDROID_HOME}"
tools="$ANDROID_HOME/build-tools/35.0.0"
apk=${1:?Pass APK and version}
version=${2:?Missing version}
certificate=f994eb794eb624e314c9cc5314d1a963eca66e92ad67945888bcbf73ee49f80e
signers=$("$tools/apksigner" verify --print-certs "$apk")
actual=$(printf '%s\n' "$signers" | awk '/certificate SHA-256 digest:/ {print $NF}')
[ "$actual" = "$certificate" ] || { echo "Unexpected signing certificate" >&2; exit 1; }
info=$("$tools/aapt" dump badging "$apk")
printf '%s\n' "$info" | grep -F "package: name='dev.frame.rezka' " | grep -F "versionName='$version' "
if [ -n "${3:-}" ]; then
    printf '%s\n' "$info" | grep -F "package: name='dev.frame.rezka' " | grep -F "versionCode='$3' " >/dev/null
fi
if printf '%s\n' "$info" | grep -q '^application-debuggable'; then
    echo "Refusing debuggable APK" >&2
    exit 1
fi
