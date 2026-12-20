#!/bin/sh
set -eu
: "${ANDROID_HOME:?Set ANDROID_HOME}"
tools="$ANDROID_HOME/build-tools/35.0.0"
keys=${KADR_SIGNING_DIR:-.signing}
version=$(awk -F"'" '/^[[:space:]]*versionName /{print $2}' app/build.gradle)
[ -n "$version" ] && [ "$version" = "${1-$version}" ] || { echo "Version mismatch" >&2; exit 1; }
mkdir -p dist
file="dist/Kadr-$version.apk"
tmp=$(mktemp -d)
trap 'rm -f "$tmp/signed.apk" "$tmp/signed.apk.idsig"; rmdir "$tmp"' EXIT
"$tools/apksigner" sign --ks "$keys/frame.p12" --ks-key-alias frame \
    --ks-pass "file:$keys/password" --out "$tmp/signed.apk" app/build/outputs/apk/release/app-release-unsigned.apk
./scripts/verify-apk.sh "$tmp/signed.apk" "$version"
mv "$tmp/signed.apk" "$file"
shasum -a 256 "$file" > "$file.sha256"
