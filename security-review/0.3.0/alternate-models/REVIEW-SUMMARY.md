# Hearth 0.3.0 — two-model review summary and initial triage

Both requested reviews completed with final `stop` responses from their actual selected models:

- Gemini 4 Argon: `gemini-4-argon/REVIEW.md` (High, tool-less source review).
- MAI Code 2: `mai-code-2/REVIEW.md` (High, tool-less source review).

Neither demonstrated a critical/high remote code-execution or cryptographic key-recovery vulnerability. **This is not a security clearance.** Both retained the independent protocol audit and actual-phone/OEM acceptance as sensitive-use blockers. High *assurance risk* in the MAI report is not a demonstrated High-severity exploit.

The original model reports are preserved unchanged. This document is parent-assistant source triage, not a claim to have reproduced every finding. No production code/APK has been patched; the signed 0.3.0 APK still matches its packaged hash.

## Highest-priority follow-up

| Topic | Initial assessment | Next step |
|---|---|---|
| Discovery never rescheduled on some pre-subscription connection failures (Argon F-01) | Source-backed: connect removes periodic scan callbacks, but several null-client/early-disconnect branches only restart advertising. The leftover timeout is ineffective once client is null. This is a reliability defect, not encryption bypass. | Centralize recovery; add failed-connect/service/MTU path tests. |
| Blocking send/receive monitor and delayed heartbeat bookkeeping (Argon F-02/F-03) | Blocking monitor across GATT I/O is source-confirmed; PONG bookkeeping is indeed queued behind outbound work. Real false-timeout behavior needs slow-I/O/concurrency tests. | Short state critical sections, separate serialized sender lock, and prompt liveness bookkeeping with lifecycle-safe key cleanup. |
| Unverified locator history blocks a verified composite key (Argon F-04) | Source-backed and intentionally codified by an existing test. It fails closed, not falsely authenticates; the review exposes a poor trust/UX policy, especially the ambiguous conflicting-contact warning. | Give verified cryptographic continuity precedence over unverified locator history; identify the conflicting record; preserve verified pins. |
| Pending request remains acceptable after Nearby Stop/expiry (MAI F-01) | Source-backed pending-request behavior: accept does not check active availability, and Stop leaves an existing link/pipe while Activity remains bound. | Cancel unaccepted requests on Stop/expiry and test post-stop acceptance. Do not blindly terminate already-ready foreground chats if their continued lifetime is intentional. |
| Old server indication completion may complete a new pipe's future (both reports) | Plausible source race: callback routes by current serverPipe/device only. Neither reviewer reproduced delayed/reordered controller behavior. | Inject stale completions across same-device reconnect; use operation ownership/teardown barriers if confirmed. |

## Qualifications / suggestions not to apply blindly

- **Back-to-back PINGs:** Argon's example reads PING(2) before answering PING(1). A conforming stock sender permits only one outstanding ping, so this particular trace is not demonstrated normal-peer behavior. The separately identified PONG bookkeeping/send-lock problem still deserves testing.
- **Active chat after Stop nearby:** discovery availability and foreground conversation lifetime were intentionally separated in the design. An already-ready foreground chat continuing is not by itself a security defect. The unaccepted-pending-request case needs explicit policy/fix.
- **Physical server disconnect:** ignoring this generic event was deliberate because metadata and chat may share physical BLE state. Restoring unconditional close can reintroduce metadata-triggered chat teardown. Validate the exact connection/session signal before changing it; pre-ready delayed cleanup is a bounded liveness concern.
- **Clear busy() early:** a 200–1,200 ms radio teardown barrier is not automatically a flaw; dropping taps silently/duplicate UI resets are UX concerns. Removing the barrier without handling stale callbacks can make the generation race worse.
- **Duplicate ACKs:** app-level duplicates are currently ignored by receipt removal; ciphertext replay is a different case and already fails AEAD. Stricter ACK sequencing is optional protocol hardening, not a demonstrated confidentiality/authentication break.
- **Probe cooldown/contact cap:** source-confirmed policy limits (45 seconds/64 records), primarily availability/usability. Shorter failure backoff or eviction of *unverified* records is worth considering without silently evicting verified trust.
- **Receiver export flag:** do not blindly change to NOT_EXPORTED. Bluetooth broadcasts can originate from a privileged Bluetooth UID rather than system UID; Android's documented receiver requirements must be checked. The current filter is protected broadcasts and rechecks actual adapter state; the report does not demonstrate a third-party broadcast exploit.
- **stopSelf before startForeground:** Argon's assertion of an inevitable startup-timeout exception needs platform reproduction. Promptly stopping a rejected foreground-service start can cancel its startup obligation; forcing startForeground despite missing prerequisite permissions may be wrong.
- **Simultaneous signed HELLO:** 16 KiB queues contain each ~5.3 KiB introduction, and signed emulator exchanges pass. OEM bidirectional congestion remains an acceptance-test risk, not a proved deadlock or crypto break. Role-sequenced introductions can be evaluated carefully.

## Assurance gaps both reviewers retained

- The X-Wing → pinned legacy NoisePSK → ML-DSA signed identity composition is custom and unaudited.
- Primitive vectors, signatures, pins, consent and malformed-input checks look consistent from source; this does not prove end-to-end security or side-channel resistance.
- No actual-phone range/battery/OEM/full-duration/real-overlay acceptance or independent human cryptographic review.
- Java/library secret copies and non-hardware-guaranteed Keystore wrapping remain disclosed limitations; no ratchet/post-compromise healing.

Recommended order: reproduce/fix discovery recovery; stress-test send/receive/liveness and stale GATT completions; clarify pending-stop and verified-pin policies; then rerun tests and actual-phone acceptance. Preserve the original reports and do not promote model claims to confirmed exploits without validation.
