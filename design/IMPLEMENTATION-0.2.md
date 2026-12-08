# Approved UI / trust / discovery update

## Scope

The user approved the warm UI concept in `ui-preview/`, opt-in Nearby mode, and the Signal-like distinction between remembered verified identities and explicitly unverified first use. This intentionally supersedes 0.1.x's no-persistent-identity/no-background-radio decisions. Chats remain foreground-only and ephemeral. Post-quantum key establishment remains a separate project.

## Native implementation

- Native Java views and platform fonts, no runtime UI downloads or WebView.
- Warm ivory / forest palette, serif welcome headings, initial avatars, rounded discovery cards and chat composer, softer bubbles, local system/light/dark setting.
- Protected consent/verification/contact-removal sheets, full eight-group code retained.
- Local handle and X25519 identity/public-key contacts in an authenticated Keystore-encrypted document. Default handle uses an independent random suffix, not key material or a hardware MAC.
- Verified contacts authenticate by the full Noise-proven key; names/addresses/tokens never grant trust. First-seen keys remain unverified. Key changes at known locators block chat; a new locator/key is unverified.
- One Activity task and owner-change teardown prevent old conversation callbacks being rerouted into another UI instance.

## Why BLE chat, not only BLE discovery

Normal Android apps cannot reliably retrieve their own Bluetooth Classic hardware address, and BLE private addresses need not identify Classic endpoints. A BLE-beacon-to-RFCOMM address mapping would be unreliable. The new version therefore carries its ordered Noise frame stream over acknowledged GATT writes/indications instead of weakening the old Classic pairing/transport checks.

This is a wire-breaking update: both phones need 0.2.0. There is no old-protocol downgrade.

## Availability and privacy

Nearby mode is explicitly enabled for 15/30/60 minutes, with a visible stop notification and a bounded CPU wake lease to keep the discovery timers running with the screen off. It uses battery, does not wake the display, does not start at boot, is non-sticky, and stops with its task. Android 10–11 requires background Location permission for background Bluetooth discovery; no coordinates are queried.

Advertisements expose a public Hearth UUID and temporary token, not a permanent identity key or handle. A bounded readable information query reveals the shared handle to nearby clients. Generic arrival/request notices omit handles and messages. Presence markers can be spoofed and do not establish human identity.

The app retains and renews an advertising set, updates tokens in place, and refreshes a selected peer's token/current address before connecting. Those locators are convenience only; the Noise identity check is separate. Metadata tracking is scoped to Hearth attributes, not arbitrary watch/headset connections.

## Session lifetime

An explicit logical CLOSE envelope and closed-stream callback end pending/active sessions independently of a physical BLE link shared with metadata connections. Encrypted ping/pong liveness checks bound detection when a dead peer leaves a physical link retained. I/O/UI queues, buffers, probes, contacts, receipts and deadlines are bounded.

Unverified consent and verified identity are different: both users consent before any text, but only local verification/pinned-key continuity grants a verified UI label. Remote verification claims do not promote trust. Verification within a live unverified chat can remember the proven key for the next session.

## Validation / remaining work

See the current `TESTING.md` and versioned validation evidence. Automated tests are not an independent security review. Real two-phone compatibility/range/battery/OS lifecycle acceptance, actual full-duration timers, and an independent audit remain outstanding. QR identity-card import and a reviewed hybrid post-quantum protocol are not included.
