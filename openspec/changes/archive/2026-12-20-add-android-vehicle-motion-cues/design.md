# Design

## Context

See `proposal.md` for motivation and scope, and `specs/android-vehicle-motion-cues/spec.md` for behavioral requirements.

Relevant existing Android architecture:
- Modules: `:core` (pure Kotlin JVM library, fast JUnit tests) and `:app` (`minSdk = 34`, `targetSdk = 36`, Jetpack Compose, Material3, Hilt, DataStore Preferences).
- Device-local preferences live in `DevicePrefsStore` (`android/app/src/main/kotlin/ru/tinyops/deepreader/data/prefs/DevicePrefsStore.kt`), collected at the root of `MainActivity` to drive theme and app-level state.
- `MainActivity` mounts `DeepReaderTheme` -> `Surface` -> `DeepReaderNavHost`.
- `AppearanceSettingsSection` hosts device-local visual reading preferences (`Theme`, `Column width`, `Show word underlines`) using `SettingsChoiceChips`.
- `ReaderScreen` hosts `ReaderOverflowMenu` with a `Reading` section (`Ask about article`, `Mark as read`, `Reset progress`).
- `AndroidManifest.xml` has no location or activity-recognition permissions, and `libs.versions.toml` has no `play-services-location` dependency.

## Goals / Non-Goals

**Goals:**
- Provide iOS-like peripheral edge dots that respond smoothly to vehicle acceleration, braking, and turns across all app screens while in foreground.
- Keep all signal processing, vehicle detection, and dot physics in pure Kotlin (`:core`) so every state transition and motion profile is deterministically unit-testable on the JVM.
- Require zero runtime permissions and zero additional third-party dependencies.
- Keep power overhead minimal when `Off`, backgrounded, or idle in `Automatic` mode.

**Non-Goals:**
- System-wide overlay outside Deep Reader (`SYSTEM_ALERT_WINDOW` / floating window over other apps).
- Google Play Services `ActivityRecognition` or GPS-based speed detection.
- Fine-grained dot customization controls (dot count, size, color, or sensitivity sliders) in this iteration.
- Server-side syncing of the motion cues preference (this is strictly device-local).

## Decisions

### 1. Pure-Kotlin motion engine in `:core`

Place the signal-processing and physics engine in a new package `ru.tinyops.deepreader.core.motioncues` inside `android/core`:
- `MotionCuesEngine` (or composable `VehicleMotionDetector` + `MotionCuePhysics` + `SensorAxisRemapper`):
  - Takes timestamped 3D samples (`linearAccel`, `gravity`, `gyro`, `displayRotation`) and produces immutable `MotionCueFrame(visible: Boolean, offsetX: Float, offsetY: Float)`.
  - Zero Android framework imports so unit tests can replay synthetic time-series waveforms (desk stillness, handheld reading, walking at 1.8-2.2 Hz, car acceleration/braking/turns, traffic-light pause, sensor fallback) in milliseconds.

*Alternative considered:* Keeping math inside `:app` alongside `SensorManager`. Rejected because `:core` already hosts all pure logic in this repository and runs JVM tests without Robolectric overhead.

### 2. Pure IMU vehicle detection with hysteresis (no permissions / no GMS)

Use Android `SensorManager` sensors directly:
- Primary sensors: `TYPE_LINEAR_ACCELERATION`, `TYPE_GRAVITY`, `TYPE_GYROSCOPE`.
- Fallback: if `TYPE_LINEAR_ACCELERATION` or `TYPE_GRAVITY` is unavailable, derive gravity with a low-pass filter (`alpha ~ 0.85-0.9`) over `TYPE_ACCELEROMETER` and subtract it to obtain linear acceleration. If `TYPE_GYROSCOPE` is absent, skip angular-rate attenuation. If no accelerometer exists at all, emit neutral zero-motion frames without failing.

