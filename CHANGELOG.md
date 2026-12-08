# Changelog

## 0.3.1 (rebranded to F1rth)

- Rebranded from **Hearth** to **F1rth** (`app.f1rth`), updated wave-inspired app/notification icons, protocol domain labels (`F1rth/...`), and prepared repository hygiene for GitHub.
- Removed hardcoded local paths from `scripts/ble_e2e.py` and excluded local review logs, sessions, snapshots, and build artifacts via `.gitignore`.
- Note: changing the application ID (`house.hearth` → `app.f1rth`) and protocol labels creates a clean, separate installation that does not communicate with older Hearth builds.

## 0.3.1 (versionCode 5) — security-review fixes

- Restore periodic BLE discovery after early outgoing connection failures; shorten failed metadata-probe backoff.
- Separate sender/receiver crypto locks so blocking BLE writes do not block inbound state processing. Handle heartbeat replies and receipts without waiting behind outgoing I/O; preserve Sent-before-Delivered ordering and isolate heartbeat timer generations.
- Give exact verified composite-key possession priority over untrusted radio-locator history; identify the conflicting contact in key-change warnings. Evict only LRU unverified contacts at capacity, never verified pins.
- Cancel pending requests and unfinished handshakes on availability Stop/expiry; reject late acceptance. Preserve intentionally separate ready foreground chat lifetime.
- Retire/recreate responder GATT server registrations with distinct callback generations; reject old completion/RX/CLOSE callbacks. Keep the safe teardown barrier and explain transient busy state in the UI.
- Bound handshake read inactivity, strictly sequence authenticated receipts, role-sequence large signed HELLO introductions, and avoid duplicate cancellation UI resets.
- Start the service from the visible Activity normally, promoting only after prerequisite checks, so denied starts can fail closed. Mark legacy location hardware features optional; retain protected Bluetooth-broadcast delivery semantics.
- Add core and native review regressions, callback injection, notification-denied startup checks and repeated signed-release BLE validation. No PQ-suite downgrade or v3 identity reset; old artifacts/reports are preserved.
- Independent crypto audit and real-phone/OEM acceptance remain outstanding. Full disposition: `security-review/0.3.1/FIXES.md`.

## 0.3.0 (versionCode 4) — hybrid-PQ experimental

- Mandate fresh X-Wing key establishment: final ML-KEM-768 plus X25519 with the specified SHA3-256 combiner, implemented by pinned Bouncy Castle 1.87.
- Feed its secret into the unmodified Noise-Java legacy NoisePSK XX extension; bind the complete KEM exchange to a versioned prologue. No classical fallback.
- Add ML-DSA-65 transcript/role/key/handle identity signatures and full composite identity-digest pins. A valid encrypted introduction with a forged PQ signature is rejected before chat consent/trust.
- Bind the full displayed verification code to both PQ public identities. Keep explicit human verification/unverified distinction: PQ encryption does not prove who a new person is.
- Use a new v3 encrypted identity/contact namespace; leave old records intact but do not silently promote classical-only trusted contacts. Both phones must update and verify new hybrid identities once.
- Version BLE discovery/information for v3; keep the approved UI and foreground-only ephemeral chats. Show hybrid-PQ connection status.
- Vendor/hash-check the runtime crypto JAR and include license/provenance. Add three published X-Wing vectors and KEM/signature/tamper/downgrade regression tests.
- 48 JVM methods, 124 Android smoke, 21 lifecycle assertions and two 31-check signed BLE runs pass. No independent audit, actual-phone acceptance, FIPS certification, Double Ratchet or quantum-proof claim.

## 0.2.0 (versionCode 3) — experimental local update

- Implement the approved warm ivory/forest UI, soft cards/bubbles, stable rounded composer, full-code verification sheets, and system/light/dark appearance.
- Replace generic Bluetooth Classic discovery/transport with Hearth-filtered BLE advertising, bounded metadata discovery, and acknowledged GATT streams. **Update both phones; no 0.1.x fallback.**
- Add explicitly started 15/30/60-minute Nearby mode, visible Stop notification, optional generic arrival alerts, bounded CPU wake lease, and no boot/sticky restart. Android 10–11 background discovery requires background Location permission; no position queries.
- Add persistent X25519 identities and Keystore-encrypted local public-key contacts. Verified keys reconnect automatically after request consent; explicit first-use unverified chats remain visibly unverified. Changed keys at known locators block messaging.
- Keep in-person/independent-channel full 128-bit verification available, including later promotion of an unverified session. Reject noncanonical/low-order remote public keys.
- Version Noise prologue/records, encrypt introductions, add explicit logical close and authenticated liveness pings, retain/renew advertising sets, and refresh private addresses by public discovery token before connecting.
- Preserve screenshot/overlay protection, no saved chat history, foreground-only chats, no Internet permission, and bounded I/O/UI state.
- **No post-quantum upgrade, independent audit, or physical-phone acceptance claim.** See TESTING.md for executed checks and failures that informed the fixes.

## 0.1.1 (versionCode 2)

- Fix H-01: hide third-party overlays on Android 12+ and reject fully/partially obscured touch gestures at Activity and dialog windows. Cancel a press when obscuration appears mid-gesture.
- Apply screenshot protection explicitly to dialog windows, before display.
- Keep the message editor/keyboard alive during sending; never erase a newer draft in a Sent callback. Disable saved-view-state/autofill for the stable editor ID.
- Improve interrupted-pairing guidance and ignore obsolete discovery-completion status during a new scan.
- Diagnose failed review reruns: inconsistent native emulator pairing and reproduced Gboard handwriting-mode text injection, not a demonstrated encrypted-transport fault.
- Harden emulator test setup, pairing polling, fresh UI snapshots, exact text entry, message-specific receipts, and restoration of temporary handwriting settings.
- Add real overlay controls on Android 11/15, gesture/draft regressions, harness unit tests, repeated signed-release Bluetooth runs, and a cold-start run.
- Preserve 0.1.0 artifacts; publish a separately versioned APK/source archive using the original local signing key.

## 0.1.0 (versionCode 1)

Initial Android-only, foreground, text-only direct Bluetooth messenger. See the historical review in `security-review/REPORT.md` and current patch validation in `security-review/FIXES.md`. No independent human audit has been performed.
