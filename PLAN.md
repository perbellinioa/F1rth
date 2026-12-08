# Plan → implement → test → review log

## Requirements/design

- Local Android app, direct Bluetooth only, one person to one person.
- No accounts/login/user profile, Internet transport, groups, mesh, or relaying.
- Incoming user consent; encrypted/authenticated session; physical identity verification.
- Familiar discovery, request, verification, message bubbles, composer, delivery status, and end controls.
- Minimize retained data and background attack surface.

Decisions: native Java Android UI (no runtime dependency downloads), secure Bluetooth Classic RFCOMM, fixed Noise XX suite from a pinned reference implementation rather than inventing encryption. Fresh keys and full 128-bit in-person verification for every connection. Two-sided encrypted approval before text. No persisted chat history or keys. Foreground-only sessions are an intentional usability/security tradeoff, documented rather than hidden.

## Loop 1 — bootstrap and vertical implementation

**Plan:** Check available tooling, make the transport/security model explicit, build a complete usable vertical flow.

**Implement:** Install isolated JDK/SDK/Gradle locally; create Android and pure-Java core modules; vendor Noise-Java and its license; implement bounded framing and verified channels; implement Bluetooth listener/client and native UI/permissions.

**Test:** Assemble the first APK and run Android lint.

**Review/fix:** Lint found API 28 Location checks and an API 27 navigation-bar attribute in code/resources supporting API 26. Add version-gated legacy location handling, remove the incompatible attribute, and add explicit Android 12+ backup-transfer exclusion rules. Rerun lint successfully.

## Loop 2 — protocol and concurrency

**Plan:** Exercise consent invariants and hostile input independently of Android radio availability.

**Implement:** Add 15 application protocol tests; vendor upstream primitive tests and 480 published Noise-C vectors, loading fixtures offline. Keep test-only JAXB/JUnit out of the app. Add bounded writer/UI queues and handshake/request/write deadlines.

**Test:** Run all 27 JUnit methods and vectors; inspect bidirectional text, receipts, replay/tamper rejection, text/frame limits, sequence checks, early text, malformed UTF-8, truncation, fresh fingerprints.

**Review/fix:** Serialize connection callbacks with outgoing work so a fast ACK cannot arrive in UI before Sent, and a fast first message cannot appear before Ready. Ensure stale-session callbacks cannot affect a new session. Clear temporary plaintext byte arrays. Review socket-close-before-key-destruction ordering and resource limits.

## Loop 3 — Android and emulated Bluetooth

**Plan:** Test the same crypto on Android and then the full normal UI on two devices, without using IP as an app transport.

**Implement:** Create two API 35 emulators, a dependency-free instrumentation runner, and an adb-driven Bluetooth E2E script. The script uses Android Bluetooth APIs and the emulator's radio simulation, with emulator Wi-Fi/mobile data disabled.

**Test:** Android crypto and UI assertions; discovery, Android pairing, chat consent, identical fingerprints, one-sided verification blocking, text/ACK in both directions, background teardown, decline, mismatch, reconnect freshness, explicit end.

**Review/fix:** Ignore discovery-complete status updates during an active request; keep the screen awake during a verified foreground chat; avoid clearing newly typed input during a pending send. Inspect crash logs, not just the instrumentation summary: this found a deferred auto-scroll callback referencing a cleared ScrollView. Capture/check its original view and drain deferred callbacks after disconnect in the regression test. Final smoke and radio-test crash buffers are empty.

## Loop 4 — package and evidence

**Plan:** Produce an installable local artifact without presenting a debuggable build as the secure deliverable.

**Implement:** Generate a private, git-ignored local release signing key; configure optional local release signing; pin the Gradle distribution checksum; provide repeatable build scripts, protocol/threat-model documentation, artifact hash/certificate, licensing, and the physical-device acceptance checklist.

