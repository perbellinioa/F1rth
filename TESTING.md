# Validation and acceptance — 0.3.1 hybrid-PQ review fixes

This experimental build fixes source-backed findings from Gemini 4 Argon / MAI Code 2 reviews of 0.3.0. Their original reports remain unchanged; **they are AI source reviews, not independent human audits and not a re-review of this patch**. Full disposition: [security-review/0.3.1/FIXES.md](security-review/0.3.1/FIXES.md).

Build environment: JDK 17, Gradle 8.11.1, AGP 8.9.2, platform/build-tools 35, pinned BC 1.87. Android checks run on disposable API-35 x86_64 emulators. No personal phone was attached during this update.

## Current checks

| Check | Result |
|---|---|
| Debug, signed non-debuggable release, Android test assembly | Pass |
| Debug/release lint | Pass, no API-error baseline added |
| Exact BC JAR integrity | Hash checked before compilation |
| JVM suite | **58 methods**, zero failures, including **10 new review regressions** |
| Published Noise vectors | **480**, pass |
| Published X-Wing known-answer vectors | **3**, exact encodings/ciphertext/shared secret, pass |
| Python harness unit tests | **14**, pass |
| Native crypto/UI/privacy/identity/stream tests, API 35 | **142 assertions**, pass, including **18 review regressions** |
| Nearby lifecycle/notifications/CPU lease, API 35 | **21 assertions**, pass |
| Fresh-install notification-denied normal service start, API 35 | Pass; inactive/no CPU lease/alive through 15 seconds |
| Signed-release normal-UI BLE | Two complete final-code runs of **31 checks each**; pass |
| Final signing/manifest/source audit | Same local certificate as 0.3.0; no INTERNET permission; non-debuggable; signing material/caches excluded from source archive |
| Final native and passing radio crash buffers | No app crashes recorded |
| Actual-phone/OEM/range/battery/full-duration timers | **Not executed** |
| New real third-party overlay-host test / accessibility acceptance | **Not executed**; existing guarded Activity/dialog checks still pass |
| Independent human crypto/application/side-channel audit | **Not executed** |

Do not treat these results as proof of the custom X-Wing → legacy NoisePSK XX → ML-DSA protocol composition or as production/sensitive-use approval.

## What the regression checks cover

### Core protocol / concurrency / trust

The original PQ tests retain mandatory KEM/signature enforcement, no classical fallback, low-order/noncanonical key rejection, exact known-answer bytes, signature transcript/role/key/handle binding, composite pinning, fresh sessions, mutual consent, strict UTF-8/length/sequence checks, tamper/replay, and forged-introduction rejection.

New `ReviewRegressionTest` methods:

- Hold a real encrypted stream's output at a latch: incoming text and PONG still complete instead of blocking on the old whole-channel monitor.
- Answer sequentially parsed PINGs later, retaining duplicate/skipped-reply rejection. Conforming stock peers still send only one outstanding ping.
- Reject duplicate/out-of-order authenticated ACKs and disallow reusing a failed channel. Ciphertext replay remains separately AEAD-rejected.
- Ensure an unusually early ACK never posts Delivered before Sent.
- Ensure a PONG processed before timeout arming, or an old timer generation, cannot expire the next heartbeat; timer cancellation does not require the writer to run.
- Give exact verified composite-key continuity priority over reused/unverified address history; unknown keys at remembered locators still block and identify the conflicting record.
- At 64 contacts, evict only oldest unverified records; never implicitly remove verified pins. An all-verified full list retains existing contacts and reports capacity explicitly.

These are deterministic examples/invariants, not a proof of freedom from all scheduling or side-channel issues.

### Native callback injection and lifetime

`ReviewRegressionChecks`, included in the smoke runner, injects a completion already queued from a retired server registration while a new same-device pipe has a pending write. It must not acknowledge the new future; the current callback must. An old registration's CLOSE must not close the new pipe. This exercises the actual callback generation guards, not a fabricated operation ID Android does not supply.

It also checks failed-connect recovery scheduling/timeout cancellation, short failed-probe backoff, idle handshake read deadline, visible pending request/dialog cancellation on Stop, late Accept refusal, the actual scheduled expiry callback, and the intentional distinction that an already-ready foreground chat can survive stopping discovery until explicitly ended.

The ready-chat policy check uses injected state to isolate service lifetime; actual crypto/radio is tested separately. Physical server disconnect events remain deliberately insufficient to kill a conversation because metadata and chat can share LE state. Handshake idle/total deadlines and authenticated ready-session liveness bound teardown.

The original native checks still run the real KEM/Noise/ML-DSA implementation using in-process streams, Unicode/receipts, persisted identity/store behavior, protected Activity/dialog gestures, screenshots/backup/no-Internet declarations, draft/autofill exclusion and 700-character native editor retention, latest-200 eviction and stale-scroll cleanup.

### Lifecycle and rejected startup

Normal lifecycle assertions verify explicit timed foreground availability, generic private arrival/ongoing notices, no automatic boot/sticky start, CPU lease acquisition/release, detach behavior, Stop action and the scheduled expiry callback. They **do not wait a full 15/30/60 minutes**.

The separate `DeniedNearbyRunner` runs with runtime POST_NOTIFICATIONS genuinely not granted on a fresh debug emulator installation. It follows the new production launch path (`startService` from a foreground Activity, promotion only after checks) and verifies inactive/no CPU lease/survival for 15 seconds. This does not claim exhaustive behavior across all OEMs/older OS versions.

An earlier attempt to simulate denial via the app-op alone did not actually revoke notification permission on this API-35 image. Its failed precondition is retained as a failed test setup, not counted as a pass.

### Normal-UI signed-release BLE

