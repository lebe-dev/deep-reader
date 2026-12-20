# android-vehicle-motion-cues Specification

## Purpose

Provide an app-wide peripheral vehicle motion cues overlay on Android with Automatic, On, and Off modes, driven by on-device motion sensors and configurable from Appearance settings and the reader overflow menu.

## Requirements

### Requirement: Motion cues mode preference and default
The Android app SHALL store a device-local motion cues mode preference supporting three modes: `Automatic`, `On`, and `Off`. The preference SHALL default to `Automatic` when no value has been saved yet and SHALL persist across app restarts without syncing to a server.

#### Scenario: Fresh install defaults to Automatic
- **WHEN** the user launches the Android app with no previously saved motion cues preference
- **THEN** the active motion cues mode is `Automatic`

#### Scenario: Selected mode persists locally across restarts
- **WHEN** the user changes the motion cues mode to `Off` and restarts the app
- **THEN** the active motion cues mode remains `Off`

### Requirement: App-wide peripheral motion cues overlay
When motion cues are active, the Android app SHALL render peripheral cue dots along the left and right edges of the viewport across all app screens while the app is in the foreground. The overlay SHALL NOT intercept touch events, gestures, or scrolling, SHALL adapt dot contrast for all supported themes (`Light`, `Sepia`, `Dark`, `Sky Castle`), SHALL transition smoothly with fade-in and fade-out animations, and SHALL remain active even when the system reduced-motion setting is enabled.

#### Scenario: Overlay persists across screen navigation
- **WHEN** the motion cues mode is `On` and the user navigates between Library, Reader, Words, and Settings
- **THEN** the peripheral edge dots remain visible without resetting between screens

#### Scenario: Overlay does not block user interaction
- **WHEN** the peripheral edge dots are visible on the reader screen
- **THEN** tapping words, scrolling text, opening popovers, and tapping toolbar buttons work normally

#### Scenario: Overlay adapts to active theme and system reduced motion
- **WHEN** the user switches between `Light`, `Sepia`, `Dark`, and `Sky Castle` themes or enables system reduced motion while cues are active
- **THEN** the edge dots remain visible with contrasting fill and outline suited to the active theme

### Requirement: Motion-synchronized dot displacement
While the overlay is visible, the peripheral dots SHALL move smoothly in response to vehicle acceleration and turns in the direction matching external visual flow, remap sensor axes for the active screen rotation, attenuate brief hand-tilt jitter, settle smoothly toward neutral positions when acceleration ceases, and degrade gracefully when optional motion sensors are unavailable.

#### Scenario: Forward acceleration and braking shift dots vertically
- **WHEN** sustained forward linear acceleration is detected while cues are visible
- **THEN** the edge dots shift downward smoothly, and when deceleration occurs they shift upward

#### Scenario: Lateral turns shift dots horizontally
- **WHEN** sustained lateral acceleration is detected during a turn while cues are visible
- **THEN** the edge dots shift horizontally opposite to the lateral acceleration and settle back smoothly after the turn ends

#### Scenario: Screen rotation preserves physical direction
- **WHEN** the user rotates the device between portrait and landscape orientations while cues are visible
- **THEN** dot displacement continues to match the physical direction of vehicle motion relative to the rotated screen

#### Scenario: Missing optional hardware sensors degrade gracefully
- **WHEN** the device lacks a dedicated linear acceleration or gyroscope sensor
- **THEN** the app falls back to standard accelerometer data (or displays stationary neutral dots if no motion sensor exists) without crashing

### Requirement: Automatic vehicle travel detection
In `Automatic` mode, the app SHALL detect vehicle travel solely from on-device motion sensors without requesting runtime permissions or requiring GPS, network connectivity, or Google Play Services. The detector SHALL keep dots hidden during stationary use and walking, activate dots after sustained vehicle-like motion, and retain dots across brief stops before smoothly fading them out after prolonged stillness or walking.

#### Scenario: Stationary reading keeps dots hidden
- **WHEN** the mode is `Automatic` and the user holds the device stationary or leaves it resting on a surface
- **THEN** the peripheral dots remain hidden

#### Scenario: Walking cadence does not trigger vehicle cues
- **WHEN** the mode is `Automatic` and the device experiences periodic vertical step oscillations typical of walking
- **THEN** the detector suppresses activation and keeps the peripheral dots hidden

#### Scenario: Vehicle travel activates cues and holds across brief stops
- **WHEN** the mode is `Automatic` and the device experiences sustained low-frequency horizontal vehicle motion followed by a brief stop (such as a traffic light)
- **THEN** the peripheral dots fade in during vehicle motion and stay visible during the brief stop rather than flickering off immediately

#### Scenario: Prolonged stop or exit to walking hides cues
- **WHEN** the peripheral dots are active in `Automatic` mode and the vehicle remains stationary past the stop-hold window or the user starts walking
- **THEN** the peripheral dots smoothly fade out

### Requirement: Foreground sensor lifecycle and power conservation
The app SHALL register motion sensors only while the app is in the foreground and the mode is `Automatic` or `On`. When the mode is `Off` or the app moves to the background, all motion sensor listeners SHALL be unregistered. While idle in `Automatic` mode (no vehicle detected), the app SHALL use a reduced sensor sampling rate and switch to higher-frequency updates once cues become visible.

#### Scenario: Off mode registers no motion sensors
- **WHEN** the motion cues mode is set to `Off`
- **THEN** the overlay fades out and no motion sensor listeners remain registered

#### Scenario: Backgrounding pauses sensor collection
- **WHEN** the app moves to the background while the mode is `Automatic` or `On`
- **THEN** motion sensor listeners are unregistered until the app returns to the foreground

### Requirement: Appearance settings control
The Settings -> Appearance screen SHALL display a `Vehicle motion cues` control allowing the user to choose between `Automatic`, `On`, and `Off`, accompanied by a short explanatory hint. Changing the selection SHALL immediately update the stored device preference and the live overlay.

#### Scenario: Switching mode in Appearance settings updates live overlay
- **WHEN** the user opens Settings -> Appearance and selects `On`
- **THEN** the preference is saved as `On` and the peripheral dots immediately fade in on screen

### Requirement: Reader overflow menu control
The reader screen overflow dropdown menu SHALL include a compact 3-mode `Motion cues` selector (`Auto`, `On`, `Off`) inside its `Reading` section displaying the currently active mode. Selecting a mode SHALL update the same device-local preference shared with Appearance settings and immediately reflect on the overlay.

#### Scenario: Changing mode from reader dropdown syncs with Settings
- **WHEN** the user opens the reader overflow menu and selects `On` in the `Motion cues` control
- **THEN** the peripheral dots activate immediately and opening Settings -> Appearance shows `On` selected
