#!/usr/bin/env bash
# Build Klyd, bump its version, and publish a GitHub release in one step.
#
# Usage:
#   ./make.sh maj   # 1.2 -> 2.0
#   ./make.sh min   # 1.2 -> 1.3
#   ./make.sh deb   # 1.2 -> 1.2.1 (or 1.2.3 -> 1.2.4)
#
# Running without one of those arguments does nothing and exits with an error.
set -euo pipefail

BUMP="${1:-}"
if [[ "$BUMP" != "maj" && "$BUMP" != "min" && "$BUMP" != "deb" ]]; then
    echo "Usage: $0 maj|min|deb" >&2
    echo "A version bump argument is required. No build is performed without it." >&2
    exit 1
fi

cd "$(dirname "$0")"

if ! gh auth status >/dev/null 2>&1; then
    echo "gh is not authenticated on this host; cannot publish the release." >&2
    exit 1
fi
# Make git use the same gh credentials for pushing the version bump.
gh auth setup-git >/dev/null 2>&1 || true

GRADLE_FILE="app/build.gradle"
CURRENT_VERSION="$(grep -m1 'versionName "' "$GRADLE_FILE" | sed -E 's/.*versionName "([^"]+)".*/\1/')"
CURRENT_CODE="$(grep -m1 'versionCode ' "$GRADLE_FILE" | sed -E 's/.*versionCode ([0-9]+).*/\1/')"

IFS='.' read -r MAJOR MINOR PATCH <<< "$CURRENT_VERSION"
MINOR="${MINOR:-0}"
PATCH="${PATCH:-0}"

case "$BUMP" in
    maj) NEW_VERSION="$((MAJOR + 1)).0" ;;
    min) NEW_VERSION="$MAJOR.$((MINOR + 1))" ;;
    deb) NEW_VERSION="$MAJOR.$MINOR.$((PATCH + 1))" ;;
esac
NEW_CODE=$((CURRENT_CODE + 1))

echo "Bumping version: $CURRENT_VERSION ($CURRENT_CODE) -> $NEW_VERSION ($NEW_CODE) [$BUMP]"

sed -i "s/versionName \"$CURRENT_VERSION\"/versionName \"$NEW_VERSION\"/" "$GRADLE_FILE"
sed -i "s/versionCode $CURRENT_CODE/versionCode $NEW_CODE/" "$GRADLE_FILE"
if [[ -f desktop/Cargo.toml ]]; then
    sed -i -E "s/^version = \"[0-9]+\.[0-9]+\.[0-9]+\"/version = \"$NEW_VERSION\"/" desktop/Cargo.toml
fi
if [[ -f desktop/Cargo.lock ]]; then
    sed -i "/^name = \"klyd\"/{n;s/^version = \"[^\"]*\"/version = \"$NEW_VERSION\"/;}" desktop/Cargo.lock
fi

git add "$GRADLE_FILE"
if [[ -f desktop/Cargo.toml ]]; then
    git add desktop/Cargo.toml
    if [[ -f desktop/Cargo.lock ]]; then
        git add desktop/Cargo.lock
    fi
fi
git -c user.name='rival-afk' \
    -c user.email='rival-afk@users.noreply.github.com' \
    commit -m "Release $NEW_VERSION"
git push origin main

export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export ANDROID_HOME=/root/android-sdk
export ANDROID_SDK_ROOT=/root/android-sdk
export PATH="$ANDROID_HOME/cmake/3.22.1/bin:$JAVA_HOME/bin:$PATH"

echo "Generating PROJECT_MAP.md..."
npx --yes repomix --compress --style markdown -o PROJECT_MAP.md

echo "Building release $NEW_VERSION..."
./gradlew assembleRelease

APK="app/build/outputs/apk/release/app-release.apk"
mkdir -p release
cp "$APK" "release/klyd-$NEW_VERSION.apk"

ASSETS=("release/klyd-$NEW_VERSION.apk")

# Windows desktop build: one portable executable and one NSIS installer.
# Both are attached to the same GitHub release as the Android APK.
if [[ -f desktop/build-windows.sh && -f desktop/build-installer.sh ]]; then
    echo "Building Windows desktop..."
    (
        cd desktop
        bash build-windows.sh
        if ! command -v makensis >/dev/null 2>&1; then
            echo "error: NSIS is required for the Windows installer (apt install nsis)" >&2
            exit 1
        fi
        bash build-installer.sh "$NEW_VERSION"
    )
    DESKTOP_EXE="release/klyd-$NEW_VERSION-windows-portable.exe"
    DESKTOP_SETUP="release/klyd-$NEW_VERSION-windows-setup.exe"
    cp "desktop/dist/klyd.exe" "$DESKTOP_EXE"
    cp "desktop/dist/klyd-$NEW_VERSION-setup.exe" "$DESKTOP_SETUP"
    ASSETS+=("$DESKTOP_EXE" "$DESKTOP_SETUP")
fi

PREV_TAG="$(git describe --tags --abbrev=0 --match 'v*' 2>/dev/null || true)"
if [[ -n "$PREV_TAG" ]]; then
    NOTES="$(git log --pretty=format:'- %s' "$PREV_TAG"..HEAD)"
else
    NOTES="$(git log --pretty=format:'- %s' -10)"
fi
if [[ ${#ASSETS[@]} -gt 1 ]]; then
    NOTES="$NOTES"$'\n\nWindows: run the setup installer or the portable .exe (no JVM required).'
fi

echo "Publishing v$NEW_VERSION..."
gh release create "v$NEW_VERSION" "${ASSETS[@]}" \
    --title "Klyd $NEW_VERSION" \
    --notes "$NOTES"

echo "Done: https://github.com/rival-afk/klyd/releases/tag/v$NEW_VERSION"
