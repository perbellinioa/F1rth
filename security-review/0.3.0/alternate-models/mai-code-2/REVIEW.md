# Hearth 0.3.0 source security review

## Executive verdict

I found **no demonstrated critical or high-severity cryptographic vulnerability** in the supplied frozen source. The main protocol invariants—mandatory X-Wing preface, fixed KEM binding, mandatory ML-DSA identity proof, composite-key pinning, mutual consent, bounded framing, and no classical fallback—are implemented consistently at the reviewed paths.

The source is more consistent with a **functional experimental test build** than production/sensitive-use readiness. The strongest remaining blockers are:

1. The custom `X-Wing → legacy NoisePSK XX → ML-DSA` composition and verification policy require independent cryptographic/application review.
2. Nearby-mode stop/expiry does not terminate an already-created BLE request/session, so an existing pending request can still be accepted after Nearby mode has stopped.
3. Server-side GATT completion callbacks are keyed only by device address, creating a plausible cross-session acknowledgment race.
4. Physical-phone BLE, OEM lifecycle, long-duration timer, side-channel, and actual-binary validation remain unproven by this source snapshot.

## Coverage and limitations

Reviewed the supplied Android app, core protocol/storage code, selected Noise-Java and Bouncy Castle implementation excerpts, build configuration, manifests, tests, and validation claims.

This was a **tool-less model source review**. I did not execute tests, inspect or decompile an APK, verify build outputs, exercise BLE on hardware, or independently reproduce the reported checks. Test reports are treated as evidence of claimed coverage, not as proof that the code is secure. This is not an independent human audit or certification.

## Findings summary

| ID | Severity | Confidence | Classification | Affected path |
|---|---:|---:|---|---|
| F-01 | Low | High | Confirmed source/lifecycle defect | `NearbyService.java:99-105`, `NearbyRadio.java:139-143`, `NearbyService.java:111`, `MainActivity.java:256` |
| F-02 | Low | Medium | Plausible but unproven reliability race | `NearbyRadio.java:368`, `410-509` |
| F-03 | High assurance risk | High | Design assurance risk, not an exploit | `SecureChannel.java:12-94`, Noise `HandshakeState.java:518-520, 813-816, 1012-1016` |
| F-04 | Medium assurance risk | High | Unvalidated Android/storage/side-channel scope | `IdentityStore.java:20-118`, `SecureChannel.java`, Android lifecycle files |

---

## Confirmed and actionable finding

### F-01 — Stopping or expiring Nearby mode does not close an existing BLE session/request

**Severity:** Low  
**Confidence:** High  
**Status:** Confirmed from source

Relevant source:

- `NearbyService.stopNearby()` only disables radio availability:

```java
active = false;
...
if (radio != null) radio.stopNearby();
...
stopSelf();
```

(`app/src/main/java/house/hearth/NearbyService.java:99-105`)

- `NearbyRadio.stopNearby()` pauses scanning/advertising but does not close `serverPipe` or `clientPipe`:

```java
available = false;
...
probes.clear(); ... stopScan(); stopAdvertising();
```

(`app/src/main/java/house/hearth/NearbyRadio.java:139-143`)

- Acceptance is not conditioned on Nearby mode still being active:

```java
void accept() { if (ui != null && link != null) link.accept(); }
```

(`app/src/main/java/house/hearth/NearbyService.java:111`)

- The existing dialog still offers “Accept request”:

```java
Accept request ... service.accept()
```

(`app/src/main/java/house/hearth/MainActivity.java:256`)

#### Prerequisites

An existing incoming or outgoing BLE session must already have been established. For the clearest case, the attacker has subscribed and created a pending incoming request while Nearby mode is active, and the victim has Hearth foregrounded.

#### Concrete execution trace

1. A peer subscribes and causes `BluetoothLink.Session` to be created.
2. `NearbyService` displays the pending-request dialog.
3. The availability duration expires, or the user invokes the Stop nearby action.
4. `active` becomes false and advertising/scanning stop, but `serverPipe` and `BluetoothLink.Session` remain open.
5. The pending-request dialog remains owned by the still-bound Activity.
6. The user presses “Accept request.”
7. `service.accept()` calls `link.accept()` without checking `active`, so the cryptographic handshake and conversation can proceed.

A fully ready chat can similarly remain live after Stop/expiry because neither layer disconnects it.

#### Violated invariant and impact

The visible state claims Nearby mode is stopped, while an existing pending request remains actionable and existing sessions remain usable. This weakens the least-surprise and bounded-lifetime semantics of the availability control.

No cryptographic authentication or consent bypass is involved: the user must still accept, and all mandatory PQ checks still run. The impact is therefore lifecycle/state correctness rather than a direct confidentiality failure.

