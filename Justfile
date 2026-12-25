# Load .env (iOS sideload IDs, Android release signing and Sentry fields).
set dotenv-load := true

# Android release keystore lives outside the repository and worktrees.
android_keystore := env("ANDROID_KEYSTORE_PATH", env("HOME", "") + "/.android-signing/deep-reader-release.jks")
android_keychain_service := "deep-reader-android-signing"
export ANDROID_KEYSTORE_PATH := android_keystore

# --- Variables ---
version := `tr -d '[:space:]' < VERSION 2>/dev/null || echo "0.0.0"`
imageName := 'tinyops/deep-reader'
# Mobile sideload builds stamp VERSION + short commit into package.json so an
# installed app reports exactly which commit it is (MOBILE-ARCH.md §10.4).
gitShortHash := `git rev-parse --short HEAD 2>/dev/null || echo "nogit"`
mobileVersion := version + "+" + gitShortHash
# Dev images are tagged VERSION-shorthash so every commit of an unreleased
# version is distinguishable (and pullable) on the registry.
devVersion := version + "-" + gitShortHash

# --- Utility ---
default:
    @just --list

cleanup:
    rm -f ./bin/deep-reader

# --- Dependencies ---
bump-backend-deps:
    go get -u ./...
    go mod tidy

bump-frontend-deps:
    cd frontend && npm update

bump-deps: bump-backend-deps && bump-frontend-deps

# --- Build ---
build-frontend:
    cd frontend && npm install && npm pkg set version="{{ version }}" && npm run build
    rm -rf web/dist
    mkdir -p web/dist
    cp -r frontend/build/. web/dist/
    touch web/dist/.gitkeep

build: build-frontend && format
    go build -ldflags="-s -w -X deep-reader/internal/version.Version={{ version }}" -o ./bin/deep-reader ./cmd/server

# --- Lints ---
lint-backend: format-backend
    go vet ./...
    golangci-lint run ./cmd/... ./internal/...

lint-frontend: format-frontend
    cd frontend && npm run lint && npm run check

lint: lint-backend lint-frontend lint-android

# --- Tests ---
test-backend name="":
    #!/usr/bin/env sh
    if [ -z "{{ name }}" ]; then
        go test ./...
    else
        go test ./... -run "{{ name }}"
    fi

test-frontend:
    cd frontend && yarn install && npm run check && npm run test

test: test-backend test-frontend test-android

# --- Coverage ---
coverage:
    go test ./... -coverprofile=coverage.out
    go tool cover -func=coverage.out
    go tool cover -html=coverage.out -o coverage.html
    @echo "Coverage report generated at coverage.html"

# --- Format ---
format: format-backend format-frontend

format-backend:
    go fmt ./...

format-frontend:
    cd frontend && npm run format

# --- Development ---
run-backend:
    go run ./cmd/server

run-frontend:
    cd frontend && npm run dev

stop:
    lsof -ti :4200 | xargs kill -9
    lsof -ti :18080 | xargs kill -9

start-env: stop-env
    docker compose up -d

stop-env:
    docker compose down

logs:
    docker compose logs -f

reset-env: stop-env
    @rm -rf data
    @echo "Dev environment data removed. Run 'just start-env' to restart."

# --- Image ---
build-image tag=version:
    docker build --progress=plain --platform linux/amd64 -t {{ imageName }}:{{ tag }} .

push-image tag=version:
    docker push {{ imageName }}:{{ tag }}

release-image tag=version: (build-image tag) && (push-image tag)

release: test lint release-image

# Same as release, but tagged {{ devVersion }}.
release-dev: test lint (release-image devVersion)

# Build and push the production image.
release-web-app: (release-image version)

# Build and push the dev image.
release-web-app-dev: (release-image devVersion)

deploy tag=version:
    ssh kaiman "cd /opt/deep-reader && sed -i 's|{{ imageName }}:[^\"]*|{{ imageName }}:{{ tag }}|' docker-compose.yml && docker compose pull && docker compose down && docker compose up -d"

# Same as deploy, but rolls out {{ devVersion }}.
deploy-dev: (deploy devVersion)

# Deploy the production image.
deploy-web-app: (deploy version)

# Deploy the dev image.
deploy-web-app-dev: (deploy devVersion)

ssh:
    ssh kaiman

# ============================================================
# Android (native Kotlin/Compose client)
# ============================================================

