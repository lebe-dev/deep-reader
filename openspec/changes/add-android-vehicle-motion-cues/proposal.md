# Proposal

## Why

Reading on a phone while riding in a car, bus, or train often triggers motion sickness because the visual field stays stationary while the inner ear senses vehicle acceleration and turns. Adding an iOS-style vehicle motion cues overlay to the Android app provides subtle peripheral visual cues synchronized with vehicle motion, making transit reading comfortable without requiring extra permissions or external services.

## What Changes

- Add a device-local `MotionCuesMode` preference (`AUTOMATIC`, `ON`, `OFF`) stored in `DevicePrefsStore`, defaulting to `AUTOMATIC`.
- Implement a pure-Kotlin IMU signal-processing and 2D dot-physics engine in `android/core` that detects vehicle travel from on-device motion sensors (filtering out stationary use and walking cadence, with stop/traffic-light hysteresis) and computes smooth peripheral dot offsets in display coordinates.
- Add an Android `SensorManager` lifecycle controller and a non-touch-intercepting Compose edge-dots overlay mounted at the `MainActivity` root so cues stay continuous across the entire app while in the foreground and adapt contrast to all four reader themes.
- Add a **Vehicle motion cues** mode picker (`Automatic`, `On`, `Off`) to Settings -> Appearance.
- Add a compact 3-mode selector (`Auto`, `On`, `Off`) inside the `Reading` section of the reader overflow dropdown menu, synchronized with the same device preference.
- Update `docs/architecture/android.md` to document the motion cues controller, overlay, and preference.

## Capabilities

### New Capabilities
- `android-vehicle-motion-cues`: App-wide peripheral motion cues overlay on Android with `Automatic` (pure on-device IMU vehicle detection), `On`, and `Off` modes, exposed in Appearance settings and the reader overflow menu.

### Modified Capabilities
<!-- No existing OpenSpec capabilities exist yet in openspec/specs/. -->

## Impact

- **Android `:core` module**: New `ru.tinyops.deepreader.core.motioncues` package with pure-Kotlin vehicle motion detection, orientation remapping, and 2D dot-motion physics, covered by JVM unit tests.
- **Android `:app` module**:
  - `DevicePrefsStore` (`MotionCuesMode` enum and preference key, default `AUTOMATIC`).
  - New `ui/motioncues` package for sensor collection, foreground lifecycle binding, and Compose overlay rendering.
  - `MainActivity` mounts the app-wide overlay above `DeepReaderNavHost`.
  - `AppearanceSettingsSection`, `SettingsViewModel`, `SettingsLabels`, and `strings_settings.xml` add the mode picker.
  - `ReaderScreen`, `ReaderViewModel`, and `strings.xml` add the 3-mode selector in `ReaderOverflowMenu`.
- **Permissions and dependencies**: None. Uses standard Android `SensorManager` APIs with no runtime permissions and no Google Play Services additions.
- **Backend / Web frontend**: Unchanged.
