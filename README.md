# F1rth

[![CI](https://github.com/perbellinioa/F1rth/actions/workflows/ci.yml/badge.svg)](https://github.com/perbellinioa/F1rth/actions/workflows/ci.yml)
[![CodeQL](https://github.com/perbellinioa/F1rth/actions/workflows/codeql.yml/badge.svg)](https://github.com/perbellinioa/F1rth/actions/workflows/codeql.yml)
[![License: GPLv3](https://img.shields.io/github/license/perbellinioa/F1rth?label=License&color=2C634C)](LICENSE)
[![Last Commit](https://img.shields.io/github/last-commit/perbellinioa/F1rth?color=5e6b60)](https://github.com/perbellinioa/F1rth/commits/main)
[![Android](https://img.shields.io/badge/Android-12%2B%20%28API%2031%E2%80%9335%29-2C634C)](app/build.gradle)
[![Transport](https://img.shields.io/badge/Transport-BLE%20Direct%20%C2%B7%20No%20Internet-2C634C)](SECURITY.md)
[![Crypto](https://img.shields.io/badge/Crypto-X--Wing%20%2B%20ML--DSA--65%20%28experimental%29-a2593c)](SECURITY.md)

A small native Android messenger for **direct, one-to-one Bluetooth chats**. No accounts, Internet permission, backend, mesh, relaying, groups, analytics or runtime downloads.

![F1rth screens: Nearby discovery, 8-group security-code verification, and verified hybrid-PQ Bluetooth chat](screenshots/overview.png)

## Current local build: 0.3.1 — review fixes, hybrid-PQ experimental

0.3.1 fixes the source-backed Gemini 4 Argon / MAI Code 2 review findings: failed-connection discovery recovery, nonblocking inbound crypto/liveness processing, callback-generation isolation, pending-request expiry, and verified-key precedence over untrusted radio history. Full details and disposition of lower-confidence suggestions: [review fix record](security-review/0.3.1/FIXES.md).

The hybrid v3 wire suite and encrypted v3 identity namespace are unchanged; upgrading from 0.3.0 preserves your hybrid identity/contacts. Update both phones to receive the fixes. Original 0.3.0 artifacts/reports remain intact.

This update keeps the approved warm UI/Nearby mode and adds:

- **X-Wing:** fresh hybrid **ML-KEM-768 + X25519** key establishment.
- **ML-DSA-65 identity signatures:** verified contacts are pinned to both their classical and PQ public identities, not only the old quantum-vulnerable X25519 key.
- Pinned **Bouncy Castle 1.87** lightweight crypto implementation, with build-time JAR checksum enforcement.
- Mandatory versioned PQ exchange/signature checks, with **no classical fallback**.

**Not independently audited or “quantum-proof.”** F1rth's custom integration of X-Wing, the pinned library's legacy NoisePSK XX extension, signed identities, BLE and Android storage still needs review. No Signal Double Ratchet, per-message forward secrecy or post-compromise healing is included. Physical-phone acceptance remains required. Read [SECURITY.md](SECURITY.md) and [TESTING.md](TESTING.md) before sensitive use.

### Install

Build locally (see **Build / tests** below) or download a release APK from GitHub Releases (`dist/` is git-ignored and not committed to the repository). Once built locally, artifacts are written to `dist/F1rth-0.3.1.apk`, `dist/F1rth-source-0.3.1.zip`, `dist/SHA256SUMS-0.3.1`, and `dist/signing-certificate-0.3.1.txt`.

```sh
adb -s PHONE_SERIAL install -r dist/F1rth-0.3.1.apk
```

Android 12/API 31+ with BLE peripheral advertising support is required (no Location permissions are requested). **Install the same new APK on both phones. 0.3 cannot communicate with 0.1/0.2.** Prior 0.2 classical contacts are left intact but **not automatically promoted to verified PQ contacts**. Verify the new hybrid identities once. The new document uses a separate v3 Keystore/storage namespace.

The APK uses the same local signing key as 0.1.1/0.2.0 and is non-debuggable, so it installs as an update. No APK has been published. Old artifacts are preserved. The private APK signing key in `.signing/` and credentials in `signing.properties` remain restricted, excluded from source archives and covered by `.gitignore`; never share them. This signing key is separate from each phone's chat identity. Debug-signed installations require uninstalling before release installation, which removes their local app identities/contacts.

### Use

1. Open F1rth on both phones and enable **Go nearby**. Choose a local handle, a 15/30/60-minute window, and optional arrival alerts; tap **Start nearby mode**.
2. Grant Nearby devices and notification permissions. Android 8–11 also needs Location permission/the Location switch; Android 10–11 requires **Allow all the time** Location permission for background Bluetooth discovery. F1rth never queries coordinates. After permission/enable prompts, tap Go nearby again.
3. Tap an available F1rth peer card and **Request a chat**. Names/tokens/service advertisements are unverified and can be imitated. The recipient explicitly accepts, including requests opened from a generic background notification.
4. Mandatory hybrid key establishment and PQ signature verification run automatically. They are not optional even if you choose an unverified human identity.
5. For a new person, either:
   - **Verify and remember:** Compare **all eight security-code groups** in person or through an independent, already-authenticated channel. Both approve before messaging. The full hybrid public identity is remembered.
   - **Continue unverified:** Both explicitly acknowledge that an initial impersonator/man-in-the-middle cannot be ruled out. Encryption still uses the hybrid-PQ suite; the header remains **identity not verified**.
6. Previously verified hybrid identities reconnect without another code comparison, after chat-request consent. A known verified composite key wins over reused radio-address history. Otherwise a different identity at a remembered locator blocks chat and names the conflicting contact record. A new address/key is unverified, never trusted just because its handle matches.
7. Send text. **Delivered** means the peer's F1rth accepted/acknowledged it—not that a person read it. Keep both apps foreground while chatting; Wi-Fi/mobile data can be off.
8. **End & clear**, leave the app, recreate/rotate it, lock the phone or lose the connection to end the session. Disconnect/liveness detection is bounded, not necessarily instantaneous. Chats are not saved.

During an unverified chat, **Verify identity** can promote the exact hybrid public key after independent code comparison. QR identity-card import is not included.

### Nearby mode: available, not always on

Opening the app alone does not advertise/scan. Explicit Nearby mode runs as a private, timed foreground service with a visible **Stop nearby** notification. It uses Bluetooth and keeps the **CPU, not the display**, awake so timers work with the screen off; this consumes battery and is disclosed before activation. Stop/expiry/destruction release the bounded wake lease.

Stopping/expiry cancels pending requests and unfinished handshakes; it does not end an already-ready foreground chat. The latter still ends when you leave/lock F1rth or choose End & clear. A foreground Activity uses a normal service start, which promotes to a foreground service only after prerequisites pass, allowing rejected starts to stop safely.

No boot receiver, sticky restart, automatic reconnect or background message delivery. The recent-apps list alone does not keep Android apps alive. Task removal is configured to stop the service; OS/OEM restrictions can still interrupt it. Arrival/request notifications are generic by default, with no handles/messages on the lock screen or in notifications.

Only peers advertising F1rth's v3 service and answering its bounded information format appear, rather than generic printers/headphones/MAC-address rows. The marker is not a signature or binary/person identity proof. Temporary tokens and private addresses can rotate; the app refreshes the selected public locator before connecting. Nearby observers can detect F1rth and request the shared handle. No anonymity/exact-distance/house-membership guarantee is made.

### Deliberately small

- One direct BLE conversation at a time. No IP transport, forwarding or saved chat history.
- Text only, maximum 4,096 UTF-8 bytes per message, latest 200 bubbles shown.
- One local hybrid identity/handle and at most 64 remembered public identity-digest contact records (oldest unverified entries may be replaced; verified pins are never evicted automatically), authenticated/encrypted at rest with an Android Keystore wrapping key. Backups disabled.
- Soft ivory/forest UI, rounded composer/cards/bubbles, full-code sheets, system/light/dark appearance.
- Activity/dialog screenshots, overlays and obscured touches remain protected. Your keyboard/accessibility services, endpoint compromise, external cameras and a malicious recipient remain outside the boundary.
- Java/library/VM copies cannot be reliably zeroized; “clear messages” is not certified forensic erasure.

### Build / tests

JDK 17, SDK platform 35/build-tools 35.0.0, and build-machine access to Gradle dependencies are needed. The crypto JAR is vendored/pinned; the installed app has no Internet permission.

```sh
./scripts/build-local.sh
# Or configure JAVA_HOME and ANDROID_HOME:
./gradlew :core:test :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:bundleRelease
```

Release signing is optional via the excluded local file:

```properties
storeFile=.signing/your-keystore.p12
storePassword=YOUR_PRIVATE_PASSWORD
keyAlias=f1rth
keyPassword=YOUR_PRIVATE_PASSWORD
```

Debug/release APKs and Play Store AAB: `app/build/outputs/apk/debug/app-debug.apk`, `app/build/outputs/apk/release/app-release.apk`, `app/build/outputs/bundle/release/app-release.aab`. Release builds use R8 code minification and resource shrinking (`app/proguard-rules.pro`).

**Only on two disposable emulators**:

```sh
python3 scripts/ble_e2e.py emulator-5554 emulator-5556 --output build/validation-0.3.1/ble-e2e
```

The harness verifies emulator targets before mutations, deliberately clears their test-app data, can replace an incompatible debug installation, grants permissions, disables emulator Wi-Fi/data and temporarily normalizes/restores handwriting input. **Never run it on personal phones.** Historical Classic `bluetooth_e2e.py` is not the new acceptance test.

See [TESTING.md](TESTING.md) for precise results, reproducible native/lifecycle commands and outstanding physical-phone checks.

### Source map

- `MainActivity.java`, `F1rthUi.java`: native UI/consent/lifetime/themes.
- `NearbyService.java`, `NearbyRadio.java`, `BluetoothLink.java`: timed availability, filtered discovery, bounded GATT stream/session/receipts.
- `IdentityStore.java`: v3 Keystore-encrypted identity/contact document.
- `core/.../PqKem.java`, `PqIdentity.java`, `SecureChannel.java`, `TrustPolicy.java`: fixed X-Wing exchange, PQ signature proof, NoisePSK framing and trust.
- `SecureUi.java`: unchanged screenshot/overlay/touch guard.
- `core/.../com/southernstorm/`: unchanged vendored Noise-Java reference implementation.
- `third_party/bcprov/`: exact Bouncy Castle runtime JAR/hash/license.
- `design/ui-preview/`: approved offline mockup, not a running Android client.

GNU GPLv3 for F1rth's original code; third-party MIT-licensed dependencies retain their original licenses and attribution: [third_party/README.md](third_party/README.md). Privacy Policy: [PRIVACY.md](PRIVACY.md) ([web](https://perbellinioa.github.io/F1rth/privacy.html)). Development/review history: [PLAN.md](PLAN.md). Current protocol details and limitations: [SECURITY.md](SECURITY.md).