# Run the Gradle wrapper in android/. An exported JAVA_HOME that points at a
# removed JDK is ignored so the wrapper can fall back to the JDK on PATH.
[private]
_android-gradle *tasks:
    #!/usr/bin/env bash
    set -euo pipefail
    if [ -n "${JAVA_HOME:-}" ] && [ ! -x "$JAVA_HOME/bin/java" ]; then
        unset JAVA_HOME
    fi
    cd android
    ./gradlew {{ tasks }}

build-android: (_android-gradle ":app:assembleDebug")

# Build a signed release APK. Passwords are read from macOS Keychain after an
# explicit confirmation dialog; the build fails without signing material.
build-android-release:
    #!/usr/bin/env bash
    set -euo pipefail

    osascript -e 'display dialog "Sign the Android release APK?" buttons {"Cancel", "Sign"} default button "Sign" with title "Deep Reader"' >/dev/null

    store_password="$(security find-generic-password -w -s "{{ android_keychain_service }}" -a "${USER}-store")"
    key_password="$(security find-generic-password -w -s "{{ android_keychain_service }}" -a "${USER}-key")"
    export ANDROID_KEYSTORE_PASSWORD="$store_password"
    export ANDROID_KEY_PASSWORD="$key_password"
    unset store_password key_password

    just _android-gradle ":app:assembleRelease"

android-release: build-android-release

# Save Android keystore and key passwords into macOS Keychain (run once).
store-android-signing:
    #!/usr/bin/env bash
    set -euo pipefail

    if [[ ! -f "{{ android_keystore }}" ]]; then
        echo "Keystore not found at {{ android_keystore }}" >&2
        exit 1
    fi

    read -rsp "Keystore password: " store_pass
    echo ""
    read -rsp "Key password: " key_pass
    echo ""

    security add-generic-password -U -a "${USER}-store" -s "{{ android_keychain_service }}" -w "$store_pass"
    security add-generic-password -U -a "${USER}-key" -s "{{ android_keychain_service }}" -w "$key_pass"
    unset store_pass key_pass
    echo "Saved signing passwords to macOS Keychain."

# An installed Android SDK (or a local.properties) unlocks the :app tasks; the
# pure-JVM :core module is always testable.
test-android:
    #!/usr/bin/env bash
    set -euo pipefail
    SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
    if { [ -n "$SDK" ] && [ -d "$SDK" ]; } || [ -f android/local.properties ]; then
        just _android-gradle :core:test :app:testDebugUnitTest
    else
        echo "Android SDK not found: running pure-JVM :core:test only"
        just _android-gradle :core:test
    fi

lint-android:
    #!/usr/bin/env bash
    set -euo pipefail
    SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
    if { [ -n "$SDK" ] && [ -d "$SDK" ]; } || [ -f android/local.properties ]; then
        just _android-gradle ktlintCheck detekt :app:lintDebug
    else
        echo "Android SDK not found: running ktlint and detekt only"
        just _android-gradle ktlintCheck detekt
    fi

deploy-android: build-android
    #!/usr/bin/env bash
    set -euo pipefail
    ADB="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}/platform-tools/adb"
    if [ ! -x "$ADB" ]; then
        ADB="$(command -v adb || true)"
    fi
    if [ -z "$ADB" ]; then
        echo "adb not found: install the Android SDK platform-tools" >&2
        exit 1
    fi
    "$ADB" install -r android/app/build/outputs/apk/debug/app-debug.apk
    "$ADB" shell am start -n ru.tinyops.deepreader/.MainActivity

deploy-android-release: build-android-release
    #!/usr/bin/env bash
    set -euo pipefail
    ADB="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}/platform-tools/adb"
    if [ ! -x "$ADB" ]; then
        ADB="$(command -v adb || true)"
    fi
    if [ -z "$ADB" ]; then
        echo "adb not found: install the Android SDK platform-tools" >&2
        exit 1
    fi
    "$ADB" install -r android/app/build/outputs/apk/release/app-release.apk
    "$ADB" shell am start -n ru.tinyops.deepreader/.MainActivity

# ============================================================
# Mobile (Capacitor iOS) - personal sideload builds, no store (MOBILE-ARCH.md §10)
# ============================================================

# Rebuild the SPA and copy the bundle into the native iOS project.
cap-sync: && _cap-sync-native
    cd frontend && npm run build

