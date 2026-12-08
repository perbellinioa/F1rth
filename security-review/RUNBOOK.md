# Reproduce the local review

> This runbook describes the historical **0.1.0** review. For **0.1.1** patch validation, use [FIXES.md](FIXES.md), `scripts/overlay_regression.py`, and the strengthened Bluetooth E2E harness. The raw touch helper now explicitly uses finger type and releases pressure; E2E setup temporarily normalizes/restores emulator handwriting state.

All tests are local. Do not use the overlay probe on a personal phone. Do not point scanners at `.signing/`, `signing.properties`, or your home directory. Production source and the signed release should remain unchanged.

## Baseline

`evidence/source-manifest.json` hashes the original 74 source-archive entries. `evidence/artifact-sha256.json` identifies the release and source archive. `snapshot/Hearth/` is the extracted baseline, not a newly generated release.

Original tests/lint (use JDK 17 and SDK 35):

```sh
export JAVA_HOME="$HOME/.local/share/android-dev/jdk-17.0.21+9"
export ANDROID_HOME="$HOME/.local/share/android-dev/sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
bash security-review/snapshot/Hearth/gradlew \
  -p security-review/snapshot/Hearth --offline \
  :core:test :app:lintDebug :app:lintRelease --console=plain
```

Python ZIP extraction does not preserve the executable bit; invoking the wrapper with `bash` avoids modifying snapshot file content. `--offline` requires the dependencies already cached by the original build.

## New adversarial harness

From the project root:

```sh
REVIEW="$PWD/security-review"
mkdir -p "$REVIEW/evidence/classes"
find "$REVIEW/snapshot/Hearth/core/src/main/java" -name '*.java' > "$REVIEW/evidence/compile-sources.txt"
"$JAVA_HOME/bin/javac" -d "$REVIEW/evidence/classes" \
  @"$REVIEW/evidence/compile-sources.txt" "$REVIEW/poc/ReviewProbe.java"
unshare -Urn sh -c 'ip link set lo up; exec "$1" -cp "$2" ReviewProbe' \
  sh "$JAVA_HOME/bin/java" "$REVIEW/evidence/classes"
```

Expected: `SUMMARY 136 review checks passed`. Loopback sockets connect two channels within one JVM; this does not fuzz Android's Bluetooth stack. The unshared namespace has no external network.

## Local Semgrep

The reviewed invocation used Semgrep OSS 1.182.0 and cloned only the official Semgrep/Trail of Bits rules. Pin exact commits listed in REPORT.md. Do not enable Guardian/cloud scanning or replace this command with `semgrep ci`.

```sh
unshare -Urn env -u SEMGREP_APP_TOKEN \
  HOME=/tmp/hearth-scan-home SEMGREP_SEND_METRICS=off SEMGREP_ENABLE_VERSION_CHECK=0 \
  /tmp/hearth-review-tools/bin/semgrep scan \
  --oss-only --metrics=off --disable-version-check --no-git-ignore \
  --config /tmp/hearth-semgrep-rules/java \
  --config /tmp/hearth-semgrep-rules/generic \
  --config /tmp/hearth-tob-rules/jvm \
  --config /tmp/hearth-tob-rules/generic \
  --exclude '**/src/test/**' --exclude '**/src/androidTest/**' \
  --json "$PWD/security-review/snapshot/Hearth"
```

Tools/rules under `/tmp` are temporary and may not survive reboot. Recreate a virtual environment and install `semgrep==1.182.0` if needed; check official repository ownership/pins before cloning. Network is needed to download tools/rules but **not during this scan**. Do not assume a missing `/tmp` install means a scan passed.

## H-01 overlay proof — disposable emulators only

Use the original signed release on two emulators. The probe is a separate APK; do not recompile/remove Hearth's FLAG_SECURE.

```sh
./gradlew -p security-review/poc/overlay --offline assembleDebug
adb -s emulator-5554 install -r \
  security-review/poc/overlay/build/outputs/apk/debug/HearthReviewOverlay-debug.apk
adb -s emulator-5554 shell appops set \
  house.hearth.review.overlay SYSTEM_ALERT_WINDOW allow
adb -s emulator-5554 shell appops get \
  house.hearth.review.overlay SYSTEM_ALERT_WINDOW
```

Start an ordinary Hearth chat request and accept it on the second emulator. Stop at **Verify your private connection**. Record the real approval button's bounds first. On the tested 1080×2400 portrait emulator, its center was `(772,1659)`. Coordinates may differ on another screen or font setting.

Control: two 75%-opacity windows should trigger Android's combined-opacity protection:

```sh
adb -s emulator-5554 shell am start -n house.hearth.review.overlay/.MainActivity \
  --ef alpha 0.75 --ez second true
sleep 2
adb -s emulator-5554 shell dumpsys input > /tmp/overlay-control-input.txt
ADB=/path/to/adb python3 security-review/poc/native_tap.py emulator-5554 @772,1659
```

Check that the real verification dialog is still open. Then remove only the second window, leaving one overlay:

```sh
adb -s emulator-5554 shell am start -n house.hearth.review.overlay/.MainActivity \
  --ef alpha 0.75 --ez second false
sleep 2
adb -s emulator-5554 shell dumpsys input > /tmp/overlay-single-input.txt
ADB=/path/to/adb python3 security-review/poc/native_tap.py emulator-5554 @772,1659
```

Observed on the unpatched release: local approval succeeds under the single overlay. The other person has not approved, so the UI must remain at **Verified by you · waiting for the other person…**. Do not confuse this with mutual authentication or a complete MITM proof.

The input dump must actually contain the test UID's visible overlay window(s), with the expected alpha and `touchOcclusionMode=USE_OPACITY`. A missing window is a failed setup, not a vulnerability reproduction. Do not rely on requesting a single alpha of 0.95 as a negative control: this Android image capped it below the blocking threshold.

The helper feeds the emulated touch device through the emulator console, rather than assuming privileged shell tap injection faithfully tests occlusion. No Accessibility permission is granted to the probe app.

Always clean up:

```sh
adb -s emulator-5554 shell am force-stop house.hearth.review.overlay
adb -s emulator-5554 uninstall house.hearth.review.overlay
```

The test APK has no Internet permission and does not read Hearth's process, files, Bluetooth messages, or key state. Test it only on disposable QA devices.

## Interpreting failures

Preserve failed runs rather than replacing them with a clean summary. This review includes two failed full-radio E2E reruns and discarded overlay-control attempts; REPORT.md explains what they do and do not establish. A passing parser test or lint run does not resolve radio/UI reliability or certify security.
