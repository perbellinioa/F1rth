# Hearth 0.1.0 — local security review

> Historical baseline review. H-01 and the failed reruns were subsequently addressed/investigated in **0.1.1**; see [FIXES.md](FIXES.md) for the patch, controlled regression results, and current artifact. The evidence and conclusions below describe 0.1.0, not the updated build.

## Executive summary

**Result: one reproduced, conditional UI-hardening finding; no critical/high-severity issue identified in this bounded review. This is not a certification that the app is secure.**

The finding concerns **verification approval under a third-party application overlay**, not broken Bluetooth encryption. A malicious app already granted Android's special “draw over other apps” permission can interfere with the visual comparison ceremony. Hearth does not reject those obscured confirmation touches or request overlay hiding. The unchanged release accepted an approval tap underneath a single 75%-opacity overlay in an emulator test. An OS-level control with two overlapping overlays blocked the same touch, so the finding is not based solely on privileged `adb input tap` behavior.

The cryptographic/session tests exercised failed approvals, cross-session and opposite-direction ciphertext, tampering, malformed records, invalid Unicode, bounded frame lengths, and concurrent sends. They did not demonstrate an encryption or authentication bypass by a nearby Bluetooth-only attacker.

**Independence disclosure:** this review was conducted in the same assistant session that wrote Hearth. A separate immutable source snapshot, independently maintained static analyzer/rules, newly written adversarial harness, and unmodified signed APK were used, but **no independent human auditor or separately instantiated reviewing model participated**. Calling this a Trail of Bits/Semgrep audit of Hearth would be incorrect. Their published guidance/tools were used; neither company reviewed or endorsed the app.

**Release status:** production source, APK, source archive, and signing keys were not changed. Review files and test-only proof-of-concept source are under `security-review/`. The overlay test app was removed from the emulator.

## Scope and artifact identity

Reviewed baseline:

- Application ID `house.hearth`, version `0.1.0`, minimum API 26, target API 35.
- APK SHA-256: `220a2658c89e4afd9069a024ba435585c077915b6950b753ed3f6aed1bfb0072`.
- Source archive SHA-256: `7a899f08fe90950422a0d00e95949b728f855c1543b2bb8683e12de430cbbdc9`.
- Source copied from the existing source archive; all 74 source/archive entries hashed in `evidence/source-manifest.json`. App source was compared byte-for-byte against the live project after testing.
- Private `.signing/`, `signing.properties`, user credentials, and unrelated home-directory files were excluded from the snapshot and scanner target.

Manual coverage: all three first-party production Java files, manifest/resources/build configuration, test/build scripts, existing threat-model documentation, and selected reachable Noise library paths (factory selection, randomness, transport AEAD, DH handling, handshake/key destruction). **The complete upstream cryptographic implementation was not independently audited line-by-line.**

Testing used Android 15/API 35 emulators and JDK 17. No physical phones, older Android runtime, RF equipment, or real-world timing/side-channel measurements were available.

## Reliable public security tooling checked

Only official company/firm GitHub organizations were considered for agent tooling. Downloaded repositories were inspected as data, not automatically installed as plugins or hooks.