#### Why existing checks do not stop it

The reported timer and lifecycle tests verify that advertising, notifications, and the wake lease stop. They do not appear to require that `stopNearby()` close pre-existing logical GATT sessions or prevent accepting a pending request.

#### Minimal fix

In `stopNearby()`:

- Explicitly disconnect/cancel every pending request and, if active chats are intended to end, close the current `BluetoothLink` session.
- Or, if active chats intentionally survive availability expiry, at minimum:
  - reject all unaccepted pending requests;
  - dismiss/clear the request dialog;
  - close any associated GATT pipe;
  - document the distinction clearly;
  - retain an unmistakable foreground chat state.

Add a regression test that triggers Stop/expiry while an incoming request dialog exists and verifies that subsequent acceptance is rejected and the pipe closes.

---

## Plausible but unproven concern

### F-02 — Delayed server-side GATT completion may acknowledge the wrong pipe generation

**Severity:** Low  
**Confidence:** Medium  
**Status:** Requires radio/instrumented validation

The client side checks that a callback belongs to the current `BluetoothGatt` instance. The server path does not carry a session-generation identifier:

```java
@Override public void onNotificationSent(BluetoothDevice d, int status) {
    Pipe p = serverPipe;
    if (p != null && p.device.equals(d)) p.sent(status);
}
```

(`app/src/main/java/house/hearth/NearbyRadio.java:368`)

A `Pipe.sent()` completion only sees a pending future:

```java
synchronized void sent(int status) {
    if (pending == null) return;
    if (status == SUCCESS) pending.complete(null);
    ...
}
```

(`app/src/main/java/house/hearth/NearbyRadio.java:478-482`)

#### Prerequisites

The controller would need to deliver an old session’s `onNotificationSent()` callback late, while:

- a new `serverPipe` exists,
- it has the same reported device address,
- and that new pipe has a pending write.

#### Minimal test

Instrument the BLE callback layer to:

1. Establish and close a responder-side session.
2. Leave an old positive indication-completion callback queued.
3. Re-establish a responder pipe using the same address.
4. Queue a new indication.
5. Deliver the old completion before the new one.

Verify that the new indication remains pending until its own completion.

#### Impact

If the race occurs, a stream write could be treated as acknowledged before the corresponding GATT operation succeeds. The encrypted protocol would remain authenticated, but the ordered GATT stream could lose a logical fragment, stall, or eventually fail heartbeat/receipt detection. This is primarily an availability and stream-reliability issue.

#### Why existing checks may not detect it

Emulator BLE tests likely deliver callbacks promptly and in expected controller order. The code does not encode an operation/session generation in server-side completion handling.

#### Minimal fix

Associate each outstanding indication with a monotonically increasing pipe/operation generation and only complete a future when the callback can be tied to that operation. If the Android callback API cannot expose an operation ID, avoid replacing `serverPipe` until all old completions have drained or close and recreate the GATT server connection with a stronger transition barrier.

---

## Design assurance risks

### F-03 — The custom X-Wing/legacy-NoisePSK/signed-identity composition remains unaudited

**Severity:** High assurance risk, not a demonstrated vulnerability  
**Confidence:** High

The application uses:

```java
NoisePSK_XX_25519_ChaChaPoly_SHA256
```

(`core/src/main/java/house/hearth/core/SecureChannel.java:12`)

and binds the X-Wing transcript into a zero-separated prologue:

```java
PROLOGUE || 0 || SHA256(complete offer || complete answer)
```

before installing the 32-byte X-Wing secret as the NoisePSK key (`SecureChannel.java:34-43`).

The selected legacy Noise implementation mixes the PSK into the chaining key/hash, then mixes sent and received ephemeral keys into the key state:

- `HandshakeState.java:518-520`
- `HandshakeState.java:813-816`
- `HandshakeState.java:1012-1016`

From the supplied source, this is implemented consistently and rejects malformed/tampered exchanges. However, it is not modern `XXpsk3`, and the report’s X-Wing/Noise vectors establish primitive behavior rather than a proof of the entire application composition.

The ML-DSA signature correctly binds:

- completed Noise transcript,
- sender role,
- both X25519 public keys,
- ML-DSA public key,
- length-prefixed handle.

(`PqIdentity.java:45-69`)

This is a strong construction, but side-channel behavior, reduction in this unusual legacy PSK state machine, implementation interaction across BC and Noise-Java, and failure-state key destruction remain review targets.

#### Recommended treatment

Before sensitive use, independently review:

