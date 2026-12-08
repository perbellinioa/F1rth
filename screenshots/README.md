# Emulator screenshots

Actual UI captures from two Android 15 emulators exchanging Bluetooth messages.

- `01-nearby.png`: discovery/device selection.
- `02-verification.png`: required in-person security-code comparison.
- `03-conversation.png`: bidirectional chat and delivery status.
- `overview.png`: resized side-by-side montage of the above.

The release uses FLAG_SECURE and intentionally blocks screenshots. These captures were made from a temporary copy of the source under `/tmp/hearth-screenshot-preview/` with only that flag removed. Production source and the signed release APK were not changed. The emulators were restored to the signed release afterward. Device names shown are emulator defaults; messages are demonstration text. The status-bar clock was set with Android demo mode.
