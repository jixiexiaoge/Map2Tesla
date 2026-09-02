# Navipilot repository instructions

## Build, test, and lint

Run commands from the repository root. On Windows, use `gradlew.bat`; on
macOS/Linux, use `./gradlew`.

```powershell
# Build
.\gradlew.bat assembleDebug
.\gradlew.bat assembleRelease  # requires release-signing values in local.properties

# Static analysis
.\gradlew.bat detekt

# Unit tests
.\gradlew.bat test
.\gradlew.bat :app:testDebugUnitTest --tests "com.example.navipilot.NetworkClientTest"
.\gradlew.bat :app:testDebugUnitTest --tests "com.example.navipilot.AmapDataMappingTest.测试区间测速启点映射 CAMERA_TYPE_8 到 nSdiType_2"

# Device tests
.\gradlew.bat connectedAndroidTest
```

The default ABI is `arm64-v8a`. Build for both supported ABIs with:

```powershell
.\gradlew.bat assembleDebug -Pnavipilot.abis="arm64-v8a,armeabi-v7a"
```

`local.properties` is machine-local and must not be committed. It supplies the
Android SDK location and, when needed, API keys and release-signing values.
The app module targets Java/Kotlin JVM 11; Gradle memory settings in
`gradle.properties` are intentionally high for the Android build.

## Architecture

- `MainActivity` is deliberately split: it coordinates `MainActivityCore`
  (shared state and business operations), `MainActivityUI` and
  `MainActivityUIComponents` (Compose rendering), and
  `MainActivityLifecycle` (initialization, permissions, and cleanup). Keep
  changes in the appropriate collaborator rather than concentrating behavior
  in the activity.
- `MainActivityCore.carrotManFields` is the shared navigation and vehicle state.
  `CarrotManFields` distinguishes the data serialized to the comma3 UDP 7706
  protocol from app-only fields. `CarrotManNetworkClient.build7706Payload` is
  the authoritative serialization contract; preserve its field names, units,
  and `carrotIndex` sequencing when changing either model or network code.
- The outbound path is AMAP Auto broadcasts -> `AmapBroadcastManager` ->
  `AmapBroadcastHandlers` -> `carrotManFields` -> `NetworkManager` ->
  `CarrotManNetworkClient`. The network client discovers devices on UDP 7705,
  transmits navigation payloads on UDP 7706, and sends route vertices over TCP
  7709.
- The inbound device path uses `data/CarrotWsClient`: it consumes the comma3
  server's `/ws/raw_multiplex` WebSocket on port 7000, decodes selected cereal
  services into `VehicleData`, and feeds `AutoOvertakeManager` and Compose
  state. HTTP parameter operations also use port 7000.
- `LocationSensorManager` supplies phone GPS as a fallback. Coordinates held
  for comma3 are WGS-84; use `navigation/CoordinateConverter` at map-provider
  boundaries for GCJ-02 conversions.

## Repository conventions

- Treat `activeNavMode` as an exclusive source selector. Do not allow an
  inactive map source to overwrite the shared navigation fields.
- AMAP broadcasts can arrive at high frequency. Keep the bounded
  `Channel.BUFFERED` plus `trySend` and its single consumer in
  `AmapBroadcastManager`; do not replace it with an unbounded queue or launch
  one coroutine per broadcast.
- Update `carrotManFields` by assigning a `copy(...)` of its current value.
  Use `MainActivityCore.updateFieldsSafely` when a multi-step asynchronous
  update requires mutual exclusion; Compose-facing state and Android UI work
  belong on the main dispatcher.
- `CarrotManFields` is already large. Keep runtime-only data outside its
  constructor (as its existing `@Transient var` fields do) to avoid generating
  oversized data-class `copy` methods.
- Long-lived work is owned by a `CoroutineScope` with a `SupervisorJob`; pair
  it with explicit cancellation/cleanup in the owner lifecycle. Preserve the
  separate background cleanup used by `MainActivityLifecycle`.
- Use the shared `core.Result` and `runSafely(ErrorCode, ...)` for new
  fallible operations that expose a result to callers, rather than adding
  another result wrapper.
- Add or update focused JUnit tests under
  `app/src/test/java/com/example/navipilot`. Existing behavior tests use
  `@Test`, Google Truth where applicable, and `// Given` / `// When` /
  `// Then` sections.
- The Compose theme is intentionally fixed to the automotive dark scheme in
  `ui/theme/Theme.kt`; do not enable dynamic colors for new UI.