Detection algorithm in `VehicleMotionDetector`:
1. **Gravity-aligned decomposition**: Project linear acceleration onto the unit gravity vector `g_hat` to separate vertical acceleration `a_vert = dot(a, g_hat)` from horizontal acceleration magnitude `a_horiz = |a - a_vert * g_hat|`.
2. **Low-frequency vehicle envelope**: Low-pass filter horizontal acceleration (~0.6-0.8 Hz cutoff) to isolate sustained translational acceleration (acceleration, braking, cornering) while rejecting short hand taps/bumps.
3. **Walking cadence rejection**: Track vertical oscillation zero-crossings / band-pass energy in the 1.3-2.8 Hz band (typical human walking step frequency ~1.6-2.2 Hz) and high peak-to-mean vertical impulsiveness. When rhythmic walking energy dominates, classify the window as walking and inhibit vehicle accumulation (and trigger faster exit if already active).
4. **Hand-rotation suppression**: Attenuate horizontal acceleration confidence when angular velocity (`|gyro|`) spikes sharply without sustained low-frequency translation (phone being rotated in hand).
5. **Hysteresis state machine**:
   - `IDLE -> VEHICLE_ACTIVE`: Requires sustained vehicle-like motion evidence accumulated over ~4-6 seconds (leaking slowly when quiet so random bumps never trigger).
   - `VEHICLE_ACTIVE -> IDLE`: Holds active across brief stops (red lights, station stops) for ~25 seconds of stillness before exiting, or exits faster (~3-4 seconds) if clear walking cadence is detected.

*Alternative considered:* Google Play Services `ActivityRecognitionClient` (`IN_VEHICLE`). Rejected because `Automatic` is the default mode: requiring the `ACTIVITY_RECOGNITION` runtime permission would either prompt users on first launch or silently degrade until granted, adds `play-services-location`, fails on de-Googled Android builds, and often has 15-60 s transition latency.

### 3. Screen-space 2D dot physics and orientation remapping

- **Orientation remapping**: Map raw sensor `(ax, ay, az)` into display-relative `(screenX, screenY)` using `Display.rotation` (`0`, `90`, `180`, `270`). In portrait (`ROTATION_0`) with a tilted-up handheld device:
  - Lateral screen motion maps to `-screenX` (turning left produces leftward centripetal acceleration / rightward apparent force -> dots shift right).
  - Forward/braking screen motion combines screen-Y and screen-Z projected along the device's forward horizontal axis so that both flat-ish and upright reading angles respond naturally (accelerating forward shifts dots downward; braking shifts dots upward).
- **Dynamics**:
  - Apply low-pass filtering + gyroscope-assisted hand-jitter damping to the 2D input acceleration.
  - Integrate velocity/displacement with a damped spring returning smoothly toward `(0, 0)` when acceleration subsides.
  - Vertical axis uses continuous modulo wrap-around over one inter-dot spacing interval (with smooth edge alpha fade near the top/bottom bounds of the dot column) so sustained acceleration feels like continuous motion rather than hitting a hard wall.
  - Horizontal axis uses soft clamping (`tanh` / bounded range around ~18-24 dp) so dots stay near the margins and do not drift into the reading text column.

### 4. Foreground-only controller and adaptive sensor rate

Create `MotionCuesController` (singleton in `:app` under `ru.tinyops.deepreader.ui.motioncues`, injected into `MainActivity` via Hilt):
- Observes `DevicePrefsStore.prefs.map { it.motionCuesMode }.distinctUntilChanged()` combined with `MainActivity` foreground lifecycle (`STARTED` / `STOPPED`).
- Sampling rate policy:
  - `OFF` or backgrounded: unregister all sensors; emit hidden state.
  - `AUTOMATIC` and detector `IDLE`: register sensors at `SENSOR_DELAY_UI` (~20-25 Hz / 40-50 ms period) to conserve battery.
  - `ON` or (`AUTOMATIC` and detector `VEHICLE_ACTIVE`): register sensors at `SENSOR_DELAY_GAME` (~50-60 Hz / 20 ms period) for fluid 60 fps dot movement.
