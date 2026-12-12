# Privacy Policy — F1rth

**Effective date:** December 2026

F1rth is a direct, one-to-one Bluetooth Low Energy (BLE) messenger for Android. It is designed to operate without servers, user accounts, or Internet access.

## Data collected or shared by F1rth

**None.**

- F1rth has **no `INTERNET` permission** and cannot transmit data over Wi-Fi or mobile networks.
- F1rth does not collect, sell, or share personal information, analytics, crash telemetry, advertising identifiers, location coordinates, or contacts.
- There are no accounts, servers, relays, or cloud backups (`android:allowBackup="false"`).

## Data stored locally on your device

F1rth stores only the minimum local state required for your chosen handle and remembered peer identities:

1. **Local identity & remembered contacts:** Your device-generated cryptographic identity keys (X25519 + ML-DSA-65 seed), your chosen local handle, and up to 64 remembered peer public-identity digests (with optional local verification status and recent Bluetooth locators). This document is encrypted at rest with AES-256-GCM using an Android Keystore key.
2. **Appearance preference:** Your selected theme (`system`, `light`, or `dark`).

**Messages are never saved to disk.** Conversations exist only in volatile memory while the app is in the foreground (latest 200 bubbles shown) and are cleared when the conversation ends, when you leave F1rth, or when you lock your phone.

You can remove remembered contacts individually inside **Nearby settings → Remembered contacts**, or erase all local F1rth data at any time through Android **App info → Storage → Clear storage** or by uninstalling the app.

## Bluetooth & permissions

F1rth requests only the permissions required for direct Bluetooth discovery and timed availability on Android 12+ (API 31+):

- **Nearby devices (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `BLUETOOTH_ADVERTISE`):** Used strictly to advertise F1rth's BLE service and connect directly to nearby F1rth peers when you explicitly enable **Go nearby**. `BLUETOOTH_SCAN` is declared with `neverForLocation`; F1rth does not request Location permissions and never reads your location.
- **Notifications (`POST_NOTIFICATIONS`):** Used to display the ongoing **Nearby mode active** notification (with a **Stop nearby** button) and optional generic arrival/request alerts (which omit handles and message content).

While **Nearby mode** is active, nearby Bluetooth devices can observe F1rth's public service advertisement and request your chosen local handle. Availability is opt-in, timed (15, 30, or 60 minutes), and never starts automatically at boot.

## Security & limitations

Messages are end-to-end encrypted directly between the two phones. However, F1rth is an experimental open-source project and has **not** undergone an independent security audit. Android, your keyboard, accessibility services, physical screen capture by an external camera, and a malicious recipient remain outside F1rth's control. See [SECURITY.md](https://github.com/perbellinioa/F1rth/blob/main/SECURITY.md) for full details.

## Contact

For privacy or security questions, open an issue or submit a private vulnerability report on GitHub:  
https://github.com/perbellinioa/F1rth/security
