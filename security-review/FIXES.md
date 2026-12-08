# Hearth 0.1.1 — overlay fix and Bluetooth rerun investigation

## Outcome

- H-01's obscured-touch approval path is fixed in **0.1.1 / versionCode 2**.
- A signed, non-debuggable APK is available at `dist/Hearth-0.1.1.apk`, using the existing local signing key. Update **both** phones. The 0.1.0 artifacts and original review evidence are retained as historical baselines.
- The signed 0.1.1 app passed **32 Bluetooth E2E assertions across two consecutive rounds**, then **16 more after a cold emulator restart** with startup readiness checks.
- The failed reruns were investigated without changing Noise, using insecure RFCOMM, skipping pairing, weakening code comparison, or adding retries to failed cryptographic sessions.

This is a patch-author validation, not a new independent audit. Physical phones/OEMs remain untested.

## H-01 remediation

`app/src/main/java/house/hearth/SecureUi.java` applies protection to **every Activity/dialog window** before it can accept interaction:

1. Retain `FLAG_SECURE`; explicitly apply it to dialogs too.
2. On Android 12/API 31+, declare the normal `HIDE_OVERLAY_WINDOWS` permission and request `Window.setHideOverlayWindows(true)`.
3. On all supported versions, intercept touch dispatch at the Window callback, before dialog buttons or Activity child views see it. Reject `FLAG_WINDOW_IS_OBSCURED` and, on API 29+, `FLAG_WINDOW_IS_PARTIALLY_OBSCURED`.
4. Cancel a press if an overlay appears mid-gesture. Suppress the rest of that gesture even if the overlay disappears before UP. A fresh clean gesture is allowed normally.
5. Forward other Window callbacks normally, without production reflection or third-party dependencies.

Every app-owned AlertDialog now goes through `SecureUi.show()`. Protecting only the Activity would leave a dialog's separate window unguarded.

### Reproduction, control, and regression results

- **API 35 / Android 15:** a real third-party TYPE_APPLICATION_OVERLAY window is created, but the protected app windows force it hidden. An actually unobscured approval still succeeds. **5 host assertions pass.**
- **API 30 / Android 11, unprotected test control:** the same visible 0.75-alpha overlay allows an approval through an ordinary unguarded dialog. **5 host assertions pass**, demonstrating the test can still reproduce the vulnerable property.
- **API 30, protected dialog:** the visible overlay's touch cannot approve. Removing the overlay and sending an identical touch succeeds. **6 host assertions pass.** Repeated after explicitly setting the emulated pointer type to finger: same result.
- Instrumentation tests cover fully/partially obscured events, a clean UP after an obscured DOWN, mid-gesture cancellation, clean recovery, the real dialog callback path, screenshot flags, and the Activity callback path.

The overlay host fixture is in the **test APK only**, with no Bluetooth session. It exercises the same production window-protection helper and real OS/touch-device path. It does not pretend to establish a cryptographic session. The API 30 unprotected control deliberately omits protection in a test-only dialog; production has no such switch.

Reproduce after installing the debug app/test APK and building the separate review-only overlay APK:

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
./gradlew -p security-review/poc/overlay assembleDebug
ADB=/path/to/adb python3 scripts/overlay_regression.py emulator-5558 \
  --unprotected-control --output dist/overlay-api30-control
ADB=/path/to/adb python3 scripts/overlay_regression.py emulator-5558 \
  --output dist/overlay-api30-protected
# A separate API 35 emulator with debug app/test APK installed:
ADB=/path/to/adb python3 scripts/overlay_regression.py emulator-5554 \
  --output dist/overlay-api35
