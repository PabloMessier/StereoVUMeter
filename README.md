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
- `VUMeter.app` — standalone macOS app (tar or zip)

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