# Copy the built bundle into the native iOS project.
#
# Passkeys gate this pass: the Capacitor passkey plugin turns PASSKEY_RP_ID into
# an Associated Domains entitlement on iOS, and that entitlement is unavailable
# on a free Apple Development team - adding it makes `just deploy-ios` fail to
# provision. iOS is therefore wired only once PASSKEY_IOS_ENABLED says a paid
# Apple Developer Program membership is in place. Clearing PASSKEY_RP_ID makes
# the plugin strip the entitlement again, so flipping the flag back off is not a
# one-way door.
_cap-sync-native:
    #!/usr/bin/env bash
    set -euo pipefail
    cd frontend
    if [ "${PASSKEY_IOS_ENABLED:-false}" = "true" ]; then
        npx cap sync ios
    else
        PASSKEY_RP_ID= npx cap sync ios
    fi

# Regenerate the native app icons + splash from frontend/assets/icon.png.
# The PWA step errors (we ship hand-made web icons in static/) and is ignored;
# the iOS assets are written before it, so this still does its job.
cap-assets:
    cd frontend && npx @capacitor/assets generate \
        --iconBackgroundColor '#ffffff' --iconBackgroundColorDark '#0a0a0a' \
        --splashBackgroundColor '#ffffff' --splashBackgroundColorDark '#0a0a0a' || true

# cap-sync, but stamp VERSION+githash into package.json for the duration of the
# build so the installed app reports what it is. The original is backed up and
# restored via trap (a file copy, not `git checkout`, so uncommitted changes to
# package.json survive) — the stamp never lands in the working tree.
cap-sync-versioned:
    #!/usr/bin/env bash
    set -euo pipefail
    cd frontend
    cp package.json .package.json.bak
    trap 'mv -f .package.json.bak package.json' EXIT
    npm pkg set version="{{ mobileVersion }}"
    npm run build
    if [ "${PASSKEY_IOS_ENABLED:-false}" = "true" ]; then
        npx cap sync ios
    else
        PASSKEY_RP_ID= npx cap sync ios
    fi

# Open the native IDE for manual build / signing.
ios-build: cap-sync
    cd frontend && npx cap open ios

# Run on a simulator from the CLI.
ios-run:
    #!/usr/bin/env bash
    set -euo pipefail
    cd frontend
    npm run build
    # Same iOS passkey gate as _cap-sync-native: without a paid Apple Developer
    # Program membership the Associated Domains entitlement cannot be provisioned.
    if [ "${PASSKEY_IOS_ENABLED:-false}" = "true" ]; then
        npx cap sync ios
    else
        PASSKEY_RP_ID= npx cap sync ios
    fi
    npx cap run ios