```

No test package or test-only unprotected control is included in the signed release. Accessibility services, malicious keyboards, compromised OSs, and every possible non-touch deception are not solved by these mitigations.

## Failure investigation

### A. Cold-start request never reached the recipient

The original Android Bluetooth logs show **HCI_ERR_AUTH_FAILURE** and BOND_BONDING → BOND_NONE **before Hearth's Noise handshake**. Saved emulator pairings were inconsistent: one side lacked the valid peer bond while the other retained old aliases. Forgetting the stale pairing in Android Settings and completing fresh system pairing restored the connection.

Most importantly, **the original 0.1.0 APK then passed its original 14-assertion E2E script unchanged**. This isolates that failure from the overlay patch and from a need to downgrade the transport. Extra self-address aliases can remain in netsim even alongside a working peer bond; the new harness logs them as a warning rather than declaring every such entry broken or deleting pairings automatically.

The revised harness:

- Selects the target by its emulator/runtime Bluetooth address, not the first of multiple identical `sdk_gphone` names.
- Polls pairing UI on both phones rather than checking one phone only once. It verifies matching system pairing numbers before approving them.
- Allows a single explicit request retry **only after both system pairing approvals completed**, because Android can finish pairing after its initial socket attempt times out. It does not auto-retry authentication/protocol failures.
- Captures pairing/transport diagnostics separately from UI/input failures.

The app's disconnect message now explains completing pairing/retrying and forgetting/re-pairing after repeated Android pairing errors. It never silently removes a user's system pairings.

### B. Verified chat, but expected message missing

The strengthened harness reproduced a failure at **text entry before Send**: the EditText did not contain the injected phrase, so there was no message for Bluetooth to deliver.

`dumpsys input_method` identified the active Gboard editor as **`accessoryInputMode=stylus`**, with a stylus tool type and a handwriting input surface. The earlier raw emulator touch probes had left the long-lived IME in this mode. Resetting the emulator's handwriting setting/IME restored exact text entry and subsequent delivery **without restarting Hearth or reconnecting that chat**. Before/after IME dumps and the failed input-stage trace are retained.

The historical partial-`Tea` attempt did not have a complete contemporaneous IME dump, so its exact past state cannot be proved retrospectively. The same class of entry failure was reproduced and isolated; no encrypted-transport loss was demonstrated by that attempt.

The harness now:

- Temporarily disables stylus handwriting **only on disposable emulators**, restarts Gboard when applicable, and restores the prior setting in `finally`.
- Uses explicit finger tool type and releases pointer pressure in raw overlay-probe input.
- Requires a fresh UI dump, never a stale XML file after UIAutomator's misleading zero-exit idle failure.
- Waits for focused/stable editor and button geometry through IME/insets changes.
- Asserts the **entire exact draft** before tapping Send; a partial draft is classified as `text-entry-exact`, not Bluetooth delivery loss.
- Checks each receipt against its own message bubble rather than accepting an old “Delivered” label.

There is **no production setting that disables the user's handwriting keyboard**. A related app UX fix keeps the editor enabled during send and clears only the submitted draft immediately. A later Sent callback cannot erase a newer draft. The stable test view ID has saving/autofill explicitly disabled so no new draft-persistence path is introduced.

### C. Additional test-setup failures found while validating the fixes

An immediate cold-start automation attempt ran before emulator storage was ready. The harness now waits for boot completion, user 0 unlocked state, and a successful test-file write/removal before using UIAutomator. An initially attempted `cmd user is-user-unlocked` command was unsupported on this image; the final implementation uses the actual `dumpsys user` state instead. The eventual cold-start E2E run passed all 16 assertions.

The API 30 input dump format also differs from API 35 (visibility is shown without an alpha field). The overlay harness now verifies visibility in the correct format and obtains alpha from WindowManager on that platform. These were harness setup/compatibility errors, not silently reported as product passes.

## Validation record

| Check | Result |
|---|---|
| Original 0.1.0 E2E after fresh pairing | 14 assertions pass |
| Current core JUnit methods / published vectors | 27 / 480 pass |
| Additional adversarial current-core harness | 136 assertions pass |
| Android smoke + guarded-window/draft regressions, API 35 | 38 assertions pass |
| Same smoke suite, API 30 | 42 assertions pass (permission enumeration differs by OS) |
| Actual overlay host tests | API 35: 5; API 30 control: 5; API 30 protected: 6 pass |
| Signed 0.1.1 Bluetooth E2E, two consecutive rounds | 32 assertions pass |
| Signed 0.1.1 E2E after cold restart/readiness | 16 assertions pass |
| Python harness unit regressions | 7 tests pass |
| Debug/release lint and APK signing | Pass; same signing key as 0.1.0 |
| Post-patch local Java/JVM scan | 123 applicable rules, 42 files, 0 errors; same 5 triaged warnings |
| Final API 30/35 smoke/overlay crash buffers | Empty |
| Physical phones / independent human audit | Not performed |

The post-patch scanner run was local/network-isolated and limited to official Java/Android and Trail of Bits JVM rules over app/core production files; it is narrower than the original full/generic scan. Its five warnings are the same launcher-export/custom-digest notices triaged in REPORT.md, not five newly demonstrated vulnerabilities. Both installed API 35 APKs were hash-checked against the tested signed artifact; production core/Noise source bytes are unchanged.

Evidence is under `security-review/fix-evidence/`. Key files: `baseline-e2e-repaired-pairing.log`, `before-pairing-*.log`, `ime-stylus-before.txt`, `ime-stylus-after.txt`, `overlay-api*.log`, `smoke-*.log`, `release-two-rounds-fixed.log`, `release-after-coldboot-ready.log`, and `adversarial-current-core.log`. Earlier failed attempts are retained separately. The original review snapshot/evidence remains a historical 0.1.0 record.
