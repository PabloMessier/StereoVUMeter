#!/usr/bin/env bash
# Build script for VUMeter
# Produces:
#   dist/VUMeter.jar  - cross-platform runnable JAR (needs Java 11+)
#   dist/VUMeter.app  - macOS standalone .app (bundles a JRE, no Java required)
#
# Usage: ./build.sh [jar|app|all|clean]
set -euo pipefail

# Point at a specific JDK if available (JDK 14+ required for jpackage)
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
  echo "    Run with:  java -jar dist/$APP_NAME.jar"
}

app_build() {
  jar_build
  echo "==> Building $APP_NAME.app (standalone macOS)"
  # jpackage requires an empty/nonexistent output dir for the app name
  rm -rf "$DIST_DIR/$APP_NAME.app"
  jpackage \
    --type app-image \
    --name "$APP_NAME" \
    --input "$DIST_DIR" \
    --main-jar "$APP_NAME.jar" \
    --main-class "$MAIN_CLASS" \
    --app-version "$APP_VERSION" \
    --vendor "Messier Mastering" \
    --dest "$DIST_DIR" \
    --java-options "-Xmx256m" \
    --mac-package-name "$APP_NAME" \
    --description "Stereo VU / RMS / Peak / dBFS / M/S / Monitor meter with LUFS, phase, crest factor"
  echo "==> Built: $DIST_DIR/$APP_NAME.app"
  echo "    Launch:  open dist/$APP_NAME.app"
}

case "$cmd" in
  clean) clean ;;
  jar)   jar_build ;;
  app)   app_build ;;
  all)   app_build ;;
  *)     echo "Unknown command: $cmd"; echo "Usage: $0 [jar|app|all|clean]"; exit 1 ;;
esac

echo "==> Done."
