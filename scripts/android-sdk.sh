#!/usr/bin/env bash
set -euo pipefail

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}
missing=()
for package in "$@"; do
    case "$package" in
        'platforms;android-35') test -s "$sdk/platforms/android-35/android.jar" || missing+=("$package") ;;
        'build-tools;35.0.0') test -x "$sdk/build-tools/35.0.0/aapt" && test -x "$sdk/build-tools/35.0.0/apksigner" || missing+=("$package") ;;
        *) echo "Unsupported Android SDK package $package" >&2; exit 1 ;;
    esac
done
if (( ${#missing[@]} )); then
    manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
    if [[ ! -x "$manager" ]]; then
        manager=$(command -v sdkmanager || true)
    fi
    if [[ ! -x "$manager" ]]; then
        echo "Android command line tools missing under $sdk" >&2
        exit 1
    fi
    "$manager" --sdk_root="$sdk" "${missing[@]}"
fi
if [[ -n "${GITHUB_ENV:-}" ]]; then
    echo "ANDROID_HOME=$sdk" >> "$GITHUB_ENV"
fi