| Source | Provenance and pin | Use / decision |
|---|---|---|
| [Trail of Bits Skills](https://github.com/trailofbits/skills) | Official `trailofbits` organization; its website links back to the organization and skills. Commit `196a9073ab10d35bacf111f945e02c00b2c6883a` | Read audit-context-building, sharp-edges/Java references, static-analysis/Semgrep guidance, and finding-verification guidance. Adapted applicable principles manually. Did **not** claim to execute their complete subagent workflows. |
| [Trail of Bits Semgrep rules](https://github.com/trailofbits/semgrep-rules) | Commit `31390b3a99c04c81522d1b37c8d1900aa2dd4094` | Local JVM and generic rule scans. |
| [Semgrep official rules](https://github.com/semgrep/semgrep-rules) | Commit `16b9e6d45f10649f6a531ec4838ed9924372c3bc` | Local Java/Android and generic rule scans. |
| [Semgrep Guardian](https://github.com/semgrep/guardian) | Official `semgrep` organization; commit `653bd65347baf7f9fcfbf4f5376dee12599eb61b` | Inspected README. **Not enabled:** its documented scanning flow sends edited files to `scanner.semgrep.ai`. Disabling telemetry alone does not disable that code upload. |
| [Snyk Agent Scan](https://github.com/snyk/agent-scan) | Official `snyk` organization repository metadata checked | Not run: it targets AI agents/MCP/skills, not the Android app's Bluetooth protocol. |

Relevant guidance links: [sharp edges](https://github.com/trailofbits/skills/tree/196a9073ab10d35bacf111f945e02c00b2c6883a/plugins/sharp-edges), [audit context](https://github.com/trailofbits/skills/tree/196a9073ab10d35bacf111f945e02c00b2c6883a/plugins/audit-context-building), [finding verification](https://github.com/trailofbits/skills/tree/196a9073ab10d35bacf111f945e02c00b2c6883a/plugins/fp-check). Trail of Bits' guidance is published under CC BY-SA 4.0; this report attributes its use, without copying/installing those skills into Hearth.

### Privacy of the actual scan

Semgrep OSS `1.182.0` was installed in a temporary Python virtual environment, not into the app. It ran with local pinned rules, `--oss-only --metrics=off --disable-version-check`, a fresh temporary HOME, and no Semgrep token. Crucially, the scan ran inside **`unshare -Urn` with no network interface enabled**: the scanner could not upload source. The separate Java harness ran in its own network namespace with only loopback enabled.

No cloud scanner, Guardian hook, external reviewing model, API-based code upload, or automatic global skill installation was used. Downloading public tools/rules and querying public upstream metadata did use the build machine's network.

## Architecture and trust-boundary review

1. **Bluetooth discovery names/addresses are unauthenticated.** They are displayed only as candidates. Name control/bidi-format characters are stripped; names are not used as cryptographic identities.
2. **Request acceptance is distinct from cryptographic identity verification.** Incoming connections must be accepted before Noise negotiation; pending requests expire after 30 seconds. An active/pending session prevents a second socket joining it.
3. **Suite selection is fixed.** `SecureChannel.java:12` chooses `Noise_XX_25519_ChaChaPoly_SHA256`; the prologue is `Hearth/direct/v1`. The peer cannot negotiate an alternate cipher or algorithm. Both static and ephemeral identities are fresh per connection.
4. **Approval is two-sided.** `SecureChannel.java:56–74,84–106` gates text on both approval bits. These are set through the local action and an authenticated transport record, not a plaintext discovery name or arbitrary intent extra.
5. **Authentication depends on an independent human comparison.** The displayed 128-bit transcript fingerprint binds the handshake, not a remembered account. A MITM can create two sessions, but is expected to be detected when the full authentic displays are compared. This is why the overlay finding matters.
6. **Messages use directional Noise transport keys/nonces.** The reviewed ChaChaPoly implementation checks a full authentication tag before plaintext decryption and rejects nonce wrap. Published test vectors pass, but this is not a side-channel/implementation audit.
7. **Framing/record parsing are bounded.** Four-byte lengths are checked against 1–8,192 before allocation. Text is strict UTF-8, at most 4,096 bytes, with sequential IDs. Authenticated parse errors and AEAD errors reach session termination in `BluetoothLink` rather than triggering a retry/fallback in the app.
8. **Lifetime/concurrency:** one reader and a bounded single writer serialize directional operations/UI callbacks. Main-thread callbacks are tied to the current nonclosed session. Socket close interrupts I/O; tasks are stopped before key destruction. Background teardown has explicit exceptions for external Bluetooth/settings flows before a verified chat.
9. **Persistence/exposure:** no app database or message file path was found. Histories are view/string objects, not forensic zeroization. Release package inspection confirms no INTERNET permission, backups disabled, and a non-debuggable build. Main and verification screenshot attempts on the tested release did not disclose the app UI.

## H-01 — Verification approval accepts touches under an application overlay

**Severity:** Medium, conditional / defense-in-depth. **Status:** reproduced on the unchanged signed release, Android 15 emulator. **Not fixed in this review.**

### Prerequisites and impact

The adversary must already have a separate app installed on the victim's phone and granted **SYSTEM_ALERT_WINDOW / “draw over other apps”**. A nearby Bluetooth-only attacker does not acquire this ability through Hearth. Root and Accessibility permission were not needed by the test app.

An overlay can cover or counterfeit the comparison display while allowing a tap to reach the real approval button. This weakens the human verification ceremony and could assist a combined UI-deception/MITM attack. **The test demonstrated display interference plus acceptance of an obscured local approval; it did not demonstrate a complete two-victim MITM or extract chat messages or keys.** Remote approval is still separately required, and no Noise cryptographic invariant was bypassed.

This finding extends the threat model to a hostile local app with a special user-granted permission. If all such local visual interference is considered a compromised-endpoint exclusion, treat it as a hardening gap rather than an in-scope remote vulnerability. It is still worth fixing in a security-focused messenger.

### Root cause and source locations

- `app/src/main/java/house/hearth/MainActivity.java:155–172`: incoming acceptance and fingerprint dialogs create ordinary positive buttons; the approval listener directly calls `link.approve()`.
- No obscured/partially-obscured touch rejection is applied to those controls or to their dialog windows.
- No `Window.setHideOverlayWindows(true)` request or `android.permission.HIDE_OVERLAY_WINDOWS` declaration is present for supported Android 12+ devices.
- `MainActivity.java:52` sets `FLAG_SECURE`. That is a screenshot/display-capture mitigation, **not** an overlay/tapjacking defense.

### Reproduction and control

A small, locally built test app under `poc/overlay/` declares SYSTEM_ALERT_WINDOW, no INTERNET permission, and a nonexported service. It displays an unrelated full-area TYPE_APPLICATION_OVERLAY, NOT_FOCUSABLE/NOT_TOUCHABLE, with a counterfeit comparison banner. The release was neither resigned nor modified.

The final controlled test used emulator touch-device events (`poc/native_tap.py @772,1659`), not just privileged shell tap injection. The UI bounds were recorded before the overlay was installed.

1. Open Hearth verification between two release app instances.
2. Show **two overlapping 0.75-alpha windows from the test UID**. Combined opacity is `1 - (1 - 0.75)^2 = 0.9375`, above Android's allowed pass-through threshold. The same touch was blocked; the verification dialog remained visible.
3. Remove the second window, leaving **one 0.75-alpha window**. Its window/input presence was recorded immediately before the touch. The identical touch was delivered and the UI changed to **“Verified by you · waiting for the other person…”**.
4. Remove/uninstall the overlay test app.

Evidence: `overlay-control-input.txt`, `overlay-control-tap.txt`, `overlay-control-after.txt`, `overlay-single-input.txt`, `overlay-single-tap.txt`, `overlay-single-after.txt` under `evidence/`. The control proves Android's default occlusion protection is active but insufficient to enforce Hearth's comparison-screen policy for a permitted translucent overlay.

Earlier attempts to use a single requested alpha of 0.95 as a blocking control were **discarded**: InputDispatcher showed Android had capped its effective alpha to approximately 0.799805. Those earlier raw artifacts are retained for transparency; they are not the proof used for this finding.

### Recommended remediation

- On API 31+, request the normal `HIDE_OVERLAY_WINDOWS` permission and call `setHideOverlayWindows(true)` for sensitive Activity **and dialog windows**.
- Reject security-sensitive touches with `FLAG_WINDOW_IS_OBSCURED`, and where available `FLAG_WINDOW_IS_PARTIALLY_OBSCURED`. Apply this to the actual dialog/button event path, not only the Activity's underlying view.
- Retain explicit user rejection/timeout paths and all current encrypted consent checks.
- Regression test: the single-window 0.75-alpha attack must not approve; unobscured approval must still succeed; test supported older Android versions and physical devices.

Platform reference: [Android tapjacking risks and mitigations](https://developer.android.com/privacy-and-security/risks/tapjacking).

## Static-analysis triage — five warnings, not five vulnerabilities

Semgrep reported **5 findings**, **0 scan errors**, scanning **57 files** with **369 applicable rules run** (406 rules loaded). Java rules apply to 32 Java files; generic rules also inspected other snapshot files. Tests/androidTest were intentionally excluded from the production scan; the scanner also reports default ignore exclusions in its log. OSS mode has **no Pro cross-file analysis**. This is not a whole-program proof.

| Warning | Resolution |
|---|---|
| Exported Activity in AndroidManifest.xml | Expected launcher exposure. The Activity does not consume untrusted intent extras to authorize chat, disclose data, or select a peer automatically. Exported alone is not a vulnerability here; turning it off would break normal launcher use. |
| Custom SHA256 digest implementation | Bundled upstream reference fallback; the app normally obtains platform SHA-256 through Noise's factory. The scanner does not demonstrate a cryptographic flaw. Retain as an assurance/dependency-review concern. |
| Custom SHA512 digest implementation | Not selected by Hearth's fixed SHA256 suite. No peer-controlled suite selection found. Not a demonstrated attack path. |
| Custom Blake2b digest implementation | Not selected by the fixed suite. Not a demonstrated attack path. |
| Custom Blake2s digest implementation | Not selected by the fixed suite. Not a demonstrated attack path. |

Raw findings and coverage: `evidence/semgrep.json`, `evidence/semgrep.log`. Independently of those warnings, the **reachable X25519/ChaChaPoly reference implementations still need expert review or migration to suitably reviewed maintained primitives** before high-risk use.

## Tests and negative checks

- Newly written `poc/ReviewProbe.java`: **136 passing assertions**. Includes 48 targeted first-delivery ciphertext bit flips, 64 random unauthenticated records, cross-session/opposite-direction ciphertext rejection, one-sided approvals, authenticated malicious records, Unicode validation, oversized lengths, unexpected handshake payloads, 32 fresh fingerprints, and 200 simultaneous ordered messages in each direction. These are bounded regression/adversarial checks, **not coverage-guided fuzzing or proof of security**.
- Baseline suite rerun in the snapshot: **27 JUnit methods, zero failures/errors**, including **480 Noise-C vectors** inside one method.
- Snapshot debug/release lint: **zero issues**.
- Signed release verification and package permission/non-debuggable inspection: passed.
- Screenshot attempts and current-window inspection: no disclosure demonstrated on API 35. Explicit protection of every dialog remains sensible across older/OEM versions; a missing per-dialog flag was not reported as a proven screenshot leak.

Additional end-to-end radio/UI rerun outcomes are recorded in `evidence/release-e2e*.log`; see the execution notes below rather than treating every automation attempt as clean.

## Assurance gaps and next priorities

1. Fix H-01, validate with the same controlled overlay test, and independently review the patch.
2. Obtain an actual independent reviewer for the handshake composition, reference crypto dependency, state machine, Android lifecycle, and user verification ceremony. Skills/static tools do not replace that.
3. Test physical phones, Android 8–11/12+ permission differences, OEM screenshot behavior, lock/multiwindow/permission-flow transitions, Bluetooth disruptions, simultaneous requests, and hostile radio peers.
4. Add state-machine/property-based fuzzing and coverage-guided parsing tests. Expand beyond the bounded random tests here; run a documented long-duration campaign.
5. Review dependency advisories/maintenance and build supply-chain verification. The vendored Noise commit dates to 2022-08-02; age is **not itself a vulnerability**, and this review did not establish a CVE in it. No comprehensive dependency/advisory or constant-time audit was completed.
6. Consider rate-limiting/blocking repeat requests from a paired nuisance peer. Existing single-session/30-second bounds limit resource usage but do not eliminate prompt spam. No message disclosure was demonstrated through that behavior.
7. Retain the existing limitations: no Double Ratchet or per-message post-compromise recovery, no persistent identities, no house-membership proof from Bluetooth range, and no reliable Java string forensic erasure.

## Execution notes / evidence integrity

- The final overlay control is the two-window-versus-one-window touch-device experiment above. The earlier single-0.95 control failed because Android capped the opacity; its failed expectation is explicitly not counted as an application failure or additional vulnerability.
- A review-only overlay service also produced a permission-denied setup error during an earlier installation attempt. That process was `house.hearth.review.overlay`, **not Hearth**. The successful controlled test recorded the special app-op and active overlay windows and removed the test package afterward.
- A post-probe E2E automation attempt reached verified chat but failed to type/send its complete expected phrase (the sender still displayed the partial draft `Tea`). Its raw failure is retained in `release-e2e-first-attempt.log`. After cold-restarting both emulators, a second attempt failed earlier, waiting for an incoming request (`release-e2e-clean-boot.log`). **Neither rerun passed.** The first suggested input-automation trouble; the second could involve emulated Bluetooth/pairing or an application interoperability issue. The cause was not established. Earlier implementation-phase E2E passes do not erase these failures; further radio/UI reliability investigation is required. No security or delivery-success claim in this review relies on a successful full E2E rerun.
- All production/source-archive bytes remained at their recorded hashes. The report and proof-of-concept code are new review artifacts only.
