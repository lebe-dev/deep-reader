# Building and deploying the mobile apps

Deep Reader has two mobile clients: a native Android app (Kotlin + Jetpack Compose, `android/`) and an iOS app that packages the SvelteKit frontend with [CapacitorJS](https://capacitorjs.com/) (`frontend/ios/`). Both are for **personal sideload use only** - installing on your own devices, no App Store / Play Store release.

Both clients load their UI locally and talk to a **remote** Deep Reader server you configure on first launch. Neither runs a backend on the device.

## Prerequisites

- **Android**: a JDK 17 or newer plus an Android SDK with platform 36 and build-tools. Point `ANDROID_SDK_ROOT` (or `ANDROID_HOME`) at the SDK, or create `android/local.properties` with `sdk.dir`. `adb` lives in `<SDK>/platform-tools`.
- **iOS**: a Mac with Xcode installed, and an Apple ID signed into Xcode (free Apple Development provisioning is enough, no paid account required, except for passkeys; see [Passkeys on iOS](#passkeys-on-ios)).
- Node.js + npm for the iOS build (same as frontend development).
- A physical device, or an emulator/simulator for `deploy-android` / `ios-run`.

## Android

The Gradle build reads the root `VERSION` file, so `versionName` is the project version (`<VERSION>+<git short hash>` on debug builds) and `versionCode` is derived from the semantic version.

```sh
just build-android          # debug APK
just build-android-release  # minified, signed release APK
just test-android           # :core and :app unit tests
just lint-android           # ktlint, detekt, Android lint
just deploy-android         # build debug, install, launch on the connected device
just deploy-android-release # build release, install, launch on the connected device
```

| Recipe | Artifact |
|---|---|
| `just build-android` | `android/app/build/outputs/apk/debug/app-debug.apk` |
| `just build-android-release` | `android/app/build/outputs/apk/release/app-release.apk` |

`test-android` and `lint-android` run the `:app` tasks only when an SDK is configured; otherwise they fall back to the pure-JVM `:core` tests and to ktlint plus detekt. Both deploy recipes find `adb` through `ANDROID_SDK_ROOT` / `ANDROID_HOME`, then `PATH`, install with `adb install -r`, and launch `ru.tinyops.deepreader/.MainActivity`. With several devices attached, disconnect all but one, because `adb` does not pick a target for these recipes.

### Android release signing

Release builds are always signed with the release keystore (`ANDROID_KEYSTORE_PATH`, stored in the root `.env`) and fail when signing is not configured. Passwords are kept in macOS Keychain under the service `deep-reader-android-signing`; store them once with:

```sh
just store-android-signing
```

`just build-android-release` (or its alias `just android-release`) asks for confirmation in a macOS dialog, reads both passwords from Keychain, and passes them to Gradle through the environment. Cancelling the dialog or missing Keychain items stops the build.

The build also reads the standard variables from the environment, the root `.env` (loaded automatically by the Justfile), or `android/keystore.properties` (gitignored):

| Variable | Purpose |
|---|---|
| `ANDROID_KEYSTORE_PATH` (or `storeFile`) | Path to the keystore, relative to the repository root or absolute. |
| `ANDROID_KEYSTORE_PASSWORD` (or `storePassword`) | Keystore password. |
| `ANDROID_KEY_ALIAS` (or `keyAlias`) | Key alias. |
| `ANDROID_KEY_PASSWORD` (or `keyPassword`) | Key password; defaults to the keystore password. |

Debug builds use the Gradle debug keystore and need no setup. Release tasks refuse to run unless the keystore path, password, and alias are all available; there is no fallback to the debug key.

Release builds enable R8 code and resource shrinking. `android/app/proguard-rules.pro` keeps the reflected entry points of kotlinx.serialization, Retrofit, Room, Hilt workers, Credential Manager exceptions, and Sentry.

### Android error reports

Set `SENTRY_ANDROID_DSN` (or `SENTRY_DSN`) in the environment or the root `.env` to embed a Sentry DSN in the APK; `SENTRY_ENVIRONMENT` tags the events. Without a DSN the build has no telemetry.

The app still sends nothing until the user turns on **Send error reports to the developer** in Settings > Device > Diagnostics. The switch is off by default, and the hint states that only anonymized crash and error details leave the device. Reports pass through `SentryScrubber`, which drops URLs, credentials, emails, article text, prompts, and transcripts, and disables default PII.

### First launch on Android

The app opens on a "connect to server" screen, validates the address against `GET /api/config`, and then presents setup or login. The server URL and bearer token are stored in an encrypted DataStore file that survives cache clearing. Once signed in, the app boots straight into the library, online or offline.

### Passkeys on Android

Passkeys use Android Credential Manager for both ceremonies: the login screen offers "Sign in with a passkey" when the server reports passkeys enabled, and Settings > Security lists, registers, renames, and revokes passkeys. Registration and sign-in confirm with the device biometric or PIN.

The app requires the server to publish the domain association. `PASSKEY_RP_ID` from `.env` becomes the `asset_statements` resource, which points at `https://<PASSKEY_RP_ID>`. The server serves the matching half from `/.well-known/assetlinks.json` using:

| Server variable | Purpose |
|---|---|
| `PASSKEY_ANDROID_PACKAGE` | Application id, `ru.tinyops.deepreader`. |
| `PASSKEY_ANDROID_FINGERPRINTS` | Comma-separated SHA-256 signing-certificate fingerprints. |

Both the debug and the release certificate must be listed so a debug sideload and a signed release install are equally trusted. Take a fingerprint with:

```sh
keytool -list -v -keystore <keystore-file> -alias <alias> | grep SHA256
```

The server must be reachable over real HTTPS on the RP ID's own domain. A missing or stale `assetlinks.json` makes the platform reject the ceremony before the biometric prompt appears.

## iOS (CapacitorJS)

The iOS project (`frontend/ios/`) is checked into git; you do not need to run `cap add`. Install the frontend dependencies once:

```sh
cd frontend
npm install
```

### Building the SPA into the iOS project

```sh
just cap-sync
```

Runs `npm run build` and `npx cap sync ios`, copying the fresh SvelteKit build into the iOS project. Run this after any frontend change you want to test on device.

To regenerate native icons/splash screens from `frontend/assets/icon.png`:

```sh
just cap-assets
```

### Opening in Xcode, simulator, and device

```sh
just ios-build   # cap-sync, then open Xcode
just ios-run     # build and run on a simulator
just deploy-ios  # build, install, and launch on a connected iPhone
```

`deploy-ios` first runs `cap-sync-versioned`, which stamps `VERSION` plus the short git commit hash into `frontend/package.json` for the duration of the build (so the installed app reports exactly which commit it is), then restores the original file. The stamp never lands in your working tree.

### iOS signing

`deploy-ios` runs `xcodebuild` with automatic signing, then installs and launches via `xcrun devicectl`. Configure signing and device selection in `.env` (gitignored, loaded automatically by the Justfile):

| Variable | Default | Purpose |
|---|---|---|
| `IOS_DEV_TEAM_ID` | auto-detected from the keychain | Apple Developer Team ID used for code signing. |
| `IOS_DEVICE_ID` | the single connected device | UDID to target when multiple devices are connected. |

Team ID auto-detection reads the **OU** field of the signing certificate's subject, which is where the Team ID lives. It is not the 10-character code in the certificate's name (`Apple Development: you@example.com (N264NVXPH7)`); that one identifies the certificate, and passing it as `DEVELOPMENT_TEAM` makes `xcodebuild` fail with `No Account for Team "..."` plus `No profiles for 'ru.tinyops.deepreader' were found`. When the keychain holds signing certificates for several teams, the one whose installed provisioning profile already covers `ru.tinyops.deepreader` wins. Override with `IOS_DEV_TEAM_ID` if you need a specific team.

On a free Apple Development profile, the app's provisioning expires after 7 days; re-run `just deploy-ios` to reinstall. On first launch on device, trust the developer certificate once under **Settings > General > VPN & Device Management**.

`deploy-ios` also verifies the code signature of the Capacitor xcframeworks that SwiftPM unpacks into `frontend/ios/DerivedData/SourcePackages/artifacts`. If a tool has rewritten a file inside one of them the seal breaks and Xcode fails with `a sealed resource is missing or invalid`; the recipe then deletes `SourcePackages` so SwiftPM unpacks a pristine copy. Deleting only `artifacts/` is not enough, because `workspace-state.json` keeps claiming they are installed. Formatters are kept out of these trees by `frontend/.prettierignore`.

### Passkeys on iOS

Passkeys on iOS require the **Associated Domains** entitlement (`webcredentials:<domain>`), which a free Apple Development personal team cannot provision. Adding it without a paid Apple Developer Program membership makes `just deploy-ios` fail to find a matching provisioning profile.

The iOS wiring is therefore behind its own flag and **off by default**: every `cap sync` runs with an empty `PASSKEY_RP_ID` for the iOS pass so the entitlement is stripped and iOS keeps building on a free account. When you do have a paid membership:

1. Enable the Associated Domains capability for the app id in the Apple Developer portal.
2. Set `PASSKEY_IOS_ENABLED=true` and `PASSKEY_IOS_APP_ID=<TeamID>.ru.tinyops.deepreader` in `.env`.
3. Run `just cap-sync && just deploy-ios`.

Setting the flag back to `false` removes the entitlement again on the next sync.

Until then the iOS app signs in with the password, and passkeys work on the web PWA.

## Bundles and versions

Bundle id for both platforms: `ru.tinyops.deepreader`. The Android app reads `VERSION` at build time; the iOS app receives the same value from the Justfile through `package.json`. The release changelog and the version reported inside each app therefore always refer to the commit that was built.

## What's out of scope

No push notifications, no App Store or Play Store distribution, and no OTA or live updates. Android syncs in the background through WorkManager; iOS syncs while it is open. Updating a sideloaded app means re-running `just deploy-android`, `just deploy-android-release`, or `just deploy-ios`.