- transcript and role state across all XX messages,
- the exact semantics of the legacy `NoisePSK` extension,
- X-Wing key/ciphertext encodings and decapsulation failure handling,
- ML-DSA signer lifecycle and hedged randomness,
- side-channel exposure of Java/Android X25519, ML-KEM, and ML-DSA,
- failed-construction cleanup and concurrent `send`/`receive`/`close`.

This is an assurance blocker, not evidence of a cryptographic break.

### F-04 — Physical Android and storage assumptions remain unproven

**Severity:** Medium assurance risk  
**Confidence:** High

The identity document is AES-256-GCM encrypted using an Android Keystore key and fails closed when missing or corrupt (`IdentityStore.java:20-57,59-70`). This is appropriate at the application-source level, but:

- Keystore backing is not guaranteed to be hardware-backed.
- The wrapping key is not user-authentication-gated.
- Java/VM copies cannot reliably be zeroized.
- The complete APK and OEM behavior were not available for validation here.
- No physical-phone/OEM, full 15/30/60-minute, or real third-party overlay-host rerun is claimed.

The 128-bit visual comparison code is also correctly treated by the documentation as a 128-bit output rather than a universal “128-bit security” guarantee. A generic collision attack on an unauthenticated first-use SAS is less secure than a preimage interpretation, so public code should retain that caveat.

---

## Important invariants checked

The following suspected problem areas did **not** yield a concrete defect from the supplied source:

- **No downgrade/fallback:** `PqKem.exchange()` requires the exact offer/answer tags and lengths, and `SecureChannel` cannot omit the KEM preface. A classical-only local identity or legacy Noise first frame is rejected.
- **KEM transcript binding:** both sides hash the complete version-tagged offer and answer before constructing the Noise prologue.
- **Freshness:** new X-Wing and Noise ephemeral keys are generated per connection.
- **Identity binding:** ML-DSA signatures bind role, Noise transcript, both classical keys, PQ public key, and handle.
- **Composite pinning:** contact identity is a SHA-256 digest of the X25519 and ML-DSA public identities; an old PQ-free pin is not migrated.
- **Trust downgrade protection:** a remote approval/“verified” claim does not grant local trust.
- **Unverified first use:** the UI explicitly labels and confirms it; no accidental handle/address trust was found.
- **Changed key at remembered locators:** lookup rejects such mismatches before messaging.
- **Transport strictness:** frames are length-bounded, ciphertext authenticated, text strictly UTF-8 and sequenced, and acknowledgments/heartbeats reject impossible counters.
- **Resource bounds:** logical input rings, pending callbacks, writer queue, candidate/probe queues, peer caches, and timers are bounded.
- **Lifecycle clearing:** foreground stop, Activity stop, screen-off, and explicit end paths call into session disconnection and UI clearing.
- **Notification privacy:** arrival and request notifications use generic text and private visibility.
- **Storage fail-closed:** corrupt or inaccessible identity data is not silently replaced.
- **No ordinary network path:** the manifest has no INTERNET permission and the reviewed application transport is BLE/GATT-only.

Unauthenticated CLOSE handling can be used for denial of service, but that is explicitly a link-layer/availability limitation and is not treated here as a new confidentiality defect.

## Prioritized follow-up plan

1. **Fix and test Nearby-mode stop/expiry transitions.** Close pending pipes and prevent accepting requests after stop. Decide and document whether active chats are allowed to survive; if not, disconnect them.
2. **Stress test GATT generation races.** Inject delayed server indication callbacks, rapid close/reconnect, same-address rotation, duplicate completions, and failed CLOSE indications.
3. **Perform an independent protocol review.** Focus on the legacy NoisePSK extension, exact XX transcript state, X-Wing decapsulation behavior, signature statements, and cleanup after every constructor failure.
4. **Add adversarial storage/lifecycle tests.** Cover corrupt SharedPreferences, missing Keystore alias, contact-cap overflow, rotation, task removal, force-stop, notification denial, and permission revocation during a session.
5. **Run the required two-physical-phone matrix on different OEM/Android versions.** Include private-address/token rotation, range loss, long-running availability, battery use, background discovery, notification denial, and real overlays.
6. **Reproduce packaging controls independently.** Rebuild or inspect the actual APK, verify manifest/signing checksum, dependency contents, and absence of unintended exported surfaces or embedded network code.
7. **Review side-channel and memory retention.** Particularly Java/BC ML-KEM, ML-DSA signing, X25519, Keystore fallback behavior, and long-lived private-key clones.

## Conclusion

The supplied source shows a comparatively careful fail-closed implementation and does not demonstrate a critical or high-severity exploitable defect. However, the most sensitive cryptographic composition remains an unproven custom integration, and the Nearby-mode lifetime bug plus possible stale GATT callback race should be resolved and tested before relying on this build for sensitive communication.