- Exposes a lightweight `StateFlow<MotionCuesUiState>` (visibility target + current target displacement/velocity or atomic snapshot read inside Compose's `withFrameNanos` / `Canvas` draw phase to avoid unnecessary recompositions at 60 fps).
- Specifically: read dot offsets inside `Canvas` draw scope (backed by mutable state / snapshot updated on frame ticks only while alpha > 0) so the rest of `MainActivity` and `DeepReaderNavHost` never recompose on sensor ticks.

### 5. App-wide Compose overlay and theme contrast

Mount `VehicleMotionCuesOverlay` inside `MainActivity`'s root `Surface` / `Box`, layered directly above `DeepReaderNavHost`:
- Layout: 2 vertical edge columns (left and right), 3 dots per column (6 dots total) evenly spaced within the vertical safe region (padded by `statusBarsPadding` + top-bar clearance and `navigationBarsPadding` + bottom clearance), inset ~12 dp from the horizontal edges.
- Dot rendering: ~8-9 dp diameter circle with dual-tone contrast (contrasting inner fill + thin 1.5 dp outer ring/halo) derived from `ThemeVariant` (`LIGHT`, `SEPIA`, `DARK`, `SKY_CASTLE`), rendered at ~0.8 peak alpha.
- Visibility animation: smooth `animateFloatAsState` (fade-in ~350 ms, fade-out ~700 ms). Completely skip `Canvas` drawing when animated alpha is `0f`.
- Touch pass-through: pure `Canvas` with no pointer modifiers so all gestures and clicks pass straight through.
- Reduced motion: intentionally does NOT gate on `LocalReducedMotion`, matching iOS behavior where Vehicle Motion Cues is itself a motion-sickness accessibility aid.

### 6. Preferences and UI integration

- `DevicePrefsStore`:
  - Add `enum class MotionCuesMode { AUTOMATIC, ON, OFF }`.
  - Add `val motionCuesMode: MotionCuesMode = MotionCuesMode.AUTOMATIC` to `DevicePrefs` and key `stringPreferencesKey("motion_cues_mode")`.
  - Add `suspend fun setMotionCuesMode(mode: MotionCuesMode)`.
- Settings -> Appearance (`AppearanceSettingsSection` + `SettingsViewModel` + `SettingsLabels` + `strings_settings.xml`):
  - Add `SettingsEvent.Appearance.SetMotionCuesMode(val mode: MotionCuesMode)`.
  - Add a `SettingsGroupCard` with `SettingsLabel` ("Vehicle motion cues"), `SettingsChoiceChips` (`Automatic`, `On`, `Off`), and `SettingsHint`.
- Reader overflow menu (`ReaderScreen` + `ReaderViewModel` + `strings.xml`):
  - Expose `motionCuesMode: MotionCuesMode` on `ReaderUiState` and `setMotionCuesMode(mode: MotionCuesMode)` on `ReaderViewModel` (following the exact pattern of `theme` / `setTheme`).
  - Inside `ReaderOverflowMenu` -> `Reading` section, render a compact non-dismissing or 1-tap `Motion cues` row with 3 compact selectable pills (`Auto`, `On`, `Off`) so any mode is reachable in a single tap and immediately synced with `DevicePrefsStore`.

## Risks / Trade-offs

- [Smooth train or constant-speed highway cruise has low acceleration] -> Mitigation: Users can switch to `On` in one tap from the reader overflow menu; low-frequency vibration + braking/curves still trigger `Automatic` during typical transit.
- [False positives from energetic handheld movement or bus-like shaking while walking] -> Mitigation: Walking cadence rejection (1.3-2.8 Hz vertical rhythm) + gyroscope hand-rotation attenuation + 4-6 s sustained accumulation window before showing dots.
- [60 fps overlay causing unnecessary Compose recompositions or jank while scrolling articles] -> Mitigation: Isolate animated dot coordinates to the `Canvas` draw phase using `withFrameNanos` / draw-only state reads; skip drawing completely when `alpha == 0f`.
- [Sensor availability differences across OEM devices and emulators] -> Mitigation: Graceful fallback from `TYPE_LINEAR_ACCELERATION` + `TYPE_GRAVITY` to filtered `TYPE_ACCELEROMETER`, and safe no-op if sensors are missing.
- [Edge dots overlapping narrow-margin content on small screens] -> Mitigation: Keep dots compact (~8-9 dp), close to the horizontal screen edges (~12 dp), horizontally clamped within a narrow band, and semi-transparent so text remains legible.

## Migration Plan

- Additive preference key `motion_cues_mode` in `DevicePrefsStore`; missing key automatically resolves to `MotionCuesMode.AUTOMATIC`.
- No Room database schema changes, no backend API changes, no new permissions.
- Rollback is immediate by switching the setting to `Off` or reverting the Android commits.