`scripts/ble_e2e.py` drives two signed 0.3.1 APKs using Android BLE APIs through emulator radio simulation, Wi-Fi/data disabled. Each full run checks 31 items: opt-in availability, filtered discovery, request/accept, complete matching codes, one-sided consent blocking, explicit unverified chat, bidirectional text and message-specific receipts, fragmentation, background chat clearing/discovery continuation, manual verification, persistent verified reconnects, cancel/decline, fresh ephemeral sessions, process-stop cleanup, recovery, explicit End and Stop.

Every handshake carries the ~5.3 KiB signed introductions through the real emulated GATT stream, now role-sequenced. A maximum-sized user message is tested in the core, not claimed end-to-end on physical radios.

## Evidence and failed attempts

Versioned evidence lives in `build/validation-0.3.1/` and is packaged separately as `dist/F1rth-validation-0.3.1.zip` with a summary/hash/certificate. Final-code radio runs: `ble-e2e-final/` and `ble-e2e-repeat-final/`. Native evidence: `smoke-api35-final.txt`, `lifecycle-api35-final.txt`, `denied-notifications-api35.txt`, and corresponding crash buffers.

Failed earlier attempts are retained, not counted as full passes. Initial radio setup encountered cold-boot System UI/Digital Wellbeing ANR dialogs; the unresponsive system app was explicitly closed/restarted only on the disposable emulator. The actual F1rth smoke/radio crash buffers for final tests are checked separately.

0.3.0 artifacts, reviews and source/validation archives remain historical. Do not apply a review's raw severity label or suggested patch without checking the source/platform context; the fixes record explicitly qualifies nonconforming PINGs, generic disconnect events, receiver export flags, and already-ready chat lifetime.

## Reproduce

Build/JVM/harness/lint/package:

```sh
./scripts/build-local.sh
```

Device tests are separate. On a **disposable emulator**, build/install the debug app/test APK and grant Bluetooth/notification permissions before:

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w io.github.perbellinioa.f1rth.test/app.f1rth.SmokeRunner
```

Select the lifecycle or notification-denied runner explicitly:

```sh
./gradlew :app:assembleDebugAndroidTest -Pf1rthTestRunner=app.f1rth.NearbyLifecycleRunner
# Install test APK, then run io.github.perbellinioa.f1rth.test/app.f1rth.NearbyLifecycleRunner
./gradlew :app:assembleDebugAndroidTest -Pf1rthTestRunner=app.f1rth.DeniedNearbyRunner
# Denied runner needs a fresh target install with Bluetooth granted, notifications NOT granted.
# Install test APK, then run io.github.perbellinioa.f1rth.test/app.f1rth.DeniedNearbyRunner
./gradlew :app:assembleDebugAndroidTest # restore the default SmokeRunner APK
```

The debug key differs from the release key. Do not uninstall a personal phone's app to satisfy test signing: that erases its local identities/contacts. The denied-start fresh-install setup is for disposable emulators only.

Signed-release BLE:

```sh
python3 scripts/ble_e2e.py emulator-5554 emulator-5556 --output build/validation-0.3.1/ble-e2e
```

**Never run the harness on personal phones.** It checks both targets as emulators before mutations/evidence, deliberately clears app data, can replace an incompatible debug installation, grants permissions, disables emulator Wi-Fi/data, and temporarily normalizes/restores handwriting state. The historical Classic script is not v3 acceptance.

## Required two-physical-phone acceptance

Use the same **0.3.1** APK on both phones, preferably different OS/OEMs. Upgrading 0.3.0 retains v3 hybrid identities; upgrading older classical builds needs initial hybrid verification. Do not tick these based on emulator runs.

- [ ] Both phones support BLE advertising/central/peripheral roles; denied/permanently denied Bluetooth/notification/channel paths are clear.
- [ ] Legacy Location switch/permission and Android 10–11 background Location permission work without coordinate queries.
- [ ] Discovery is opt-in, v3-only, and recovers after service discovery/MTU/subscription/range failures; probe/token/address rotation works.
- [ ] Stopping/expiring availability cancels unfinished requests/handshakes and dismisses obsolete dialogs; late Accept cannot revive them.
- [ ] Ready chats may survive stopping discovery, but Home/app switch/rotation/lock/explicit End still clear them with bounded peer detection.
- [ ] All eight groups are compared for new verification; one approval alone has no composer. Unverified first use stays visibly unverified.
- [ ] Verified composite keys reconnect after consent without repeated code comparison; reused locators cannot defeat a valid verified key; unknown conflicting keys are blocked with the correct remembered record named.
- [ ] No older-protocol/classical-only fallback; new/reinstalled keys never gain trust through a handle.
- [ ] Wi-Fi/data off: multiline/Unicode/emoji/4,096-byte messages, rapid bidirectional sending and correct receipts work without false heartbeat timeouts or erased drafts.
- [ ] Real device/controller delayed callbacks, close/reconnect, metadata overlap, subscription failures and busy teardown recover without stale completion or session UI callbacks.
- [ ] Actual 15/30/60-minute windows, CPU lease/notification Stop/task removal/force-stop/reboot behavior and battery cost are acceptable under doze/OEM restrictions.
- [ ] No background message storage/delivery; only explicitly opted-in discovery can continue while another app/screen-off is used.
- [ ] Screenshots/recordings/recents and actual third-party overlay taps remain blocked on Activity/dialog windows.
- [ ] Small display, large text, light/dark/system appearance, navigation and keyboard leave all controls/code groups usable.

Independent review of protocol composition, storage/migration, Java side channels, failure-state cleanup and Android/BLE lifetime remains outstanding. This patch is not sensitive-use approval.
