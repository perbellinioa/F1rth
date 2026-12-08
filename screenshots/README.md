# Emulator screenshots — F1rth 0.3.1

Actual UI captures from two Android 15 emulators running F1rth 0.3.1 and exchanging Bluetooth LE messages with hybrid PQ (X-Wing + NoisePSK XX + ML-DSA-65).

- `01-nearby.png`: F1rth home screen with Nearby mode active and a discovered peer (`@nora`).
- `02-verification.png`: full 8-group security-code verification sheet.
- `03-conversation.png`: verified direct Bluetooth hybrid-PQ conversation with delivery receipts.
- `overview.png`: side-by-side montage of all three screens.

The release uses `FLAG_SECURE` and intentionally blocks screenshots. These captures were made from a temporary copy of the source under `/tmp/f1rth-screenshot-preview/` with only that flag omitted, then deleted. Production source and the signed release APK were not changed. The emulators were restored to the signed release afterward. Messages shown are demonstration text, and the status-bar clock was normalized with Android demo mode.
