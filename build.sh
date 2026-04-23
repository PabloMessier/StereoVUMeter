#!/usr/bin/env bash
# Build script for VUMeter
#
# Produces:
#   dist/VUMeter.jar                       - cross-platform runnable JAR (needs Java 11+)
#   dist/VUMeter-<arch>.app                - standalone macOS .app (bundles a JRE)
#   dist/VUMeter-<arch>.app.tar.gz         - packaged archive for distribution
#
# Environment variables (all optional):
#   APPLE_DEVELOPER_ID   Quoted Developer ID string, e.g.
#                        "Developer ID Application: Jane Doe (ABCD1234EF)".
#                        When set, the .app is signed with Apple's official
#                        Developer ID workflow. Without it, an ad-hoc signature
#                        is applied (which is usually enough to avoid macOS
#                        "damaged"/arm64-unsigned failures on the build host,
#                        but will still trigger Gatekeeper warnings on other
#                        Macs until the user removes the quarantine bit).
#
#   UNIVERSAL_JDK_HOME   Path to a Universal2 (arm64+x86_64 fat) JDK such as
#                        Azul Zulu macOS Universal. When set, jpackage bundles
#                        a fat JRE and the .app runs natively on both Apple
#                        Silicon and Intel Macs. Output is labeled "universal2".
#
# Usage: ./build.sh [jar|app|all|clean]
set -euo pipefail

# Default to Homebrew openjdk if JAVA_HOME isn't set yet.
if [ -z "${JAVA_HOME:-}" ] && [ -x "/opt/homebrew/opt/openjdk/bin/java" ]; then
  export JAVA_HOME="/opt/homebrew/opt/openjdk"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC_DIR="$ROOT/vuJava"
BUILD_DIR="$ROOT/build"
DIST_DIR="$ROOT/dist"
APP_NAME="VUMeter"
APP_VERSION="1.0"
MAIN_CLASS="VUMeter"

# Universal2 build path takes precedence over the native JDK
if [ -n "${UNIVERSAL_JDK_HOME:-}" ] && [ -x "$UNIVERSAL_JDK_HOME/bin/jpackage" ]; then
  export JAVA_HOME="$UNIVERSAL_JDK_HOME"
  export PATH="$JAVA_HOME/bin:$PATH"
  ARCH_LABEL="universal2"
  echo "==> Using Universal2 JDK: $UNIVERSAL_JDK_HOME"
else
  case "$(uname -m)" in
    arm64)  ARCH_LABEL="arm64"  ;;
    x86_64) ARCH_LABEL="x86_64" ;;
    *)      ARCH_LABEL="$(uname -m)" ;;
  esac
fi

cmd="${1:-all}"

clean() {
  echo "==> Cleaning build + dist"
  rm -rf "$BUILD_DIR" "$DIST_DIR"
}

compile() {
  echo "==> Compiling sources"
  rm -rf "$BUILD_DIR"
  mkdir -p "$BUILD_DIR"
  javac -d "$BUILD_DIR" "$SRC_DIR/VUMeter.java"
  # Copy resources so the jar finds logo.jpg via classpath
  cp "$SRC_DIR/logo.jpg" "$BUILD_DIR/"
}

jar_build() {
  compile
  echo "==> Building $APP_NAME.jar"
  mkdir -p "$DIST_DIR"
  jar --create \
      --file "$DIST_DIR/$APP_NAME.jar" \
      --main-class "$MAIN_CLASS" \
      -C "$BUILD_DIR" .
  echo "==> Built: $DIST_DIR/$APP_NAME.jar"
  echo "    Run:  java -jar dist/$APP_NAME.jar"
}

app_build() {
  jar_build
  local app_name_arch="${APP_NAME}-${ARCH_LABEL}"
  local app_dir="$DIST_DIR/${app_name_arch}.app"
  local default_app="$DIST_DIR/$APP_NAME.app"
  local archive="$DIST_DIR/${app_name_arch}.app.tar.gz"

  echo "==> Building ${app_name_arch}.app (standalone macOS)"
  rm -rf "$app_dir" "$default_app" "$archive"

  local -a jp_args=(
    --type app-image
    --name "$APP_NAME"
    --input "$DIST_DIR"
    --main-jar "$APP_NAME.jar"
    --main-class "$MAIN_CLASS"
    --app-version "$APP_VERSION"
    --vendor "Messier Mastering"
    --dest "$DIST_DIR"
    --java-options "-Xmx256m"
    --description "Stereo VU / RMS / Peak / dBFS / M/S / Monitor meter with LUFS, phase, crest factor"
  )

  if [ -n "${APPLE_DEVELOPER_ID:-}" ]; then
    jp_args+=(
      --mac-sign
      --mac-signing-key-user-name "$APPLE_DEVELOPER_ID"
    )
    echo "==> Signing with Developer ID: $APPLE_DEVELOPER_ID"
  fi

  jpackage "${jp_args[@]}"

  # jpackage writes $APP_NAME.app; rename to include the arch label.
  if [ -d "$default_app" ]; then
    mv "$default_app" "$app_dir"
  fi

  # Ad-hoc sign when no Developer ID is available.
  # Required for arm64 binaries on Apple Silicon to launch at all.
  if [ -z "${APPLE_DEVELOPER_ID:-}" ]; then
    echo "==> Applying ad-hoc signature (no APPLE_DEVELOPER_ID set)"
    codesign --force --deep --sign - "$app_dir" || true
  fi

  # Strip any quarantine attrs that might have been set during the build.
  xattr -cr "$app_dir" 2>/dev/null || true

  echo "==> Packaging archive"
  (cd "$DIST_DIR" && tar -czf "${app_name_arch}.app.tar.gz" "${app_name_arch}.app")

  echo "==> Built:"
  echo "    $app_dir"
  echo "    $archive"
  echo "    Launch: open \"$app_dir\""
}

case "$cmd" in
  clean) clean ;;
  jar)   jar_build ;;
  app)   app_build ;;
  all)   app_build ;;
  *)     echo "Unknown command: $cmd"; echo "Usage: $0 [jar|app|all|clean]"; exit 1 ;;
esac

echo "==> Done."
