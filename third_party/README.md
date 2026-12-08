# Third-party sources

## Noise-Java (MIT)

- Upstream: https://github.com/rweather/noise-java
- Pinned commit: `49377b6dfc6a1e75740bce2318118291a57c0d6e`
- Production sources under `core/src/main/java/com/southernstorm/` are copied unchanged.
- Upstream tests under `core/src/test/java/com/southernstorm/` are copied, except `UnitVectorTests.java` loads the pinned local fixture rather than downloading it during tests, and asserts that vectors ran.
- License: `noise-java-LICENSE.txt`; individual copyright notices are preserved.
- Upstream describes this as a reference implementation. No independent application security audit is claimed.

## Noise-C published vectors (MIT)

- Upstream: https://github.com/rweather/noise-c
- Pinned commit: `5d0a74760320e5486ced302e36ccad91606aac43`
- Fixture: `tests/vector/noise-c-basic.txt`, copied to `core/src/test/resources/noise-c-basic.txt`.
- License: `noise-c-LICENSE.txt`.
- Includes 480 vectors for different handshakes/algorithms, not just F1rth's chosen suite.

## Bouncy Castle 1.87 (MIT) — v3 app runtime

- Upstream: https://github.com/bcgit/bc-java (release tag `r1rv87`).
- Artifact: `org.bouncycastle:bcprov-jdk18on:1.87`, downloaded over Maven Central HTTPS, vendored under `bcprov/`.
- SHA-256: `12d2d3dd82a9ec15e92ec7c7943ee64f6097c6dc12c07e984f1693b77565b9aa`; checked by Gradle before compilation.
- License: `bcprov/LICENSE.txt`; included in Android assets. This is not the BC FIPS build/product.
- Lightweight X-Wing and ML-DSA-65 APIs are used; no replacement JCA provider is registered. No runtime dependency download.
- X-Wing combines final FIPS-203 ML-KEM-768 and X25519 with its specified SHA3-256 combiner. BC comments reference draft-connolly-cfrg-xwing-kem-07; the fixed wire construction/sizes are also described in revision -09: https://www.ietf.org/archive/id/draft-connolly-cfrg-xwing-kem-09.html . This draft is work in progress, not an RFC.
- Three published X-Wing vectors from `r1rv87/core/src/test/java/org/bouncycastle/pqc/crypto/test/XWingTest.java` are copied as data to `core/src/test/resources/xwing-vectors.properties` (MIT); tests check public/private encoding, ciphertext and shared secret, not just roundtrip.
- ML-DSA is the standardized FIPS-204 algorithm. Application tests cover signature/role/transcript/key/handle binding and rejecting an authenticated-but-forged introduction. They are not a FIPS certification or complete NIST validation suite.
- F1rth's X-Wing → legacy NoisePSK → signed-identity composition is custom and unaudited; upstream primitive implementation/review does not establish this application's security.

## Build/test dependencies (not app runtime dependencies)

- Android Gradle Plugin 8.9.2 / Android SDK: Google Android tooling, respective upstream licenses.
- Gradle wrapper 8.11.1: Apache-2.0, https://github.com/gradle/gradle/blob/v8.11.1/LICENSE . Distribution SHA-256 pinned in `gradle-wrapper.properties`.
- JUnit 4.13.2: Eclipse Public License 1.0.
- JAXB API 2.3.1: CDDL-1.1 / GPL-2.0 with Classpath Exception; used only by upstream tests' Java 8 hex parsing utility, not packaged in the Android app.