**Test:** Debug/release lint; full JVM suite; final Android smoke suite; verify signed release with `apksigner`; inspect final manifest permissions and non-debuggable status; install the signed release on both emulators and rerun the full Bluetooth E2E suite.

**Review:** Requirements met in the implemented/emulator-tested scope: no IP permission or forwarding path, one socket peer, explicit acceptance and mutual code approval, encrypted messages, familiar chat UI, no stored history. Not claimed complete: physical-phone/OEM compatibility tests, independent security audit, Signal Double Ratchet equivalence, forensic erasure, or protection from compromised endpoints. These limits are explicit in the app and documentation.

## Loop 5 — review findings, patch, and rerun diagnosis (0.1.1)

**Plan:** Close H-01 without weakening authentication and reproduce/classify the failed radio/UI reruns before declaring success.

**Implement:** Add `SecureUi` protections before showing each Activity/dialog window, API-31+ overlay hiding, full/partial obscuration rejection, and gesture cancellation. Preserve editor/IME focus during sending, prevent Sent callbacks clearing later drafts, exclude the editor from saving/autofill, and improve pairing/discovery status. Strengthen the E2E harness with fresh XML, stable focus/bounds, exact draft checks, message-specific receipts, target addresses, bilateral pairing polling, startup readiness, and emulator-only handwriting normalization/restoration.

**Test:** The original 0.1.0 APK passes its original 14 checks after stale native pairing is repaired. Reproduce Gboard's handwriting-state input failure and restore typing/delivery without reconnecting. Run guarded-window synthetic regressions plus real overlays on API 30 and 35, including an unprotected legacy control and identical unobscured taps. Run 38/42 Android smoke assertions, 136 current-core adversarial assertions, 27 baseline methods/480 vectors, seven harness unit tests, and debug/release lint. Signed 0.1.1 passes 32 Bluetooth checks across two consecutive rounds and 16 more after a cold emulator restart/readiness check.

**Review:** Record failed setup attempts (legacy dump-format assumptions, unsupported readiness command, transient storage readiness) rather than counting them as passes. Keep historical 0.1.0 artifacts/evidence and package versioned 0.1.1 artifacts with the same signing key. No Noise change, insecure RFCOMM, auth bypass, automatic unpairing, or production handwriting setting change. See `security-review/FIXES.md` for bounded conclusions and remaining physical-device/audit gaps.

## Loop 6 — approved warm UI, nearby availability and remembered identities (0.2.0)

**Plan:** Produce an offline clickable mockup before native changes. User approved the ivory/forest UI and opt-in discovery. Then approve a trust model that verifies once/remembers public keys, allows clearly labelled unverified first-use chats, and warns/blocks changed keys. Keep post-quantum protocol work separate.

**Implement:** Native palette/cards/composer/verification sheets and dark theme; explicit timed Nearby foreground service with generic stop/arrival/request notifications; bounded CPU lease and legacy background-permission guidance; Hearth-filtered BLE advertising and acknowledged GATT streams. Persist X25519 identity/public-key contacts in an authenticated Keystore-encrypted document. Validate remote public keys, version the Noise prologue/records, require mutual consent, and add logical close/liveness handling. Keep screenshot/overlay protection and ephemeral foreground-only chats. No old-protocol fallback; update both phones.

**Test/review:** Run original primitives/vectors and new identity/trust/heartbeat regressions, native smoke and service/notification checks, and normal-UI signed-release BLE suites on disposable emulators. Preserve failed attempts: cold System UI ANR, tapping a non-clickable title, long adb text-entry truncation before Send, missing logical-close handling, stale connectable advertising/private addresses, and a token rotating during refresh. Retain an advertising set, renew its enabled state, and resolve the public token/current address immediately before connecting without granting identity trust from either. Scope metadata connection handling to Hearth attributes rather than disrupting unrelated BLE devices.

