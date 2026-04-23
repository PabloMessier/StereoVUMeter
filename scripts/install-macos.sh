#!/usr/bin/env bash
# install-macos.sh - one-shot fixer for recipients of an unsigned VUMeter.app
#
# When the .app is downloaded or copied between Macs, macOS tags it with a
# quarantine extended attribute. Gatekeeper then blocks the unsigned app with
# an error like "VUMeter is damaged and can't be opened" or "...cannot be
# verified."
#
# This script strips the quarantine attribute, applies an ad-hoc signature
# (required on Apple Silicon for arm64 binaries), and launches the app.
#
# Usage:
#   ./install-macos.sh                      # looks for VUMeter-*.app in cwd
#   ./install-macos.sh /path/to/VUMeter.app
set -euo pipefail

APP="${1:-}"

if [ -z "$APP" ]; then
  # Autodetect: pick the first VUMeter*.app in the current dir
  for candidate in VUMeter.app VUMeter-arm64.app VUMeter-x86_64.app VUMeter-universal2.app; do
    if [ -d "$candidate" ]; then
      APP="$candidate"
      break
    fi
  done
fi

if [ -z "$APP" ] || [ ! -d "$APP" ]; then
  echo "Error: couldn't find a VUMeter .app bundle."
  echo "Usage: $0 [/path/to/VUMeter.app]"
  exit 1
fi

echo "==> Target: $APP"

echo "==> Architecture of bundled launcher:"
file "$APP/Contents/MacOS/"* 2>/dev/null || true

echo "==> Stripping quarantine attribute (recursive)"
xattr -cr "$APP"

echo "==> Applying ad-hoc signature"
codesign --force --deep --sign - "$APP" || {
  echo "WARN: codesign failed; app may still not launch."
}

echo "==> Verifying signature"
codesign -vv --deep --strict "$APP" 2>&1 || true

echo "==> Launching $APP"
open "$APP"
echo "Done."
