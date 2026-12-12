#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-$HOME/.local/share/android-dev/jdk-17.0.21+9}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/.local/share/android-dev/sdk}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
[[ -x "$JAVA_HOME/bin/java" ]] || { echo 'Set JAVA_HOME to a JDK 17 installation.' >&2; exit 1; }
python3 -m unittest discover -s scripts -p 'test_*.py'
./gradlew :core:test :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:bundleRelease --console=plain
if [[ ! -f app/build/outputs/apk/release/app-release.apk ]]; then
  printf '\nDebug build & checks succeeded: %s/app/build/outputs/apk/debug/app-debug.apk\n' "$PWD"
  printf 'Signed release APK/AAB skipped (signing.properties not configured; see README.md).\n'
  exit 0
fi
mkdir -p dist
VERSION="$(python3 -c 'import json; print(json.load(open("app/build/outputs/apk/release/output-metadata.json"))["elements"][0]["versionName"])')"
APK="dist/F1rth-$VERSION.apk"
AAB="dist/F1rth-$VERSION.aab"
cp app/build/outputs/apk/release/app-release.apk "$APK"
cp app/build/outputs/bundle/release/app-release.aab "$AAB"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$APK" > "dist/signing-certificate-$VERSION.txt"
python3 scripts/package_source.py "$VERSION"
(cd dist && sha256sum "F1rth-$VERSION.apk" "F1rth-$VERSION.aab" "F1rth-source-$VERSION.zip" > "SHA256SUMS-$VERSION")
printf '\nInstallable release APK: %s/%s\n' "$PWD" "$APK"
printf 'Play Store release AAB:  %s/%s\n' "$PWD" "$AAB"
