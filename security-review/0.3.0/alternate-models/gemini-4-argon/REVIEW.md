# Hearth 0.3.0 — Source Security Review

## 1. Executive Verdict

**Readiness Assessment:**
- **Controlled Emulator / Functional QA Readiness:** **Ready**, subject to fixing the state-management and concurrency defects identified below.
- **Sensitive / Production / High-Risk Use Readiness:** **Not Ready.** While Hearth 0.3.0 demonstrates strong defensive engineering—including a mandatory hybrid post-quantum key establishment preface (X-Wing), transcript-bound ML-DSA-65 identity signatures, isolated v3 storage preventing silent promotion of classical v0.2 contacts, bounded framing, and comprehensive `FLAG_SECURE`/tapjacking window guards—it has **not** undergone physical two-phone radio acceptance or an independent human cryptographic and side-channel audit.

**No demonstrated Critical or High severity remote code execution or cryptographic key-recovery vulnerabilities were found in the reviewed source snapshot.** However, this review identified **eight concrete source defects** (four Medium, four Low) and one defense-in-depth platform item that affect protocol liveness, BLE discovery recovery, and contact-trust UX:

1. **Permanent BLE discovery stall after pre-subscription connection failure (`F-01`, Medium):** If an outgoing GATT connection attempt fails before `TX` descriptor subscription completes, `NearbyRadio` re-enables advertising but fails to reschedule `scanWindow`, leaving BLE discovery scanning permanently stopped for the rest of the Nearby availability window.
2. **Reader/writer thread decoupling in `PING`/`PONG`/`ACK` processing (`F-02`, Medium):** `SecureChannel.receive()` increments `nextPeerPing` on the reader thread while `channel.pong(id)` is queued onto the single-threaded `writer` executor with an overly strict `id != nextPeerPing - 1` check. Under concurrent slow BLE writes, back-to-back pings or queued `PONG`/`ACK` events can falsely abort the session or overflow the 32-slot `writer` queue.
3. **`SecureChannel` monitor lock held across blocking BLE GATT writes (`F-03`, Medium):** `sendText()`, `approve()`, `acknowledge()`, `ping()`, and `pong()` hold `synchronized (this)` while blocking on multi-chunk BLE GATT transmissions, stalling `receive()` on the reader thread for the duration of outbound writes.
4. **Unverified contact locators overriding verified contact authentication and inducing pin deletion (`F-04`, Medium):** `TrustPolicy.assess()` checks radio-address conflicts across *unverified* contact records before checking whether a peer's composite key is *verified*, and the resulting `KEY_CHANGED` dialog does not identify which remembered contact conflicted—creating a footgun where users can be misled into deleting their verified contact's pin. Additionally, filling the 64-entry contact store with unverified peers blocks all new chats.

---

## 2. Scope, Coverage, and Limitations

- **Review Nature:** This is a tool-less AI static source review of the frozen `SOURCE-BUNDLE.txt` snapshot, not a certified or independent human security audit. No code or tests were executed, no compiled APK/DEX binaries were inspected, no physical or emulated radio behavior was observed, and no external references outside the bundle were consulted.
- **Reviewed Components:**
  - Android application layer (`app/build.gradle`, `AndroidManifest.xml`, `MainActivity.java`, `HearthUi.java`, `SecureUi.java`, `IdentityStore.java`, `BluetoothLink.java`, `NearbyService.java`, `NearbyRadio.java`, XML resources).
  - Core protocol and trust library (`core/build.gradle`, `Identity.java`, `PqIdentity.java`, `PqKem.java`, `SecureChannel.java`, `TrustPolicy.java`, and unit tests).
  - Vendored Southern Storm Noise-Java classes (`HandshakeState.java`, `SymmetricState.java`, `Pattern.java`, `Noise.java`, `DHState.java`, `Curve25519DHState.java`, `ChaChaPolyCipherState.java`, `CipherState.java`, `CipherStatePair.java`).
  - Selected Bouncy Castle 1.87 lightweight PQC sources (`XWing*`, `MLDSA*`, `MLKEMPublicKeyParameters`, `MLKEMGenerator`, `X25519PrivateKeyParameters`).
  - Build and validation metadata (`README.md`, `SECURITY.md`, `TESTING.md`, `third_party/README.md`, `dist/manifest-audit-0.3.0.txt`, `dist/validation-summary-0.3.0.json`).
- **Respecting the Stated Threat Boundary:** Compromised Android OS/firmware, malicious IMEs/accessibility services, physical device capture while unlocked, external cameras, and RF/link-layer denial of service are explicitly outside the application's threat boundary. Unauthenticated BLE advertisements, handles, tokens, and radio addresses are treated as untrusted locators by design.

---

## 3. Summary of Findings

