# Navipilot repository instructions

## Build, test, and lint

Run commands from the repository root. On Windows use `gradlew.bat`; on
macOS/Linux replace it with `./gradlew`.

```powershell
# Android builds
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleRelease

# Kotlin static analysis
.\gradlew.bat detekt

# All Android unit tests
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:testDebugUnitTest :carplay-shared:testDebugUnitTest :carplay-host:testDebugUnitTest

# One test class or one test method
.\gradlew.bat :app:testDebugUnitTest --tests "com.navipilot.amap2tesla.audio.LatestPcmStoreTest"
.\gradlew.bat :app:testDebugUnitTest --tests "com.navipilot.amap2tesla.audio.LatestPcmStoreTest.publish_exposesLatestPcmWithItsFormat"
.\gradlew.bat :carplay-shared:testDebugUnitTest --tests "com.shilapi.xcertplay.transport.Iap2ProtocolTest"

# Device/instrumentation tests
.\gradlew.bat :app:connectedDebugAndroidTest

# Commerce service tests
python -m pip install -r web\commerce\requirements.txt
python -m unittest discover -s web\commerce\tests -p "test_*.py"
python -m unittest web.commerce.tests.test_commerce_app.CommerceApiTest.test_paid_callback_grants_projection_entitlement_once
```

The default Android ABI is `arm64-v8a`. Build both supported ABIs with:

```powershell
.\gradlew.bat :app:assembleDebug -Pnavipilot.abis="arm64-v8a,armeabi-v7a"
```

Release builds require the signing values in machine-local `local.properties`;
never commit that file or its secrets. The app uses Java/Kotlin JVM 11,
compile SDK 36 and target SDK 35, AIDL, Compose, and NDK-built CarPlay native
code. APKs are written under
`app/build/outputs/apk/`.

## Architecture

- This is a multi-module Android app (`app`, `carplay-shared`, `carplay-host`) plus an independent Flask service in
  `web/commerce`. `MainActivity` hosts the Compose application in
  `ProjectionHome`, whose pages cover setup, Android virtual-display
  projection, wireless CarPlay, and sponsorship. Page
  transitions deliberately stop incompatible projection services so only one
  browser video source owns the shared ports and network resources.
- Android app projection flows from `ProjectionHome` to the foreground
  `ProjectionService`. The service binds a Stellar/Shizuku UserService through
  `IPrivilegedDisplayService`; `PrivilegedDisplayService` runs with shell
  identity to create the virtual display, launch/move apps onto it, inject
  browser input, and enable the phone hotspot. `MjpegEncoder` publishes frames
  to `LatestFrameStore`, and `LocalProjectionServer` exposes the browser page,
  MJPEG stream, health JSON, app icons, and WebSocket control channel.
- `app/src/main/assets/amap2tesla_player.html` is the Tesla/LAN browser client.
  It consumes `/stream` and `/health`, sends normalized pointer/key/viewport
  messages over the control WebSocket, and can switch among allowed installed
  apps. `LocalProjectionServer` is the authoritative browser protocol and
  validation boundary.
- Connection mode is explicit. LAN mode advertises the current local IPv4.
  Tesla mode uses `TeslaVirtualIpService` to create `6.6.6.6/32`, while
  the privileged service enables the hotspot before projection starts.
  `TeslaVirtualIpService` intentionally retires the active VPN and retains the
  original TUN descriptor so the fixed address remains registered without
  routing all phone traffic through an active VPN.
- Wireless CarPlay lives in `carplay-shared`/`carplay-host`
  and is integrated into the app's Compose host by `ProjectionHome`.
- `ProjectionState` is a volatile process-local
  service/UI bridges. Compose polls them via `statusTick`; service lifecycle,
  notifications, wake locks, executors, and persistent mode state remain owned
  by the corresponding foreground service.
- Sponsorship/update operations are implemented by `SponsorshipClient`,
  `SponsorshipOption`, and `web/commerce/commerce_app.py`. Projection features
  do not require entitlement. The Flask service uses SQLite for sponsor orders,
  legacy compatibility, devices, and the APK release manifest.

## Repository conventions

- Do not bypass the existing startup state machine in `ProjectionHome`.
  Environment readiness auto-enters projection only once per activity
  lifetime; Tesla VPN permission/preparation must finish
  before `ProjectionService.start`.
- Treat the privileged AIDL as a versioned cross-process contract. When
  `IPrivilegedDisplayService.aidl` changes incompatibly, also bump the
  `processNameSuffix("privileged-vN")` in `ProjectionService` so Stellar does
  not reuse a stale UserService process.
- Keep privileged/vendor operations explicit and diagnosable. Hotspot startup
  intentionally tries standard tethering APIs, legacy APIs, and the system
  settings UI fallback; return `READY:` or `ERROR:` details rather than
  silently claiming success.
- Preserve `ProjectionService` recovery behavior: a Stellar binder disconnect
  tears down only the invalid display/encoder, keeps the local server alive,
  and retries the UserService. User-requested stops must still prevent
  automatic restart. Pair every long-lived executor, wake lock, display,
  encoder, server, and UserService binding with owner cleanup.
- Do not convert the Tesla fixed-address implementation into a long-lived
  active VPN. Readiness requires both the `6.6.6.6` interface and the
  descriptor owned by this app process. Tesla URLs use the fixed address;
  LAN URLs use the actual local IPv4.
- Preserve the browser protocol when changing server or UI code. Keep control
  coordinates normalized to `0..1`, validate launch packages against the
  advertised installed-app list, and retain `/health` fields used by browser
  reconnection diagnostics. The MJPEG response uses `Connection: close`
  intentionally for Tesla Chromium stability.
- Keep `PLAYER_REVISION` identical in `LocalProjectionServer.kt` and
  `amap2tesla_player.html`. Increment both sides of the relevant
  pair when browser assets or protocol behavior change so connected browsers
  reload the current player.
- The app has no projection entitlement gate or daily trial accounting.
  Sponsorship is voluntary. Do not grant membership or licenses from a browser
  return page; only validated payment callbacks or server-side order refresh
  may update legacy license-compatible state.
- Never log or expose bearer tokens, Z-Pay keys, session secrets,
  signing credentials, or recovery codes. Keep payment amounts in integer
  cents and preserve idempotent callback handling and exact amount/signature
  checks in the commerce service.
- Put Android unit tests under `app/src/test/java/com/navipilot/...`. Existing
  tests use JUnit 4 assertions and `// Given` / `// When` / `// Then` sections.
  Commerce tests use `unittest`, a temporary SQLite database/release directory,
  and Flask's test client.
- Treat `参考代码资料/` and `open-headunit-main/` as reference material, not
  production source. Implement application changes in `app/` or
  `web/commerce/` unless the task explicitly targets a reference project.