**Bounds:** New crypto integration/identity storage/background lifecycle expands the review surface. This is not independent security auditing, post-quantum protection, or physical-phone acceptance. Exact executed counts and final reruns are in `TESTING.md`; implementation decisions are in `design/IMPLEMENTATION-0.2.md`. The original APK/source/review artifacts remain historical and intact.

## Loop 7 — post-quantum update before phone acceptance (0.3.0)

**Plan:** User requested hybrid-PQ encryption before testing. Keep 0.2 artifacts intact; evaluate a maintained implementation and protect remembered identities against future active quantum impersonation as well as passive recording.

**Implement:** Pin/vendor Bouncy Castle 1.87. Use its X-Wing ML-KEM-768 + X25519 KEM and ML-DSA-65 signatures; bind KEM exchange to a versioned prologue, consume its secret with the existing reference library's legacy NoisePSK XX extension, verify signed identity introductions before consent/trust, and bind the full safety code to both PQ public identities. Use separate v3 identity storage and BLE version; do not silently upgrade classical pins or fall back to older clients. The crypto integration is explicitly custom/unaudited, not labelled modern XXpsk3 or quantum-proof.

**Test:** 48 JVM methods including three published X-Wing known-answer vectors, invalid KEM inputs/ciphertext, role/transcript/key/handle signature binding, classical-only rejection, and an authenticated-but-forged PQ introduction. Native API-35 crypto/UI/privacy/identity suite passes 124 assertions; service/lifecycle suite passes 21; signed v3 BLE suites pass 31 checks each in two complete runs. Preserve one failed cold System UI ANR setup separately, not as an application pass. Debug/release lint and local signing/manifest checks pass.

**Review limits:** No actual-phone/OEM/battery/full-duration acceptance or independent security review. No ratchet/post-compromise healing, forensic erasure or anonymity claim. Signing/OS trust chain is still classical. Exact primitive/library choices, wire composition and migration limits are in `SECURITY.md` and `design/PQ-0.3.md`.

## Loop 8 — completed two-model source reviews and regression fixes (0.3.1)

**Review:** Carbon's provider streams repeatedly reset without a final report, including a no-deadline persistent run. Gemini 4 Argon and MAI Code 2 subsequently completed separate High-reasoning source-only reviews. Preserve the frozen input, final reports and parent triage; neither AI review is an independent human audit. No demonstrated critical/high cryptographic exploit was established, but concrete liveness/trust-UX/lifecycle findings warranted fixes.

**Implement:** Centralize failed-connection discovery recovery; separate sender/receiver crypto locks; process liveness/receipt bookkeeping without writer I/O, with generation-bound heartbeat leases and an early-ACK callback barrier. Preserve verified composite keys over unverified locators and warn about the specific conflicting record. Bound unverified LRU contact retention without evicting verified pins. Cancel unfinished requests/handshakes on availability Stop/expiry. Role-sequence signed introductions, sequence ACKs, shorten failed-probe retry, add a handshake read-progress deadline, and retire responder GATT server registrations to reject stale completion/RX/CLOSE callbacks. Keep the intentional foreground-ready-chat/discovery lifetime distinction and safe radio teardown barrier.

**Platform disposition:** Keep exported protected Bluetooth broadcasts because their sender can be a privileged Bluetooth UID. Change visible-Activity service launch to ordinary start followed by promotion after prerequisites, rather than forcing foreground promotion in rejected-start paths. Declare legacy location hardware optional. Test true notification denial using a fresh install; app-op-only denial did not produce the required API-35 precondition and was not counted as a pass.

**Test:** Add ten core review-regression methods and eighteen native callback/lifetime assertions, keep existing crypto/privacy/overlay checks, test denied startup and normal lifecycle, and rerun signed-release normal-UI BLE. Exact final counts/evidence and remaining hardware/audit gaps are in `TESTING.md` and `security-review/0.3.1/FIXES.md`. Preserve setup ANRs and failed precondition attempts separately. The mandatory PQ suite, v3 identity namespace and previous release artifacts are unchanged.