# Build, install and launch on a physically-connected iPhone without Xcode.
# Signing team: IOS_DEV_TEAM_ID (.env) else auto-detected from the keychain.
# Device: IOS_DEVICE_ID (.env) else the single connected device.
deploy-ios: cap-sync-versioned
    #!/usr/bin/env bash
    set -euo pipefail

    PROJ="frontend/ios/App/App.xcodeproj"
    DERIVED="frontend/ios/DerivedData"
    BUNDLE_ID="ru.tinyops.deepreader"

    # Team ID resolution. NB: the 10-char code in an identity's common name
    # ("Apple Development: you@example.com (N264NVXPH7)") is the *certificate*
    # id, not the team — signing with it fails as `No Account for Team "..."`.
    # The Team ID is the certificate's OU, which is what we read here; the
    # provisioning profile installed for this bundle id is used to pick the
    # right OU when several signing certificates are present.
    TEAM="${IOS_DEV_TEAM_ID:-}"
    if [ -z "$TEAM" ]; then
        TEAM=$(BUNDLE_ID="$BUNDLE_ID" python3 - <<'PY'
    import glob, os, plistlib, re, subprocess

    bundle_id = os.environ["BUNDLE_ID"]

    def run(*cmd, stdin=None):
        p = subprocess.run(cmd, input=stdin, capture_output=True)
        return p.stdout if p.returncode == 0 else b""

    # Team ID of every valid codesigning identity, in keychain order.
    teams = []
    listing = run("security", "find-identity", "-v", "-p", "codesigning").decode(errors="replace")
    for name in re.findall(r'^\s*\d+\)\s+[0-9A-F]{40}\s+"(.+)"\s*$', listing, re.M):
        pem = run("security", "find-certificate", "-c", name, "-p")
        subject = run("openssl", "x509", "-noout", "-subject", stdin=pem).decode(errors="replace")
        for ou in re.findall(r"OU\s*=\s*([A-Z0-9]{10})", subject):
            if ou not in teams:
                teams.append(ou)

    if not teams:
        raise SystemExit(0)

    # Prefer the team whose provisioning profile already covers this bundle id.
    for directory in ("~/Library/Developer/Xcode/UserData/Provisioning Profiles",
                      "~/Library/MobileDevice/Provisioning Profiles"):
        for path in sorted(glob.glob(os.path.expanduser(directory) + "/*.mobileprovision")):
            try:
                profile = plistlib.loads(run("security", "cms", "-D", "-i", path))
            except Exception:
                continue
            app_id = profile.get("Entitlements", {}).get("application-identifier", "")
            for team in teams:
                if app_id == f"{team}.{bundle_id}":
                    print(team)
                    raise SystemExit(0)

    print(teams[0])
    PY
        )
    fi
    if [ -z "$TEAM" ]; then
        echo "✗ No signing team found. Sign in to Xcode (Settings → Accounts) so a" >&2
        echo "  codesigning certificate exists, or set IOS_DEV_TEAM_ID in .env." >&2
        exit 1
    fi

    UDID="${IOS_DEVICE_ID:-}"
    if [ -z "$UDID" ]; then
        JSON=$(mktemp)
        xcrun devicectl list devices --json-output "$JSON" >/dev/null
        UDID=$(node -e "const fs=require('fs');const d=JSON.parse(fs.readFileSync('$JSON','utf8'));const v=(d.result.devices||[]).find(x=>x.hardwareProperties&&x.hardwareProperties.udid);process.stdout.write(v?v.hardwareProperties.udid:'')")
        rm -f "$JSON"
    fi
    [ -n "$UDID" ] || { echo "✗ No connected iPhone. Unlock+trust it, or set IOS_DEVICE_ID in .env." >&2; exit 1; }

    # SwiftPM unpacks Capacitor's code-signed binary xcframeworks under
    # SourcePackages/artifacts, and Xcode re-verifies their seal on every build.
    # Any tool that rewrites a file inside one of them breaks that seal, and the
    # build then fails with an opaque "a sealed resource is missing or invalid"
    # (a stray `prettier --write` did exactly this before ios/ was ignored).
    # Repair means deleting all of SourcePackages, not just artifacts/:
    # workspace-state.json otherwise still claims the artifacts are installed,
    # so SwiftPM never unpacks a fresh copy.
    SPM="$DERIVED/SourcePackages"
    if [ -d "$SPM/artifacts" ]; then
        TAMPERED=""
        while IFS= read -r FW; do
            # Unsigned artifacts have no seal to verify — nothing to repair.
            if codesign -dv "$FW" 2>&1 | grep -q "not signed at all"; then
                continue
            fi
            if ! codesign --verify "$FW" >/dev/null 2>&1; then
                TAMPERED="$TAMPERED ${FW##*/}"
            fi
        done < <(find "$SPM/artifacts" -maxdepth 4 -type d -name "*.xcframework")
        if [ -n "$TAMPERED" ]; then
            echo "▸ Broken xcframework signature:$TAMPERED — refetching SwiftPM packages"
            rm -rf "$SPM"
        fi
    fi

    echo "▸ Building for team $TEAM, device $UDID"
    xcodebuild \
        -project "$PROJ" \
        -scheme App \
        -configuration Debug \
        -destination "id=$UDID" \
        -derivedDataPath "$DERIVED" \
        -allowProvisioningUpdates \
        DEVELOPMENT_TEAM="$TEAM" \
        CODE_SIGN_STYLE=Automatic \
        build

    APP="$DERIVED/Build/Products/Debug-iphoneos/App.app"
    [ -d "$APP" ] || { echo "✗ Build product missing at $APP" >&2; exit 1; }

    echo "▸ Installing $APP"
    xcrun devicectl device install app --device "$UDID" "$APP"
    echo "▸ Launching $BUNDLE_ID"
    xcrun devicectl device process launch --device "$UDID" "$BUNDLE_ID"
    echo "✓ Deployed {{ mobileVersion }} to $UDID"
