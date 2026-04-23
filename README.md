# Stereo VU Meter

A feature-rich real-time audio metering application built in pure Java Swing, modeled on classic 1970s-style analog VU meters with a modern mastering-grade feature set.

## Features

- **Six metering modes** selectable from a toggle-button row:
  - **VU** — classic slow-ballistics RMS
  - **RMS** — true 300 ms windowed RMS (sliding mean-square integration)
  - **Peak** — PPM-style fast attack / 20 dB/sec release
  - **dBFS** — fast digital peak readout
  - **M/S** — Mid / Side metering (left meter = Mid, right meter = Side)
  - **Monitor** — VU main needle with four phantom overlays: RMS, Peak, dBFS, and Mid/Side

- **Classic analog aesthetic**
  - Warm amber backlit face with simulated bulb glow originating from the bottom
  - Dual scale: dB (outer) and percentage (inner)
  - Tapered polygon needle with shadow and pivot hub
  - Red clip-zone on the dB scale past 0 with integrated clip LED

- **Modern additions**
  - 30-segment LED peak bar per channel (green → yellow → red) with peak hold
  - Phase correlation meter (-1 to +1, Pearson coefficient)
  - Crest factor meter with hysteretic 5-zone classifier (SUSTAIN / DENSE / BALANCED / DYNAMIC / TRANSIENT)
  - LUFS readouts — Momentary (400 ms), Short-term (3 s), Integrated (approximation of BS.1770 without K-weighting)
  - Per-channel CLIP indicator LEDs
  - Circular logo container with "MESSIER MASTERING" brand label

- **Audio capture**
  - Auto-detects the highest supported sample rate (8 kHz – 96 kHz)
  - 16-bit and 24-bit bit-depth selectable (Auto / 16-bit / 24-bit), with per-buffer true peak via sample-peak detection
  - Stereo + mono input supported

- **Performance-optimized rendering**
  - BufferedImage cache for the static meter face (bezel, arcs, scale, labels, glow)
  - Pre-rendered sprite cache for lit LEDs
  - All cached images rendered at 2× internal resolution for crisp display on HiDPI / Retina
  - Adaptive 60 FPS → 20 FPS when idle to save CPU on low-power machines
  - Primitive ring buffer for LUFS / RMS history (no heap allocations on the audio thread)

## Requirements

### To run the `.jar`
- Java 11+ (any recent JDK — OpenJDK, Temurin, Oracle, etc.)
- A working audio input device (microphone or line-in)

### To run the macOS `.app`
- macOS 10.13+ on Apple Silicon or Intel
- No Java installation required — the app bundles its own JRE

### To build
- JDK 14+ (for `jpackage`)

## Installation & Usage

### Pre-built binaries
See [Releases](../../releases) for:
- `VUMeter.jar` — cross-platform runnable JAR
- `VUMeter-arm64.app.tar.gz` — standalone Apple Silicon macOS app
- `VUMeter-x86_64.app.tar.gz` — standalone Intel macOS app (when built)
- `VUMeter-universal2.app.tar.gz` — runs on both architectures (when built with a Universal2 JDK)

### From source

```bash
git clone https://github.com/PabloMessier/StereoVUMeter.git
cd StereoVUMeter
./build.sh all
```

This produces:
- `dist/VUMeter.jar` — cross-platform runnable JAR
- `dist/VUMeter.app` — standalone macOS app (bundles a JRE)

To launch:
```bash
java -jar dist/VUMeter.jar      # any platform with Java
open dist/VUMeter.app           # macOS
```

### Build options
```bash
./build.sh jar      # only build the JAR
./build.sh app      # JAR + macOS .app
./build.sh all      # same as 'app'
./build.sh clean    # remove build + dist directories
```

### Signed / Universal2 builds
```bash
# Sign with an Apple Developer ID (removes Gatekeeper warnings for recipients)
APPLE_DEVELOPER_ID="Developer ID Application: Jane Doe (ABCD1234EF)" ./build.sh app

# Produce a Universal2 .app that runs natively on both arm64 and x86_64.
# Requires a Universal2 JDK (e.g. Azul Zulu macOS Universal).
UNIVERSAL_JDK_HOME=/Library/Java/JavaVirtualMachines/zulu-21-universal.jdk/Contents/Home \
  ./build.sh app
```

## macOS Troubleshooting

If a recipient's Mac refuses to launch `VUMeter.app` with one of:

- *"VUMeter is damaged and can't be opened. Move it to the Trash."*
- *"VUMeter.app can't be opened because Apple cannot check it for malicious software."*
- *"...cannot be opened because the developer cannot be verified."*

… that's **Gatekeeper** blocking the unsigned app because macOS tagged it with `com.apple.quarantine` when the file was downloaded / AirDropped / received.

### Fastest fix (after extracting the .tar.gz)
```bash
curl -fsSL https://raw.githubusercontent.com/PabloMessier/StereoVUMeter/main/scripts/install-macos.sh | bash -s -- /path/to/VUMeter.app
# or, if you've cloned the repo:
./scripts/install-macos.sh /path/to/VUMeter.app
```

That script strips the quarantine attribute, applies an ad-hoc signature, and launches the app.

### Manual fix
```bash
xattr -cr /path/to/VUMeter.app
codesign --force --deep --sign - /path/to/VUMeter.app
open /path/to/VUMeter.app
```

### "Can't open because this application does not support this Mac"
This means an **architecture mismatch** — the `.app` was built on Apple Silicon and the recipient is on an Intel Mac (or vice versa). Fixes:

1. **Use the `.jar` instead.** It runs on any architecture that has Java installed:
   ```bash
   java -jar VUMeter.jar
   ```
2. **Build for their architecture.** `./build.sh app` on their machine produces a native build automatically.
3. **Build a Universal2 .app** (runs on both) using a Universal2 JDK — see "Signed / Universal2 builds" above.

### Permanent fix: code sign + notarize
For a `.app` that launches cleanly on any Mac without workarounds, you need an Apple Developer ID ($99/yr) and need to both **sign** and **notarize** the app. See Apple's `notarytool` documentation. The `APPLE_DEVELOPER_ID` env var in `build.sh` handles the signing step; notarization is a separate post-build step.

## Project Layout

```
.
├── README.md            # this file
├── build.sh             # build script (JAR + .app)
└── vuJava/
    ├── VUMeter.java     # single-file Swing application (~1500 LOC)
    ├── logo.jpg         # "Messier Mastering" brand logo
    └── MANIFEST.MF      # JAR manifest template
```

## Technical Notes

### Loudness calculation
LUFS values are RMS-based sums of per-channel mean-squares (BS.1770 stereo weights = 1.0 each) without K-weighting. For exact ITU-R BS.1770-4 compliance, a K-weighting pre-filter (high-shelf + high-pass biquads) would need to be added. Current values are suitable for visual monitoring but not for broadcast certification.

### Peak metering
The Peak and dBFS modes report *sample peak* with instant attack and 20 dB/sec release (standard digital PPM ballistics). True peak (inter-sample peak) detection would require a bandlimited 4× polyphase FIR oversampler; this is a noted future improvement.

### Performance
On a typical laptop, the rendering hot path executes roughly a single `drawImage` per meter per frame for the static face, a few blits for lit LEDs, and a handful of `drawLine` / `fillOval` calls for the needle, pivot, and optional phantom overlays. GC pressure on the audio thread is zero thanks to primitive ring buffers.

## License

© Messier Mastering. All rights reserved.
