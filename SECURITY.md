# Security status

Mika is alpha software, not independently audited. Do not use it for banking or sensitive accounts before validation.

## Source-level checks
- No Mika analytics SDK or application collection backend is present in the reviewed source.
- HTTPS top-level navigation only; HTTP typed URLs are upgraded. Non-web schemes and URLs containing embedded credentials are rejected.
- GPC and strict tracking protection are configured in GeckoView; site compliance and actual traffic are not verified.
- Camera, microphone, location and other site permissions are denied by default. Private tabs use FLAG_SECURE and are excluded from Mika history and favorites.
- Debug builds remain debuggable and use an ephemeral debug signing key; do not treat them as production releases.

## Open verification tasks
- Compile and run Rust tests, Gradle build, verify APK signature and checksum.
- Install on a physical ARM64 device; test URL bar, redirects, certificate errors, private sessions, memory eviction, navigation permissions and clearing site data.
- Verify extension filtering on regular and private pages; check startup race before extension activation and failures. Gecko tracking protection is not equivalent to uBlock Origin.
- Inspect actual network traffic, DNS, Gecko background services, crash handling and extension updates.
- Pin extension package and hash, Cargo.lock and dependency verification; audit dependencies and maintain security updates. Current AMO download is hash-checked but follows latest release.
- Verify APK licensing and corresponding source availability before public distribution.
- Test low-memory devices and measure PSS. Unloaded pages lose their live state.
- Set up stable release signing with a private key outside the repository before public release.

Report issues privately to the repository owner. Do not include credentials or personal browsing data.