| ID | Category | Title | Severity | Confidence | Affected Path / Lines |
|---|---|---|---|---|---|
| `F-01` | Concrete Defect | BLE discovery scanning permanently stops after pre-subscription outgoing connection failure | Medium | High | `app/src/main/java/house/hearth/NearbyRadio.java:111-132, 371-379` |
| `F-02` | Concrete Defect | Reader/writer thread decoupling in `PING`/`PONG`/`ACK` causes false disconnects and `writer` queue contention | Medium | High | `core/src/main/java/house/hearth/core/SecureChannel.java:129-132, 151-152`<br>`app/src/main/java/house/hearth/BluetoothLink.java:91, 111-122, 142-153` |
| `F-03` | Concrete Defect | `SecureChannel` monitor lock held across blocking BLE writes stalls concurrent `receive()` | Medium | High | `core/src/main/java/house/hearth/core/SecureChannel.java:104-145` |
| `F-04` | Concrete Defect | Unverified contact locators trigger `KEY_CHANGED` against verified contacts, risk pin deletion, and cap contact store at 64 | Medium | High | `core/src/main/java/house/hearth/core/TrustPolicy.java:18-27`<br>`app/src/main/java/house/hearth/IdentityStore.java:94-110`<br>`app/src/main/java/house/hearth/MainActivity.java:229-238, 260-266` |
| `F-05` | Concrete Defect | Physical GATT server disconnection is ignored for active/pending `serverPipe`, stalling Responder up to 120s | Low | High | `app/src/main/java/house/hearth/NearbyRadio.java:315-327` |
| `F-06` | Concrete Defect | Asynchronous teardown in `BluetoothLink.Session.end()` and `NearbyRadio.Pipe.close()` leaves stale `busy()` state and duplicate UI resets | Low | High | `app/src/main/java/house/hearth/BluetoothLink.java:42, 166-172`<br>`app/src/main/java/house/hearth/NearbyRadio.java:484-508`<br>`app/src/main/java/house/hearth/MainActivity.java:247` |
| `F-07` | Concrete Defect | Failed GATT discovery probes suppress re-probing the same token for 45 seconds | Low | High | `app/src/main/java/house/hearth/NearbyRadio.java:249-255, 269-296` |
| `F-08` | Concrete Defect | Duplicate or out-of-order past `ACK` records are accepted by `SecureChannel.receive()` | Low | High | `core/src/main/java/house/hearth/core/SecureChannel.java:22, 153` |
| `F-09` | Concrete Defect | Minor Android platform hardening gaps (`RECEIVER_EXPORTED`, `startForeground` error path, implied location hardware feature) | Info / Low | High | `app/src/main/java/house/hearth/NearbyService.java:58, 80-82, 96`<br>`app/src/main/AndroidManifest.xml:11-12`<br>`dist/manifest-audit-0.3.0.txt:25-26` |
| `R-01` | Unproven Concern | Simultaneous 5.3 KiB `HELLO` GATT write/indication burst untested on physical OEM BLE stacks | Risk | Medium | `core/src/main/java/house/hearth/core/SecureChannel.java:70-72`<br>`app/src/main/java/house/hearth/NearbyRadio.java:444-476` |
| `R-02` | Design Assurance Risk | Custom `X-Wing` $\rightarrow$ legacy `NoisePSK_XX` $\rightarrow$ `ML-DSA-65` protocol composition and residual JVM key copies | Risk | High | `core/src/main/java/house/hearth/core/SecureChannel.java:34-94`<br>`BC-1.87-source/.../XWingKeyPairGenerator.java:41-74` |

---

## 4. Detailed Findings

### 4.1 Concrete Defects (Confirmed from Source)

---

#### `F-01`: BLE Discovery Scanning Permanently Stops After Pre-Subscription Outgoing Connection Failure
- **Severity:** Medium | **Confidence:** High
- **Affected Code:** `app/src/main/java/house/hearth/NearbyRadio.java:111-132, 371-379`
- **Source Citation:**
  ```java
  // NearbyRadio.java:111-116
  finishProbe(); stopScan(); pauseAdvertising(); clientReady = false;
  main.removeCallbacks(scanWindow); main.removeCallbacks(scanEnd); pendingPeer=peer;
  ...
  if (scanner == null) { pendingPeer=null; throw new IOException("Bluetooth scanner unavailable"); }

  // NearbyRadio.java:128-131
  client=device.connectGatt(context,false,clientCallback,BluetoothDevice.TRANSPORT_LE);
  if(client==null) { beginAdvertising(); listener.error("Could not request this phone."); return; }
  main.postDelayed(clientTimeout,15000);
  } catch(SecurityException | IllegalStateException e) { beginAdvertising(); listener.error("Bluetooth connection could not start."); }

  // NearbyRadio.java:374-378
  else if (state == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
      boolean wasReady = clientReady;
      if (clientPipe != null) clientPipe.close(); else { g.close(); client = null; beginAdvertising(); }
      if (!wasReady) listener.error("Peer declined or disconnected before the request completed.");
  }
  ```
- **Prerequisites:** User is in active Nearby mode and initiates a chat request to a discovered peer that fails before GATT descriptor subscription starts (e.g., transient BLE `status = 133`, peer moves out of range, or peer rejects the connection during service discovery/MTU negotiation).
- **Execution Trace:**
  1. `connect(peer)` (line 111–112) stops scanning and removes both `scanWindow` and `scanEnd` callbacks from `main`.
  2. `scanCallback` resolves `pendingPeer` and calls `openClient(device)` (line 125), which stops the low-latency scan and calls `device.connectGatt(...)`.
  3. Suppose `onConnectionStateChange` fires with `status != GATT_SUCCESS` or `STATE_DISCONNECTED` before `subscribe()` initializes `clientPipe` (line 391).
  4. Line 376 executes the `else` branch: `g.close(); client = null; beginAdvertising();`.
  5. Unlike `cancelConnect()` (line 137) and `closeTransport()` (line 507), line 376 (as well as lines 116, 129, and 131) never reschedules `scanWindow` (`main.postDelayed(scanWindow, 1000)`), and line 376 also leaves `clientTimeout` scheduled on `main`.
