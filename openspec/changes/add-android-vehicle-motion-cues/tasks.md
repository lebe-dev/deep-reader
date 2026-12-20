# Tasks

## 1. Device Preference Storage

- [x] 1.1 Add `MotionCuesMode` (`AUTOMATIC`, `ON`, `OFF`), the `motionCuesMode` field (defaulting to `MotionCuesMode.AUTOMATIC`), and `setMotionCuesMode` in `android/app/src/main/kotlin/ru/tinyops/deepreader/data/prefs/DevicePrefsStore.kt`; add/update unit tests in `DevicePrefsStoreTest` verifying default value, persistence, and invalid-value fallback, and verify with `./gradlew :app:testDebugUnitTest --tests "*DevicePrefsStoreTest*"`

## 2. Core Motion Cues Engine (`:core`)

- [x] 2.1 Implement sensor axis remapping (`Display.rotation` 0/90/180/270 and gravity-aligned horizontal/vertical projection) and low-pass accelerometer gravity fallback in `android/core/src/main/kotlin/ru/tinyops/deepreader/core/motioncues/`; verify with JVM unit tests covering all 4 screen rotations and raw-accelerometer fallback via `./gradlew :core:test`
- [x] 2.2 Implement `VehicleMotionDetector` in `android/core/src/main/kotlin/ru/tinyops/deepreader/core/motioncues/` with low-frequency horizontal vehicle energy accumulation (~4-6 s enter), walking cadence rejection (1.3-2.8 Hz vertical oscillation), hand-rotation suppression, and stop/traffic-light hysteresis (~25 s stationary hold, ~3-4 s walking exit); verify with synthetic time-series JVM unit tests (stationary, handheld jitter, walking, accelerating car, red-light pause, prolonged stop) via `./gradlew :core:test`
- [x] 2.3 Implement `MotionCuePhysics` and `MotionCuesEngine` in `android/core/src/main/kotlin/ru/tinyops/deepreader/core/motioncues/` with damped spring return, vertical wrap-around, horizontal soft clamp, and direction conventions (forward accel -> down, braking -> up, lateral turn -> opposite); verify direction, settling, clamping, and wrap-around with JVM unit tests via `./gradlew :core:test`

## 3. Android Sensor Controller and App-Wide Overlay (`:app`)

- [x] 3.1 Implement `MotionCuesController` and `SensorManager` bridge in `android/app/src/main/kotlin/ru/tinyops/deepreader/ui/motioncues/` managing foreground-only sensor registration, zero registration in `OFF` mode or background, adaptive sampling (`SENSOR_DELAY_UI` while idle in `AUTOMATIC`, `SENSOR_DELAY_GAME` while active or `ON`), and graceful degradation when sensors are absent; add Robolectric/unit tests verifying listener registration lifecycle, sampling rate switching, and missing-sensor fallback via `./gradlew :app:testDebugUnitTest`
- [x] 3.2 Implement `VehicleMotionCuesOverlay` composable in `android/app/src/main/kotlin/ru/tinyops/deepreader/ui/motioncues/` rendering 6 peripheral edge dots (3 left, 3 right) in a non-touch-intercepting `Canvas` with draw-phase animation, theme-adaptive dual-tone contrast for all 4 `ThemeVariant` palettes, smooth fade-in/fade-out, safe vertical insets, and independence from `LocalReducedMotion`; mount it in `MainActivity` above `DeepReaderNavHost`, and add unit tests covering theme dot colors and overlay state transitions via `./gradlew :app:testDebugUnitTest`
- [x] 3.3 Update `docs/architecture/android.md` to document `MotionCuesMode`, `ru.tinyops.deepreader.core.motioncues`, `MotionCuesController`, and `VehicleMotionCuesOverlay`, and verify the documented paths and component names match the codebase

## 4. Settings and Reader Dropdown UI Controls

- [x] 4.1 Add string resources in `strings_settings.xml`, label mappings in `SettingsLabels.kt`, `SettingsEvent.Appearance.SetMotionCuesMode` in `SettingsViewModel.kt`, and the **Vehicle motion cues** `SettingsChoiceChips` card (`Automatic`, `On`, `Off`) in `AppearanceSettingsSection.kt`; add ViewModel/Robolectric tests verifying mode selection persists to `DevicePrefsStore` via `./gradlew :app:testDebugUnitTest`
- [x] 4.2 Add `motionCuesMode` to `ReaderUiState` and `setMotionCuesMode` to `ReaderViewModel.kt`, add string resources in `strings.xml`, and add the compact 3-mode `Motion cues` selector (`Auto`, `On`, `Off`) inside the `Reading` section of `ReaderOverflowMenu` in `ReaderScreen.kt`; add ViewModel tests verifying updates persist to `DevicePrefsStore` and reflect in `ReaderUiState` via `./gradlew :app:testDebugUnitTest`

## 5. Integration Verification

- [x] 5.1 Run `just lint-android`, `just test-android`, and `just build-android` and verify all linters (ktlint, detekt, Android lint), `:core` JVM tests, `:app` unit tests, and debug APK build pass with zero errors
- [x] 5.2 Run `just lint` and `just test` across the repository to confirm full-project health before commit