- **Violated Invariant & Impact:** Periodic discovery scanning (`scanWindow`) and its 15-second advertising-renewal check never run again during the active Nearby session, even though the UI and foreground notification continue claiming `"Looking for Hearth peers"`.
- **Why Existing Checks Do Not Stop It:** Emulator E2E tests in `ble_e2e.py` test cancellation and decline *after* `onDescriptorWrite` has created `clientPipe` (which goes through `clientPipe.close()` $\rightarrow$ `closeTransport()`, where `scanWindow` is rescheduled at line 507).
- **Recommended Fix:** Extract a helper `resumeDiscovery()` that runs `if (availableNow() && !closed) { beginAdvertising(); main.removeCallbacks(scanWindow); main.postDelayed(scanWindow, 1000); }` and invoke it (after `main.removeCallbacks(clientTimeout)`) at lines 116, 129, 131, and in the `clientPipe == null` branch of line 376.

---

#### `F-02`: Reader/Writer Thread Decoupling in `PING`/`PONG`/`ACK` Causes False Session Termination and `writer` Queue Contention
- **Severity:** Medium | **Confidence:** High
- **Affected Code:** `core/src/main/java/house/hearth/core/SecureChannel.java:129-132, 151-152`; `app/src/main/java/house/hearth/BluetoothLink.java:91, 111-122, 142-153`
- **Source Citation:**
  ```java
  // SecureChannel.java:129-131, 151-152
  public synchronized void pong(long id) throws Exception {
      if (!isReady() || id <= lastPong || id != nextPeerPing-1) throw new IOException("Invalid heartbeat response");
      lastPong = id; send(ByteBuffer.allocate(9).put((byte) PONG).putLong(id).array());
  }
  ...
  if (type == PING && n == 9 && id > 0 && id == nextPeerPing) { nextPeerPing++; return new Event(PING,id,""); }
  if (type == PONG && n == 9 && id > 0 && id == pendingPing) { pendingPing=0; return new Event(PONG,id,""); }

  // BluetoothLink.java:112-121
  SecureChannel.Event event = channel.receive();
  enqueue(() -> {
      checkReady();
      if (event.type == SecureChannel.TEXT) { post(this, () -> listener.received(event.text)); channel.acknowledge(event.id); }
      else if (event.type == SecureChannel.ACK) post(this, () -> listener.delivered(event.id));
      else if (event.type == SecureChannel.PING) channel.pong(event.id);
      else if (event.type == SecureChannel.PONG) {
          heartbeatPending.set(false); if (heartbeatDeadline != null) heartbeatDeadline.cancel(false);
      }
  });
  ```
- **Prerequisites:** An active session where `writer` is busy transmitting multi-chunk BLE messages while incoming `PING`, `PONG`, or `ACK` frames arrive.
- **Execution Trace:**
  1. **State mismatch in `pong(id)`:** When `PING(1)` arrives on the `hearth-handshake` reader thread, `SecureChannel.receive()` immediately increments `nextPeerPing` to `2` and enqueues `channel.pong(1)` onto `writer`. If a second sequential `PING(2)` is read by `receive()` before `writer` finishes its current multi-chunk BLE write and executes `channel.pong(1)`, `nextPeerPing` becomes `3`. When `writer` then runs `channel.pong(1)`, `id != nextPeerPing - 1` (`1 != 2`) evaluates to `true`, throwing `IOException("Invalid heartbeat response")` and terminating the session via `enqueue`'s catch block (`"Secure operation failed. Messages cleared. Review local contacts if an identity changed."`). Compare this with `acknowledge(id)` at line 121, which properly checks `id >= nextReceive` rather than `id != nextReceive - 1`.
  2. **Unnecessary queueing of `PONG` and `ACK` on `writer`:** Neither `ACK` nor `PONG` performs outbound `channel` writes, yet both are queued onto `writer` (`ArrayBlockingQueue<>(32)`). If `PONG` is received by `channel.receive()` just before the 30-second `heartbeatDeadline` while `writer` is blocked on slow BLE writes, `heartbeatPending.set(false)` and `heartbeatDeadline.cancel(false)` wait in `writer`'s queue, allowing `heartbeatDeadline` to fire and kill a live session. Similarly, incoming `ACK`/`PONG` bursts compete with outgoing `TEXT` messages for the 32-slot `writer` queue.
- **Violated Invariant & Impact:** Valid in-sequence control frames can cause false session termination when reader and writer threads progress at different rates.
- **Why Existing Checks Do Not Stop It:** Unit tests in `IdentityTrustTest.java` call `receive()` and `pong()` synchronously on a single thread without `BluetoothLink`'s asynchronous `writer` queue.
- **Recommended Fix:**
  1. In `SecureChannel.pong(long id)`, replace `id != nextPeerPing - 1` with `id >= nextPeerPing` (preserving `id <= lastPong`).
  2. In `BluetoothLink.Session.start()`, once `ready.get()` is `true`, process `ACK` (`post(this, () -> listener.delivered(event.id))`) and `PONG` (`heartbeatPending.set(false); if (heartbeatDeadline != null) heartbeatDeadline.cancel(false);`) directly on the reader thread instead of calling `enqueue(...)`.

---

#### `F-03`: `SecureChannel` Monitor Lock Held Across Blocking BLE Output I/O Stalls Concurrent `receive()`
- **Severity:** Medium | **Confidence:** High
- **Affected Code:** `core/src/main/java/house/hearth/core/SecureChannel.java:104-145`
- **Source Citation:**
  ```java
  // SecureChannel.java:109-118
  public synchronized long sendText(String text) throws Exception {
      if (!isReady()) throw new IOException("Both people must consent first");
      byte[] body = text.getBytes(StandardCharsets.UTF_8);
      try {
          if (body.length == 0 || body.length > MAX_TEXT_BYTES || text.trim().isEmpty())
              throw new IOException("Message must be 1–4096 UTF-8 bytes");
          long id = nextSend++;
          send(ByteBuffer.allocate(9 + body.length).put((byte) TEXT).putLong(id).put(body).array());
          return id;
      } finally { Arrays.fill(body, (byte) 0); }
  }

  // SecureChannel.java:140-145
  public Event receive() throws Exception {
      byte[] encrypted = readFrame(), plain = new byte[encrypted.length];
      try {
          int n = keys.getReceiver().decryptWithAd(null, encrypted, 0, plain, 0, encrypted.length);
          synchronized (this) {
  ```
- **Prerequisites:** An active session transmitting a multi-fragment message over BLE while receiving incoming frames.
- **Execution Trace:**
  1. `writer` calls `sendText()` (or `approve()`, `acknowledge()`, `ping()`, `pong()`), acquiring the `SecureChannel` monitor (`synchronized (this)`).
  2. While holding `this`, `send()` encrypts the frame and calls `writeFrame()` $\rightarrow$ `Pipe.output.write()`.
  3. `Pipe.output.write()` splits a 4,096-byte message into 23 chunks (at MTU 185) or 216 chunks (at fallback MTU 23), blocking up to 10 seconds per chunk on GATT write/indication callbacks.
  4. Concurrently, `hearth-handshake` reads an incoming frame in `receive()`, decrypts it with `keys.getReceiver()`, and blocks at `synchronized (this)` (line 144) until all outbound GATT chunks finish transmitting.
- **Violated Invariant & Impact:** Outbound BLE write latency directly blocks inbound frame processing (`receive()`) and `isReady()` checks, degrading bidirectional responsiveness and delaying incoming `PONG` processing.
- **Why Existing Checks Do Not Stop It:** Loopback socket tests in `SecureChannelTest` write to OS socket buffers instantaneously without multi-chunk GATT ACK latency.
- **Recommended Fix:** Guard outbound encryption and `writeFrame()` with a separate `private final Object sendLock = new Object();` (since `keys.getSender()` and `out` are independent of `keys.getReceiver()` and `in`), reserving `synchronized (this)` for short in-memory state checks and counter updates.

---

#### `F-04`: Unverified Contact Locators Can Trigger `KEY_CHANGED` Against a Verified Contact, Induce Pin Deletion, and Exhaust the 64-Contact Limit
- **Severity:** Medium | **Confidence:** High
- **Affected Code:** `core/src/main/java/house/hearth/core/TrustPolicy.java:18-27`; `app/src/main/java/house/hearth/IdentityStore.java:94-110`; `app/src/main/java/house/hearth/MainActivity.java:229-238, 260-266`
- **Source Citation:**
  ```java
  // TrustPolicy.java:22-25
  for (Contact c : contacts)
      if (c.addresses.contains(address) && !c.key.equals(key)) return Status.KEY_CHANGED;
  for (Contact c : contacts)
      if (c.key.equals(key)) return c.verified ? Status.VERIFIED : Status.KNOWN_UNVERIFIED;

  // IdentityStore.java:100
  if (previous == null && records.size() >= 64) throw new IllegalStateException("Contact list is full (64)");

  // MainActivity.java:262-265
  if (info.trust == TrustPolicy.Status.KEY_CHANGED) {
      dismissDialog(); dialog = SecureUi.show(new AlertDialog.Builder(this).setTitle("Identity changed · connection blocked")
              .setMessage("This radio endpoint previously used a different identity key. It might be a reinstall, another device, or an impersonator. No messages can be sent. Review the old contact independently before forgetting it and reconnecting.")
  ```
- **Prerequisites:**
  - *Scenario A (Verified contact blocked / pin deletion footgun):* An unverified peer previously connected from radio address `A` (via BLE address rotation/collision, static emulator address, or an attacker spoofing `A` during an unverified chat), and a **verified** contact `@sam` later connects from `A`.
  - *Scenario B (Contact store exhaustion):* A user participates in 64 unverified chats over time.
- **Execution Trace:**
  1. In Scenario A, `@sam` completes the X-Wing, NoisePSK, and ML-DSA-65 handshake, proving possession of his pinned verified key `key_sam`.
  2. `TrustPolicy.assess(key_sam, A, contacts)` iterates over all contacts for address `A` *before* checking if `key_sam` is verified. Finding `A` in the unverified peer's `addresses` list, it returns `Status.KEY_CHANGED`.
  3. `MainActivity.verifying()` blocks the chat with `@sam` without displaying *which* remembered contact record owned address `A`, instructing the user: *"Review the old contact independently before forgetting it and reconnecting."*
  4. If the user opens "Remembered contacts" and clicks `"Forget @sam"` (believing `@sam`'s key changed), they delete their verified pin for `@sam` while the unverified contact record still holds `A` and continues blocking `@sam`.
  5. In Scenario B, because `BluetoothLink.checkReady()` calls `store.remember(..., false)` for every unverified chat, accumulating 64 unverified records causes line 100 of `IdentityStore.java` to throw `IllegalStateException("Contact list is full (64)")` on the 65th new peer, terminating all new chats.
- **Violated Invariant & Impact:** Unauthenticated locator history from an unverified peer overrides cryptographic authentication of a pinned verified contact and steers the user toward deleting the verified pin; unverified records can also fill the 64-slot store.
- **Why Existing Checks Do Not Stop It:** `IdentityTrustTest.firstSeenIsNotVerifiedAndLocatorMismatchBlocksEvenOtherKnownKeys` (line 59) explicitly codified `KEY_CHANGED` when a verified contact (`two`) appears at an unverified contact's (`one`) address (`"AA"`), overlooking the UX consequence that the user is not shown that `one` (rather than `two`) caused the conflict.
- **Recommended Fix:**
  1. If `remoteKey` belongs to a `VERIFIED` contact, do not allow an *unverified* contact's (`!c.verified`) historic locator to block it (or remove `address` from the unverified contact upon `remember`).
  2. Include the conflicting contact's `@name` and key prefix in `BluetoothLink.Info` and the `KEY_CHANGED` dialog message.
  3. In `IdentityStore.remember()`, if `previous == null && records.size() >= 64`, evict the oldest unverified (`!c.verified`) contact record if one exists.

---

#### `F-05`: Physical GATT Server Disconnection Is Ignored for Active/Pending `serverPipe`, Leaving Responder Stuck Until Timeout
- **Severity:** Low | **Confidence:** High
- **Affected Code:** `app/src/main/java/house/hearth/NearbyRadio.java:315-327`
- **Source Citation:**
  ```java
  // NearbyRadio.java:320-326
  if (state == BluetoothProfile.STATE_DISCONNECTED) {
      serverDevices.remove(a); mtus.remove(a);
      Runnable idle = idleConnections.remove(a); if (idle != null) main.removeCallbacks(idle);
      // A physical GATT link may also carry a short metadata probe. Logical streams
      // end via CLOSE, write failure, or authenticated heartbeat—not this shared event.
      if (serverPipe == null) { advertising=false; beginAdvertising(); }
  }
  ```
- **Prerequisites:** An initiator subscribes to `TX` (creating `serverPipe` on the responder) and then disconnects at the BLE link layer without delivering the `{1}` GATT `CLOSE` write (e.g., process killed, Bluetooth turned off, or RF drop) before the session reaches `isReady()`.
- **Execution Trace:**
  1. Initiator writes `ENABLE_INDICATION_VALUE` to `CCCD`; Responder creates `serverPipe`, pauses advertising, stops scanning, and prompts the user (30s timeout) or, once accepted, blocks in `PqKem.exchange(false, ...)` waiting on `offer = reader.read()` (120s timeout).
  2. Initiator disconnects physically without sending `{1}`.
  3. `serverCallback.onConnectionStateChange` receives `STATE_DISCONNECTED` for `d` (`serverPipe.device`), removes `a` from `serverDevices`, and does **not** close `serverPipe`.
  4. Because Responder reads first in `PqKem.exchange()` (so no write failure occurs) and heartbeats do not start until `checkReady()`, Responder remains stuck (`busy() == true`, advertising/scanning off) for up to 30–120 seconds.
- **Violated Invariant & Impact:** Bounded teardown on physical link loss is delayed by up to 120 seconds on the responder when the initiator drops during request consent or handshake.
- **Why Existing Checks Do Not Stop It:** `ble_e2e.py` tests process-stop cleanup *after* the chat is `ready` (when heartbeats are active) or via UI cancel/end (which sends `{1}` CLOSE before disconnecting).
- **Recommended Fix:** In `serverCallback.onConnectionStateChange`, when `state == BluetoothProfile.STATE_DISCONNECTED`, if `serverPipe != null && serverPipe.device.equals(d)`, call `serverPipe.close(false);` (since `serverPipe` cannot receive `RX` writes or send `TX` indications once `d`'s LE connection to `server` is disconnected).

---

#### `F-06`: Asynchronous Teardown in `BluetoothLink.Session.end()` and `NearbyRadio.Pipe.close()` Leaves Stale `busy()` State and Causes Duplicate `ended()` UI Rebuilds
- **Severity:** Low | **Confidence:** High
- **Affected Code:** `app/src/main/java/house/hearth/BluetoothLink.java:42, 166-172`; `app/src/main/java/house/hearth/NearbyRadio.java:484-508`; `app/src/main/java/house/hearth/MainActivity.java:247`
- **Source Citation:**
  ```java
  // BluetoothLink.java:42, 166-172
  boolean busy() { return current != null; }
  ...
  void end(String reason) {
      if (!closed.compareAndSet(false, true)) return;
      ...
      pipe.close(); writer.shutdownNow();
      main.post(() -> { if (current == this) { current = null; listener.ended(reason); } });
  }

  // MainActivity.java:247
  devices.addView(button("Cancel request",false,() -> { service.disconnect(); ended("Request canceled."); }));

  // NearbyRadio.java:501-506
  if (!queued && attempt < 10 && !closed) main.postDelayed(() -> closeSignal(attempt+1),100);
  else main.postDelayed(this::closeTransport,200);
  ```
- **Prerequisites:** User cancels a request after GATT connection establishment or attempts to start/receive a new chat immediately after ending a previous session.
- **Execution Trace:**
  1. When the `"Cancel request"` button is clicked after `link.connected()` has set `current = s`, `service.disconnect()` calls `s.end("Conversation ended. Messages cleared.")` (which posts `current = null; listener.ended(...)` to `main`), while the button listener immediately calls `ended("Request canceled.")`. On the next Looper turn, the posted runnable executes `ended("Conversation ended. Messages cleared.")` a second time, rebuilding `home()` and overwriting the status note.
  2. When `Pipe.close()` runs, `listener.closed(this)` is posted immediately (returning the UI to the Home screen), but `clientPipe`/`serverPipe`/`client` remain non-null until `closeTransport()` runs 200ms–1,200ms later. During that window, `service.busy()` returns `true`, causing `MainActivity.requestChat()` (`if (service == null || service.busy()) return;`) to silently drop taps on peer cards.
- **Violated Invariant & Impact:** Transient desynchronization between UI state (Home screen) and radio/session `busy()` state for 200ms–1,200ms after session end, plus duplicate `home()` rebuilds on request cancellation.
- **Recommended Fix:** Make `BluetoothLink.busy()` return `Session s = current; return s != null && !s.closed.get();`, remove the redundant `ended("Request canceled.")` call in `MainActivity.java:247` when `service.busy()` was true (or pass the custom reason into `service.disconnect(reason)`), and clear `clientPipe`/`serverPipe` references before the delayed `closeTransport()` GATT teardown.

---

#### `F-07`: Failed Discovery Probes Suppress Re-Probing the Same Token for 45 Seconds
- **Severity:** Low | **Confidence:** High
- **Affected Code:** `app/src/main/java/house/hearth/NearbyRadio.java:249-255, 269-296`
- **Source Citation:**
  ```java
  // NearbyRadio.java:249-254
  BluetoothDevice d = result.getDevice(); String id=Identity.hex(token); long now = SystemClock.elapsedRealtime();
  Long previous = probed.get(id);
  if (previous != null && now - previous < 45000) return;
  if (probes.size() >= 16) return;
  probed.put(id, now); while (probed.size() > 64) probed.remove(probed.keySet().iterator().next());
  probes.add(new Candidate(d,token)); nextProbe();
  ```
- **Prerequisites:** A transient BLE GATT failure or 5-second timeout occurs while probing a peer's `INFO` characteristic.
- **Execution Trace:** `scanCallback` writes `probed.put(id, now)` before `nextProbe()` connects to the device. If `probe` fails (e.g., BLE collision when two devices start Nearby mode simultaneously), `finishProbe()` closes `probe` but leaves `id` in `probed` with the full 45-second suppression timestamp.
- **Violated Invariant & Impact:** A single failed metadata probe hides a nearby peer for 45 seconds (or prevents refreshing an existing peer before the 90-second stale timeout).
- **Recommended Fix:** Record the full 45-second timestamp in `probed` only upon a successful `INFO` read in `probeCallback.read()`, and use a short backoff (e.g., 5 seconds) if a probe fails.

---

#### `F-08`: Duplicate or Out-of-Order Past `ACK` Frames Are Accepted by `SecureChannel.receive()`
- **Severity:** Low | **Confidence:** High
- **Affected Code:** `core/src/main/java/house/hearth/core/SecureChannel.java:22, 153`
- **Source Citation:**
  ```java
  // SecureChannel.java:153
  if (type == ACK && n == 9 && id > 0 && id < nextSend) return new Event(ACK, id, "");
  ```
- **Prerequisites:** Authenticated peer in a consented session after at least one text message has been sent (`nextSend > 1`).
- **Execution Trace:** Unlike `TEXT` (`id == nextReceive++`), `PING` (`id == nextPeerPing++`), and `PONG` (`id == pendingPing` then `pendingPing = 0`), `ACK` only checks `id > 0 && id < nextSend` without advancing a `nextAck` counter. A peer can send repeated `ACK(1)` frames indefinitely without `SecureChannel` rejecting them.
- **Violated Invariant & Impact:** Minor deviation from `SECURITY.md:36` (`wrong sequence, impossible receipts ... fail closed`). UI impact is contained by `receipts.remove(id)` and the 128-callback `uiPending` bound.
- **Recommended Fix:** Add `private long nextAck = 1;` (or `lastAck = 0`) to `SecureChannel` and enforce `id == nextAck++` (or `id > lastAck && id < nextSend`) in `receive()`.

---

#### `F-09`: Minor Android Platform Hardening Gaps (`NearbyService.java`, `AndroidManifest.xml`)
- **Severity:** Informational / Low | **Confidence:** High
- **Affected Code:** `app/src/main/java/house/hearth/NearbyService.java:58, 80-82, 96`; `app/src/main/AndroidManifest.xml:11-12`; `dist/manifest-audit-0.3.0.txt:25-26`
- **Details & Fixes:**
  1. **`Context.RECEIVER_EXPORTED` on API 33+ (`NearbyService.java:58`):** `registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)` exposes the dynamic receiver to third-party apps. Although `ACTION_SCREEN_OFF` and `BluetoothAdapter.ACTION_STATE_CHANGED` are OS protected broadcasts and `onReceive` re-checks `adapter.isEnabled()`, change `RECEIVER_EXPORTED` to `Context.RECEIVER_NOT_EXPORTED` (which still receives system broadcasts on API 33+).
  2. **`stopNearby()` before `startForeground()` (`NearbyService.java:80-82`):** If `NearbyService` is started via `startForegroundService()` and `visibleNotificationAllowed()` returns `false` at line 80, `stopNearby()` calls `stopSelf()` without calling `startForeground()` first, which causes Android 8+ to throw `ForegroundServiceDidNotStartInTimeException`. Call `startForeground()` before `stopSelf()` or use `startService()` when starting from a foreground Activity.
  3. **Implied `android.hardware.location` requirement (`AndroidManifest.xml:11-12`, `dist/manifest-audit-0.3.0.txt:25-26`):** Requesting `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`) causes AAPT2 to emit an implied required `<uses-feature android:name="android.hardware.location" />`. Add `<uses-feature android:name="android.hardware.location" android:required="false" />` to the manifest.

---

### 4.2 Plausible-but-Unproven Concerns and Design Assurance Risks

#### `R-01` (Unproven Concern): Simultaneous 5.3 KiB `HELLO` GATT Burst Over Physical BLE Radios
- **Affected Code:** `core/src/main/java/house/hearth/core/SecureChannel.java:70-72`; `app/src/main/java/house/hearth/NearbyRadio.java:444-476`
- **Analysis:** Immediately after `hs.split()`, both Initiator and Responder call `send(HELLO)` (~5,300 bytes on wire, carrying the 1,952-byte ML-DSA-65 public key and 3,309-byte signature) before reading the peer's `HELLO`. Because `Pipe.queue` is 16 KiB, this does not deadlock in memory. However, at the BLE radio layer, Initiator issues ~30 sequential `WRITE_TYPE_DEFAULT` GATT writes on `RX` at the exact same moment Responder issues ~30 sequential GATT Indications on `TX` (or ~278 chunks each if MTU negotiation falls back to 23). Real OEM BLE controllers frequently exhibit GATT congestion or 10-second chunk timeouts under simultaneous bidirectional GATT request/indication bursts. Because physical two-phone testing has not been executed (`TESTING.md:23`), this remains unproven on hardware.
- **Recommendation:** Sequence the `HELLO` exchange by role (e.g., Initiator sends `HELLO` then reads Responder's `HELLO`; Responder reads Initiator's `HELLO` then sends its own `HELLO`), eliminating simultaneous bidirectional 5.3 KiB GATT bursts during the handshake.

#### `R-02` (Design Assurance Risk): Custom Protocol Composition and Residual JVM Key Copies
- **Affected Code:** `core/src/main/java/house/hearth/core/SecureChannel.java:34-94`; `BC-1.87-source/org/bouncycastle/pqc/crypto/xwing/XWingKeyPairGenerator.java:41-74`; `BC-1.87-source/org/bouncycastle/pqc/crypto/xwing/XWingKEMGenerator.java:53-72`
- **Analysis:**
  - Hearth's v3 protocol composes an IETF Internet-Draft KEM (`X-Wing`), Southern Storm's legacy `NoisePSK_XX_25519_ChaChaPoly_SHA256` modifier, and post-split `ML-DSA-65` transcript signatures. While our source analysis found no cryptographic flaw in the binding (see Section 5), the composition is custom and lacks a formal security proof or independent human cryptographic audit.
  - Bouncy Castle 1.87's `XWingKeyPairGenerator.genKeyPair()` and `XWingKEMGenerator.generateEncapsulated()` do not zeroize intermediate byte arrays (`seed`, `expanded`, `mlkemSeed`, `skX`, `mlkemSec`) or ephemeral X25519 private keys, and there is no in-session key ratcheting. These limitations are accurately disclosed in `SECURITY.md:11, 78, 84`.

---

## 5. Verified Security Invariants & Rejected False Positives

1. **KEM Secret and Transcript Binding into Noise (`SecureChannel.java:35-41`, `SymmetricState.java:141-150, 463-483`):**
   - *Verified:* Both X-Wing public frames (`offer` and `answer`) are hashed with SHA-256 into the Noise prologue, and the 32-byte X-Wing shared secret is mixed into `ck` and `h` via `mixPreSharedKey`. In all subsequent `mixKey`/`mixDH`/`split` calls, `ck` serves as the HMAC-SHA256 key (`hkdf(ck, data)`). Under standardPRF assumptions on HMAC-SHA256 and IND-CCA2 security of ML-KEM-768, a "record now, decrypt later" quantum adversary who breaks all X25519 keys still cannot recover `ck` or the ChaCha20-Poly1305 transport keys.
2. **ML-DSA-65 Statement Unambiguity, Role Separation, and Key-Substitution Resistance (`PqIdentity.java:41-70`, `SecureChannel.java:68-86`):**
   - *Verified:* `PqIdentity.statement()` concatenates fixed-size fields (`"Hearth/PQ-auth/v3"` [17B], role `1`/`2` [1B], Noise `transcript` [32B], signer classical static key [32B], peer classical static key [32B], signer ML-DSA-65 public key [1952B]) followed by `name.length` [1B] and `name`. Because every preceding field has a fixed byte length, canonicalization/splicing attacks are impossible. Role separation (`initiator` vs `!initiator`) prevents reflection. Contact pins bind both keys via `SHA-256("Hearth/PQ-identity/v3" || classicalPublic || pqPublic)`, preventing an attacker who compromises a classical X25519 key from substituting their own ML-DSA-65 key against a verified contact.
3. **Rejection of Classical Fallback and v0.2 Pin Promotion (`SecureChannel.java:28-36`, `IdentityStore.java:20-23`):**
   - *Verified:* `SecureChannel` mandates a 64-byte hybrid identity and unconditionally executes `PqKem.exchange()` and `HELLO` verification before returning a channel. `IdentityStore` uses a distinct v3 namespace (`identity-v3`, `hearth.identity.wrap.v3`), leaving v0.2 classical contacts unpromoted.
4. **Canonical and Non-Low-Order X25519 Validation (`Identity.java:34-50`, `PqKem.java:29-37`, `SecureChannel.java:53-60`):**
   - *Verified:* All remote X25519 public keys (X-Wing encapsulation key, X-Wing ciphertext key, Noise ephemeral key, and Noise static key) pass through `Identity.requirePublic()`, which enforces canonical encoding ($< 2^{255}-19$) and rejects low-order points before `split()`.
5. **Remote Verification Claim Isolation (`SecureChannel.java:102, 145-147`, `BluetoothLink.java:66-67, 134-135`):**
   - *Verified:* A peer's `APPROVE` verified byte (`plain[1] == 1`) only sets `remoteVerified` inside `SecureChannel` and is never used by `BluetoothLink` or `IdentityStore` to mark a contact verified locally.
6. **Window Overlay and Screenshot Protection (`SecureUi.java:13-59`, `MainActivity.java:49, 155-333`):**
   - *Verified:* `MainActivity` and every `AlertDialog` pass through `SecureUi.protect()`, setting `FLAG_SECURE`, `setHideOverlayWindows(true)` (API 31+), and `TouchGuard` before the window is shown.

---

## 6. Prioritized Follow-Up Remediation & Test Plan

1. **Fix BLE Discovery Recovery on Failed Outgoing Connections (`F-01`):**
   - Update `NearbyRadio.connect()`, `openClient()`, and `clientCallback.onConnectionStateChange()` (when `clientPipe == null`) to cancel `clientTimeout` and reschedule `scanWindow`.
   - *Test:* Add a unit/instrumentation test simulating a failed `connectGatt` (`status = 133` before `subscribe()`) and assert that `scanWindow` remains scheduled.
2. **Decouple `SecureChannel` Send/Receive Locks and Fix `PING`/`PONG`/`ACK` Queueing (`F-02`, `F-03`, `F-08`):**
   - Introduce a dedicated `sendLock` in `SecureChannel` for outbound `send()` calls so `receive()` never blocks on BLE GATT writes.
   - Change `SecureChannel.pong(id)` from `id != nextPeerPing - 1` to `id >= nextPeerPing`, add sequential `nextAck` checking for `ACK` frames, and handle `ACK`/`PONG` events directly on the reader thread in `BluetoothLink`.
   - *Test:* Add a JUnit test in `IdentityTrustTest` where two sequential `PING` frames are read by `receive()` before `pong(1)` and `pong(2)` are invoked.
3. **Harden `TrustPolicy` and `IdentityStore` Against Unverified Locator Conflicts (`F-04`):**
   - Do not allow an unverified contact's historic radio address to trigger `KEY_CHANGED` against a cryptographically authenticated `VERIFIED` contact; display the conflicting contact's `@name` and key prefix in the `KEY_CHANGED` dialog; and evict the oldest unverified contact when the 64-entry store is full.
   - *Test:* Update `IdentityTrustTest` and `SmokeRunner` to verify that a verified contact connecting from an unverified contact's old address is not blocked, whereas an unknown key at a verified contact's address is still blocked with the verified contact's name shown.
4. **Sequence `HELLO` Frames and Clean Up GATT Disconnect / Probe Backoff (`F-05`, `F-06`, `F-07`, `F-09`, `R-01`):**
   - Sequence `HELLO` writes/reads by role (`initiator` writes then reads; `responder` reads then writes) to eliminate simultaneous 5.3 KiB GATT bursts (`R-01`).
   - Close `serverPipe` on `STATE_DISCONNECTED` when `serverPipe.device.equals(d)` (`F-05`), clear ` busy()` state synchronously (`F-06`), apply the 45-second `probed` cooldown only after a successful `INFO` read (`F-07`), and switch `receiver` to `Context.RECEIVER_NOT_EXPORTED` on API 33+ (`F-09`).
5. **Execute Two-Physical-Phone Acceptance (`TESTING.md:102-124`):**
   - Execute the complete 17-item physical-phone checklist across heterogeneous Android versions/OEMs before relying on Hearth 0.3.0 outside controlled testing.
