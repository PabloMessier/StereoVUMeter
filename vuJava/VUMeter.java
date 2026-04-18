import javax.sound.sampled.*;
import javax.swing.*;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.InputStream;

public class VUMeter extends JPanel {

    private static final int WIDTH = 660;
    private static final int HEIGHT = 520;
    private static final int CONTROL_BAR_H = 83;
    private static final int NUM_LEDS = 30;
    private static final double NEEDLE_SMOOTHING = 0.15;
    private static final double PEAK_DECAY = 0.005;

    private static final int MODE_VU = 0;
    private static final int MODE_RMS = 1;
    private static final int MODE_PEAK = 2;
    private static final int MODE_DBFS = 3;
    private static final int MODE_MS = 4;
    private static final int MODE_MONITORING = 5;

    // Bit-depth preference
    private static final int BITS_AUTO = 0;
    private static final int BITS_16 = 1;
    private static final int BITS_24 = 2;

    // Stereo levels (RMS-based)
    private double currentRmsL = 0.0;
    private double currentRmsR = 0.0;
    // Stereo levels (Peak-based)
    private double currentPeakL = 0.0;
    private double currentPeakR = 0.0;
    // Mid/Side levels (RMS-based; Peak not currently displayed for M/S)
    private double currentRmsM = 0.0, currentRmsS = 0.0;

    // Phase correlation
    private volatile double currentCorrelation = 0.0;
    private double smoothedCorrelation = 0.0;

    // Crest factor (dB)
    private volatile double currentCrestFactor = 0.0;
    private double smoothedCrest = 0.0;
    private int currentCrestZone = 2; // 0=sustain,1=dense,2=balanced,3=dynamic,4=transient

    // LUFS (loudness) - simplified BS.1770 without K-weighting
    // Primitive ring buffer to avoid per-buffer allocations on the audio thread.
    // Also used for the windowed RMS (300 ms) read by MODE_RMS.
    private static final int LUFS_RING_SIZE = 512;
    private static final int RMS_WINDOW_MS = 300;
    private final long[] lufsTimesRing = new long[LUFS_RING_SIZE];
    private final double[] lufsPowersRing = new double[LUFS_RING_SIZE];  // L+R sum (for LUFS)
    private final double[] rmsPowerRingL = new double[LUFS_RING_SIZE];   // per-channel MS (for RMS window)
    private final double[] rmsPowerRingR = new double[LUFS_RING_SIZE];
    private int lufsRingHead = 0;   // index of next write
    private int lufsRingCount = 0;  // valid entries (0..LUFS_RING_SIZE)
    private final Object lufsLock = new Object();
    private double integratedPowerSum = 0.0;
    private long integratedPowerCount = 0;
    private volatile double lufsMomentary = Double.NEGATIVE_INFINITY;
    private volatile double lufsShortTerm = Double.NEGATIVE_INFINITY;
    private volatile double lufsIntegrated = Double.NEGATIVE_INFINITY;
    // 300 ms windowed RMS level (0..1 full-scale), per-channel
    private volatile double windowedRmsL = 0.0;
    private volatile double windowedRmsR = 0.0;

    // Clip detection
    private volatile boolean clipL = false;
    private volatile boolean clipR = false;
    private long clipTimeL = 0;
    private long clipTimeR = 0;
    private static final long CLIP_HOLD_MS = 800;

    private double smoothedLevelL = 0.0;
    private double smoothedLevelR = 0.0;
    private double peakHoldL = 0.0;
    private double peakHoldR = 0.0;

    // Phantom needle smoothed levels for MONITORING mode
    private double phRmsL = 0.0, phRmsR = 0.0;
    private double phPeakL = 0.0, phPeakR = 0.0;
    private double phDbfsL = 0.0, phDbfsR = 0.0;
    // Mid (shown on left meter) / Side (shown on right meter) phantoms
    private double phMid = 0.0, phSide = 0.0;

    // --- Rendering caches & pooled resources (allocation-free hot path) ---
    // Cached images are rendered at 2x internal resolution and drawn at logical
    // size, so they map 1:1 to physical pixels on HiDPI/Retina displays.
    private static final int CACHE_SCALE = 2;
    private BufferedImage faceImageL; // single cache (channel label drawn dynamically)
    private int faceCacheMw = -1, faceCacheMh = -1;

    private static final Font FONT_SANS_BOLD_7 = new Font("SansSerif", Font.BOLD, 7);

    private static final Color COLOR_NEEDLE_BODY = new Color(15, 15, 15);
    private static final Color COLOR_NEEDLE_OUTLINE = new Color(40, 40, 40);
    private static final Color COLOR_NEEDLE_SHADOW = new Color(0, 0, 0, 25);
    private static final Color COLOR_PIVOT_FILL = new Color(35, 35, 35);
    private static final Color COLOR_PIVOT_BORDER = new Color(70, 70, 70);
    private static final Color COLOR_PIVOT_HIGHLIGHT = new Color(140, 140, 140);
    // Phantom needle colors (bumped alpha for Monitor mode visibility)
    private static final Color COLOR_PHANTOM_RMS  = new Color(80, 255, 120, 215);
    private static final Color COLOR_PHANTOM_PEAK = new Color(255, 180, 50, 220);
    private static final Color COLOR_PHANTOM_FS   = new Color(50, 220, 255, 215);
    private static final Color COLOR_PHANTOM_MID  = new Color(255, 255, 255, 230);
    private static final Color COLOR_PHANTOM_SIDE = new Color(255, 70, 230, 225);
    private static final Font FONT_SERIF_BOLD_11 = new Font("Serif", Font.BOLD, 11);
    private static final Color COLOR_CHANNEL_LABEL = new Color(80, 80, 80);
    private static final Color COLOR_LED_SPECULAR = new Color(255, 255, 255, 120);
    private static final Color COLOR_CLIP_LED_OFF_FILL = new Color(60, 10, 10);
    private static final Color COLOR_CLIP_LED_OFF_BORDER = new Color(90, 20, 20);
    private static final Color COLOR_CLIP_LABEL_ON = new Color(255, 60, 60);
    private static final Color COLOR_CLIP_LABEL_OFF = new Color(100, 40, 40);

    private static final BasicStroke STROKE_0_5 = new BasicStroke(0.5f);
    private static final BasicStroke STROKE_1_0 = new BasicStroke(1.0f);

    // LED bar sprite cache
    private BufferedImage[] ledSprites;            // [green, yellow, red]
    private int ledSpriteCacheW = -1, ledSpriteCacheH = -1;
    private static final Color COLOR_LED_OFF_GREEN = new Color(0, 45, 10);
    private static final Color COLOR_LED_OFF_YELLOW = new Color(45, 45, 0);
    private static final Color COLOR_LED_OFF_RED = new Color(45, 5, 0);

    // Logo (pre-scaled at 2x for HiDPI crispness, forced square for circular container)
    private BufferedImage logoScaled;
    private static final int LOGO_HEIGHT = 72;

    private volatile boolean running = true;
    private volatile float sampleRate;
    private volatile int meterMode = MODE_VU;
    private volatile int bitDepthPreference = BITS_AUTO;
    private TargetDataLine activeLine;
    private final Object lineLock = new Object();

    private final JComboBox<String> rateCombo;
    private final JComboBox<String> bitsCombo;
    private final JLabel detectedLabel;

    private static final float[] SAMPLE_RATES = {8000, 11025, 16000, 22050, 44100, 48000, 88200, 96000};

    public VUMeter() {
        setLayout(new BorderLayout());
        setBackground(new Color(10, 10, 18));

        // Meter panel (custom painted)
        JPanel meterPanel = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                paintMeters(g);
            }
        };
        meterPanel.setPreferredSize(new Dimension(WIDTH, HEIGHT - CONTROL_BAR_H));
        meterPanel.setBackground(new Color(10, 10, 18));
        add(meterPanel, BorderLayout.CENTER);

        // --- Mode toggle row (shown above settings row) ---
        JPanel modeRow = new JPanel(new FlowLayout(FlowLayout.CENTER, 10, 4));
        modeRow.setBackground(new Color(10, 10, 18));
        modeRow.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(0, 100, 160, 100)));

        JLabel modeLabel = createLabel("Mode:");
        modeRow.add(modeLabel);

        ButtonGroup modeGroup = new ButtonGroup();
        String[] modeNames = {"VU", "RMS", "Peak", "dBFS", "M/S", "Monitor"};
        for (int i = 0; i < modeNames.length; i++) {
            final int idx = i;
            JToggleButton b = createModeButton(modeNames[i]);
            b.addActionListener(e -> {
                meterMode = idx;
                smoothedLevelL = 0;
                smoothedLevelR = 0;
                peakHoldL = 0;
                peakHoldR = 0;
            });
            modeGroup.add(b);
            modeRow.add(b);
            if (i == 0) b.setSelected(true);
        }

        // --- Settings row ---
        JPanel controlBar = new JPanel(new FlowLayout(FlowLayout.CENTER, 15, 6));
        controlBar.setBackground(new Color(10, 10, 18));

        detectedLabel = new JLabel("Detected: --");
        detectedLabel.setForeground(new Color(0, 200, 100));
        detectedLabel.setFont(new Font("Monospaced", Font.PLAIN, 12));
        controlBar.add(detectedLabel);

        controlBar.add(createLabel("Sample Rate:"));

        rateCombo = new JComboBox<>();
        for (float rate : SAMPLE_RATES) {
            rateCombo.addItem(formatRate(rate));
        }
        rateCombo.setFont(new Font("Monospaced", Font.PLAIN, 12));
        rateCombo.addActionListener(e -> {
            int idx = rateCombo.getSelectedIndex();
            if (idx >= 0) {
                restartCapture(SAMPLE_RATES[idx]);
            }
        });
        controlBar.add(rateCombo);

        controlBar.add(createLabel("Bits:"));

        bitsCombo = new JComboBox<>(new String[]{"Auto", "16-bit", "24-bit"});
        bitsCombo.setFont(new Font("Monospaced", Font.PLAIN, 12));
        bitsCombo.addActionListener(e -> {
            bitDepthPreference = bitsCombo.getSelectedIndex();
            restartCapture(sampleRate);
        });
        controlBar.add(bitsCombo);

        // Stack the two rows
        JPanel bottomContainer = new JPanel();
        bottomContainer.setLayout(new BoxLayout(bottomContainer, BoxLayout.Y_AXIS));
        bottomContainer.setBackground(new Color(10, 10, 18));
        bottomContainer.add(modeRow);
        bottomContainer.add(controlBar);

        add(bottomContainer, BorderLayout.SOUTH);
        setPreferredSize(new Dimension(WIDTH, HEIGHT));

        // Auto-detect best sample rate
        sampleRate = detectSampleRate();

        // Load + pre-scale logo (optional; silent fail if missing)
        loadLogo();
    }

    private void loadLogo() {
        BufferedImage raw = null;
        try {
            // 1) Try classpath (works when logo.jpg is in the -cp directory)
            try (InputStream is = VUMeter.class.getResourceAsStream("/logo.jpg")) {
                if (is != null) raw = ImageIO.read(is);
            }
            // 2) Fall back to a few file-system locations
            if (raw == null) {
                String[] candidates = {"logo.jpg", "vuJava/logo.jpg",
                        "/Users/pablomessier/Desktop/MyFiles/vu/vuJava/logo.jpg"};
                for (String p : candidates) {
                    File f = new File(p);
                    if (f.exists()) { raw = ImageIO.read(f); break; }
                }
            }
        } catch (Exception e) {
            raw = null;
        }
        if (raw == null) return;

        // Pre-scale to target display size at 2x internal resolution (HiDPI).
        // Force a square so the circular container renders the logo proportionally.
        int targetH = LOGO_HEIGHT;
        int targetW = LOGO_HEIGHT;
        int intW = targetW * CACHE_SCALE;
        int intH = targetH * CACHE_SCALE;
        logoScaled = new BufferedImage(intW, intH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = logoScaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(raw, 0, 0, intW, intH, null);
        g.dispose();
    }

    private JLabel createLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(new Color(0, 200, 230));
        label.setFont(new Font("SansSerif", Font.BOLD, 12));
        return label;
    }

    // Custom-painted toggle button with clear on/off visual feedback
    private JToggleButton createModeButton(String label) {
        JToggleButton b = new JToggleButton(label) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

                int w = getWidth();
                int h = getHeight();
                boolean selected = isSelected();
                boolean hover = getModel().isRollover();
                boolean pressed = getModel().isPressed();

                int arc = 10;

                if (selected) {
                    // Minimal gray fill for selected state
                    g2.setColor(new Color(95, 100, 115));
                    g2.fillRoundRect(0, 0, w, h, arc, arc);
                    g2.setColor(new Color(140, 150, 170));
                    g2.setStroke(new BasicStroke(1.0f));
                    g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
                } else {
                    Color bg = pressed ? new Color(50, 55, 70)
                            : hover ? new Color(35, 40, 55) : new Color(20, 22, 32);
                    g2.setColor(bg);
                    g2.fillRoundRect(0, 0, w, h, arc, arc);
                    g2.setColor(new Color(60, 75, 100));
                    g2.setStroke(new BasicStroke(1.0f));
                    g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
                }

                // Text
                g2.setFont(getFont());
                FontMetrics fm = g2.getFontMetrics();
                int tx = (w - fm.stringWidth(getText())) / 2;
                int ty = (h + fm.getAscent()) / 2 - 2;
                if (selected) {
                    g2.setColor(Color.WHITE);
                } else {
                    g2.setColor(hover ? new Color(180, 200, 220) : new Color(130, 145, 165));
                }
                g2.drawString(getText(), tx, ty);

                g2.dispose();
            }
        };
        b.setPreferredSize(new Dimension(68, 26));
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setOpaque(false);
        b.setRolloverEnabled(true);
        b.setFont(new Font("Monospaced", Font.BOLD, 12));
        return b;
    }

    private String formatRate(float rate) {
        if (rate >= 1000) {
            return String.format("%.1f kHz", rate / 1000f);
        }
        return String.format("%.0f Hz", rate);
    }

    private float detectSampleRate() {
        // Try rates from highest to lowest, pick the highest supported
        float detected = 44100f;
        for (int i = SAMPLE_RATES.length - 1; i >= 0; i--) {
            AudioFormat fmt = new AudioFormat(SAMPLE_RATES[i], 16, 2, true, false);
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, fmt);
            if (AudioSystem.isLineSupported(info)) {
                detected = SAMPLE_RATES[i];
                break;
            }
        }
        return detected;
    }

    public void start() {
        // Set the combo to match the detected rate and update label
        SwingUtilities.invokeLater(() -> {
            detectedLabel.setText(formatRate(sampleRate) + "  |  ...  |  Stereo");
            for (int i = 0; i < SAMPLE_RATES.length; i++) {
                if (SAMPLE_RATES[i] == sampleRate) {
                    rateCombo.setSelectedIndex(i);
                    break;
                }
            }
        });

        startCaptureThread(sampleRate);

        // Adaptive repaint: 60 FPS when meters are moving, 20 FPS when idle.
        // Keeps CPU/battery low on laptops and under-powered machines.
        final Timer[] holder = new Timer[1];
        final double[] lastL = {0.0};
        final double[] lastR = {0.0};
        final int[] idleFrames = {0};
        final int[] currentDelay = {16};
        holder[0] = new Timer(currentDelay[0], e -> {
            double dL = Math.abs(smoothedLevelL - lastL[0]);
            double dR = Math.abs(smoothedLevelR - lastR[0]);
            lastL[0] = smoothedLevelL;
            lastR[0] = smoothedLevelR;
            boolean moving = (dL > 0.001) || (dR > 0.001) ||
                             (smoothedLevelL > 0.001) || (smoothedLevelR > 0.001) ||
                             clipL || clipR;
            if (moving) idleFrames[0] = 0;
            else idleFrames[0]++;
            int target = idleFrames[0] > 30 ? 50 : 16; // after ~0.5s idle -> 20 FPS
            if (target != currentDelay[0]) {
                currentDelay[0] = target;
                holder[0].setDelay(target);
            }
            repaint();
        });
        holder[0].start();
    }

    private void startCaptureThread(float rate) {
        Thread audioThread = new Thread(() -> captureAudio(rate), "AudioCapture");
        audioThread.setDaemon(true);
        audioThread.start();
    }

    private void restartCapture(float newRate) {
        // Stop current line
        synchronized (lineLock) {
            sampleRate = newRate;
            if (activeLine != null) {
                activeLine.stop();
                activeLine.close();
                activeLine = null;
            }
        }
        startCaptureThread(newRate);
    }

    // Pick the bit depth according to preference, with fallback if unsupported.
    private int resolveBitDepth(float rate, int pref, int channels) {
        AudioFormat fmt24 = new AudioFormat(rate, 24, channels, true, false);
        boolean has24 = AudioSystem.isLineSupported(new DataLine.Info(TargetDataLine.class, fmt24));
        AudioFormat fmt16 = new AudioFormat(rate, 16, channels, true, false);
        boolean has16 = AudioSystem.isLineSupported(new DataLine.Info(TargetDataLine.class, fmt16));

        if (pref == BITS_24 && has24) return 24;
        if (pref == BITS_16 && has16) return 16;
        // AUTO or unsupported preference: prefer 24-bit if available
        if (has24) return 24;
        if (has16) return 16;
        return 16; // caller will detect unsupported via line query
    }

    private void captureAudio(float rate) {
        int bits = resolveBitDepth(rate, bitDepthPreference, 2);
        AudioFormat format = new AudioFormat(rate, bits, 2, true, false);
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, format);

        if (!AudioSystem.isLineSupported(info)) {
            // Try mono at same bit depth
            bits = resolveBitDepth(rate, bitDepthPreference, 1);
            format = new AudioFormat(rate, bits, 1, true, false);
            info = new DataLine.Info(TargetDataLine.class, format);
            if (!AudioSystem.isLineSupported(info)) {
                System.err.println("Audio line not supported at " + rate + " Hz");
                return;
            }
        }

        try (TargetDataLine line = (TargetDataLine) AudioSystem.getLine(info)) {
            synchronized (lineLock) {
                activeLine = line;
            }
            line.open(format);
            line.start();
            final int channels = format.getChannels();
            final int bitsFinal = format.getSampleSizeInBits();
            System.out.println("Capturing " + channels + "ch audio at " + rate + " Hz, " + bitsFinal + "-bit");

            // Update status label from the EDT
            SwingUtilities.invokeLater(() -> detectedLabel.setText(
                    formatRate(rate) + "  |  " + bitsFinal + "-bit  |  " + (channels == 2 ? "Stereo" : "Mono")));

            // Buffer size must be a whole multiple of the frame size
            int frameSize = format.getFrameSize();
            int bufSize = (4096 / frameSize) * frameSize;
            if (bufSize <= 0) bufSize = frameSize * 256;
            byte[] buffer = new byte[bufSize];

            while (running) {
                synchronized (lineLock) {
                    if (activeLine != line) return; // replaced by restart
                }
                int bytesRead = line.read(buffer, 0, buffer.length);
                if (bytesRead > 0) {
                    if (channels == 2) {
                        if (bitsFinal == 24) calculateStereoLevels24(buffer, bytesRead);
                        else calculateStereoLevels(buffer, bytesRead);
                    } else {
                        if (bitsFinal == 24) calculateMonoLevels24(buffer, bytesRead);
                        else calculateMonoLevels(buffer, bytesRead);
                    }
                }
            }
        } catch (LineUnavailableException e) {
            System.err.println("Could not open audio line: " + e.getMessage());
        }
    }

    private void calculateStereoLevels(byte[] buffer, int bytesRead) {
        long sumL = 0, sumR = 0, sumLR = 0, sumM = 0, sumSs = 0;
        int maxL = 0, maxR = 0;
        int frames = bytesRead / 4;
        for (int i = 0; i < bytesRead - 3; i += 4) {
            int sampleL = (buffer[i] & 0xFF) | (buffer[i + 1] << 8);
            int sampleR = (buffer[i + 2] & 0xFF) | (buffer[i + 3] << 8);
            int mid = (sampleL + sampleR) >> 1;
            int side = (sampleL - sampleR) >> 1;
            sumL += (long) sampleL * sampleL;
            sumR += (long) sampleR * sampleR;
            sumLR += (long) sampleL * sampleR;
            sumM += (long) mid * mid;
            sumSs += (long) side * side;
            int absL = Math.abs(sampleL);
            int absR = Math.abs(sampleR);
            if (absL > maxL) maxL = absL;
            if (absR > maxR) maxR = absR;
        }

        // Phase correlation: Pearson coefficient Σ(L*R) / √(Σ(L²) * Σ(R²))
        double denom = Math.sqrt((double) sumL * (double) sumR);
        currentCorrelation = (denom > 0) ? Math.max(-1.0, Math.min(1.0, (double) sumLR / denom)) : 0.0;
        double rmsL = Math.sqrt((double) sumL / frames);
        double rmsR = Math.sqrt((double) sumR / frames);
        double rmsM = Math.sqrt((double) sumM / frames);
        double rmsS = Math.sqrt((double) sumSs / frames);

        double dbRmsL = 20.0 * Math.log10(Math.max(rmsL, 1e-10) / 32768.0);
        double dbRmsR = 20.0 * Math.log10(Math.max(rmsR, 1e-10) / 32768.0);
        currentRmsL = Math.max(0.0, Math.min(1.0, (dbRmsL + 60.0) / 60.0));
        currentRmsR = Math.max(0.0, Math.min(1.0, (dbRmsR + 60.0) / 60.0));

        double dbRmsM = 20.0 * Math.log10(Math.max(rmsM, 1e-10) / 32768.0);
        double dbRmsS = 20.0 * Math.log10(Math.max(rmsS, 1e-10) / 32768.0);
        currentRmsM = Math.max(0.0, Math.min(1.0, (dbRmsM + 60.0) / 60.0));
        currentRmsS = Math.max(0.0, Math.min(1.0, (dbRmsS + 60.0) / 60.0));

        double dbPeakL = 20.0 * Math.log10(Math.max(maxL, 1e-10) / 32768.0);
        double dbPeakR = 20.0 * Math.log10(Math.max(maxR, 1e-10) / 32768.0);
        currentPeakL = Math.max(0.0, Math.min(1.0, (dbPeakL + 60.0) / 60.0));
        currentPeakR = Math.max(0.0, Math.min(1.0, (dbPeakR + 60.0) / 60.0));

        // Crest factor (dB) = 20*log10(peak/rms), averaged across channels
        double cfL = 20.0 * Math.log10(Math.max(maxL, 1e-10) / Math.max(rmsL, 1e-10));
        double cfR = 20.0 * Math.log10(Math.max(maxR, 1e-10) / Math.max(rmsR, 1e-10));
        currentCrestFactor = Math.max(0, (cfL + cfR) / 2.0);

        // LUFS + windowed RMS: feed per-channel normalized mean squares into the shared ring
        double msL = (sumL / (double) frames) / (32768.0 * 32768.0);
        double msR = (sumR / (double) frames) / (32768.0 * 32768.0);
        updateMeterHistory(msL, msR);

        long now = System.currentTimeMillis();
        if (maxL >= 32500) { clipL = true; clipTimeL = now; }
        if (maxR >= 32500) { clipR = true; clipTimeR = now; }
    }

    private void calculateMonoLevels(byte[] buffer, int bytesRead) {
        long sum = 0;
        int max = 0;
        int samples = bytesRead / 2;
        for (int i = 0; i < bytesRead - 1; i += 2) {
            int sample = (buffer[i] & 0xFF) | (buffer[i + 1] << 8);
            sum += (long) sample * sample;
            int abs = Math.abs(sample);
            if (abs > max) max = abs;
        }
        double rms = Math.sqrt((double) sum / samples);

        double dbRms = 20.0 * Math.log10(Math.max(rms, 1e-10) / 32768.0);
        double rmsLevel = Math.max(0.0, Math.min(1.0, (dbRms + 60.0) / 60.0));
        currentRmsL = rmsLevel;
        currentRmsR = rmsLevel;

        double dbPeak = 20.0 * Math.log10(Math.max(max, 1e-10) / 32768.0);
        double peakLevel = Math.max(0.0, Math.min(1.0, (dbPeak + 60.0) / 60.0));
        currentPeakL = peakLevel;
        currentPeakR = peakLevel;

        long now = System.currentTimeMillis();
        if (max >= 32500) { clipL = true; clipTimeL = now; clipR = true; clipTimeR = now; }
        currentCorrelation = 1.0; // Mono = perfectly correlated
        double cf = 20.0 * Math.log10(Math.max(max, 1e-10) / Math.max(rms, 1e-10));
        currentCrestFactor = Math.max(0, cf);

        // Mid = mono, Side = 0 for mono input
        currentRmsM = rmsLevel;
        currentRmsS = 0.0;

        // LUFS + windowed RMS (mono duplicated to both channels)
        double ms = (sum / (double) samples) / (32768.0 * 32768.0);
        updateMeterHistory(ms, ms);
    }

    // 24-bit little-endian signed stereo: 3 bytes L + 3 bytes R per frame (6 bytes/frame)
    private void calculateStereoLevels24(byte[] buffer, int bytesRead) {
        final double MAX = 8388608.0;          // 2^23
        final int CLIP_THRESH = 8319488;       // ~99.2% of full scale
        double sumL = 0, sumR = 0, sumLR = 0, sumM = 0, sumSs = 0;
        int maxL = 0, maxR = 0;
        int frames = bytesRead / 6;
        for (int i = 0; i + 5 < bytesRead; i += 6) {
            int sL = (buffer[i] & 0xFF) | ((buffer[i + 1] & 0xFF) << 8) | (buffer[i + 2] << 16);
            int sR = (buffer[i + 3] & 0xFF) | ((buffer[i + 4] & 0xFF) << 8) | (buffer[i + 5] << 16);
            int mid = (sL + sR) >> 1;
            int side = (sL - sR) >> 1;
            sumL += (double) sL * sL;
            sumR += (double) sR * sR;
            sumLR += (double) sL * sR;
            sumM += (double) mid * mid;
            sumSs += (double) side * side;
            int absL = Math.abs(sL);
            int absR = Math.abs(sR);
            if (absL > maxL) maxL = absL;
            if (absR > maxR) maxR = absR;
        }

        double denom = Math.sqrt(sumL * sumR);
        currentCorrelation = (denom > 0) ? Math.max(-1.0, Math.min(1.0, sumLR / denom)) : 0.0;

        double rmsL = Math.sqrt(sumL / frames);
        double rmsR = Math.sqrt(sumR / frames);
        double rmsM = Math.sqrt(sumM / frames);
        double rmsS = Math.sqrt(sumSs / frames);

        double dbRmsL = 20.0 * Math.log10(Math.max(rmsL, 1e-10) / MAX);
        double dbRmsR = 20.0 * Math.log10(Math.max(rmsR, 1e-10) / MAX);
        currentRmsL = Math.max(0.0, Math.min(1.0, (dbRmsL + 60.0) / 60.0));
        currentRmsR = Math.max(0.0, Math.min(1.0, (dbRmsR + 60.0) / 60.0));

        double dbRmsM = 20.0 * Math.log10(Math.max(rmsM, 1e-10) / MAX);
        double dbRmsS = 20.0 * Math.log10(Math.max(rmsS, 1e-10) / MAX);
        currentRmsM = Math.max(0.0, Math.min(1.0, (dbRmsM + 60.0) / 60.0));
        currentRmsS = Math.max(0.0, Math.min(1.0, (dbRmsS + 60.0) / 60.0));

        double dbPeakL = 20.0 * Math.log10(Math.max(maxL, 1e-10) / MAX);
        double dbPeakR = 20.0 * Math.log10(Math.max(maxR, 1e-10) / MAX);
        currentPeakL = Math.max(0.0, Math.min(1.0, (dbPeakL + 60.0) / 60.0));
        currentPeakR = Math.max(0.0, Math.min(1.0, (dbPeakR + 60.0) / 60.0));

        double cfL = 20.0 * Math.log10(Math.max(maxL, 1e-10) / Math.max(rmsL, 1e-10));
        double cfR = 20.0 * Math.log10(Math.max(maxR, 1e-10) / Math.max(rmsR, 1e-10));
        currentCrestFactor = Math.max(0, (cfL + cfR) / 2.0);

        // LUFS + windowed RMS (24-bit stereo)
        double msL = (sumL / (double) frames) / (MAX * MAX);
        double msR = (sumR / (double) frames) / (MAX * MAX);
        updateMeterHistory(msL, msR);

        long now = System.currentTimeMillis();
        if (maxL >= CLIP_THRESH) { clipL = true; clipTimeL = now; }
        if (maxR >= CLIP_THRESH) { clipR = true; clipTimeR = now; }
    }

    private void calculateMonoLevels24(byte[] buffer, int bytesRead) {
        final double MAX = 8388608.0;
        final int CLIP_THRESH = 8319488;
        double sum = 0;
        int max = 0;
        int samples = bytesRead / 3;
        for (int i = 0; i + 2 < bytesRead; i += 3) {
            int s = (buffer[i] & 0xFF) | ((buffer[i + 1] & 0xFF) << 8) | (buffer[i + 2] << 16);
            sum += (double) s * s;
            int abs = Math.abs(s);
            if (abs > max) max = abs;
        }
        double rms = Math.sqrt(sum / samples);

        double dbRms = 20.0 * Math.log10(Math.max(rms, 1e-10) / MAX);
        double rmsLevel = Math.max(0.0, Math.min(1.0, (dbRms + 60.0) / 60.0));
        currentRmsL = rmsLevel;
        currentRmsR = rmsLevel;

        double dbPeak = 20.0 * Math.log10(Math.max(max, 1e-10) / MAX);
        double peakLevel = Math.max(0.0, Math.min(1.0, (dbPeak + 60.0) / 60.0));
        currentPeakL = peakLevel;
        currentPeakR = peakLevel;

        long now = System.currentTimeMillis();
        if (max >= CLIP_THRESH) { clipL = true; clipTimeL = now; clipR = true; clipTimeR = now; }
        currentCorrelation = 1.0;
        double cf = 20.0 * Math.log10(Math.max(max, 1e-10) / Math.max(rms, 1e-10));
        currentCrestFactor = Math.max(0, cf);

        // Mid = mono, Side = 0
        currentRmsM = rmsLevel;
        currentRmsS = 0.0;

        double ms = (sum / (double) samples) / (MAX * MAX);
        updateMeterHistory(ms, ms);
    }

    // Unified history update: populates the per-channel + combined power ring, then
    // derives LUFS windows (400 ms / 3000 ms / integrated) AND the 300 ms windowed RMS
    // used by MODE_RMS. Single lock, single ring walk, zero per-call allocations.
    // NOTE: LUFS here is RMS-based without K-weighting, so values are approximate ("LU-like").
    private void updateMeterHistory(double msL, double msR) {
        double blockLoudness = msL + msR;
        if (!Double.isFinite(blockLoudness) || blockLoudness < 0) return;
        long nowMs = System.currentTimeMillis();

        synchronized (lufsLock) {
            // Append to ring buffer (overwrite oldest if full).
            lufsTimesRing[lufsRingHead] = nowMs;
            lufsPowersRing[lufsRingHead] = blockLoudness;
            rmsPowerRingL[lufsRingHead] = msL;
            rmsPowerRingR[lufsRingHead] = msR;
            lufsRingHead = (lufsRingHead + 1) % LUFS_RING_SIZE;
            if (lufsRingCount < LUFS_RING_SIZE) lufsRingCount++;

            // Walk backward from newest to compute all windows in a single pass
            double sum400 = 0, sum3000 = 0;
            int n400 = 0, n3000 = 0;
            double sumRmsL = 0, sumRmsR = 0;
            int nRms = 0;

            int idx = lufsRingHead - 1;
            if (idx < 0) idx += LUFS_RING_SIZE;
            for (int i = 0; i < lufsRingCount; i++) {
                long age = nowMs - lufsTimesRing[idx];
                if (age > 3100) break; // entries only get older from here
                double p = lufsPowersRing[idx];
                if (age <= 3000) { sum3000 += p; n3000++; }
                if (age <= 400)  { sum400  += p; n400++; }
                if (age <= RMS_WINDOW_MS) {
                    sumRmsL += rmsPowerRingL[idx];
                    sumRmsR += rmsPowerRingR[idx];
                    nRms++;
                }
                idx--;
                if (idx < 0) idx += LUFS_RING_SIZE;
            }
            if (n400 > 0) {
                double avg = sum400 / n400;
                lufsMomentary = -0.691 + 10.0 * Math.log10(Math.max(avg, 1e-12));
            }
            if (n3000 > 0) {
                double avg = sum3000 / n3000;
                lufsShortTerm = -0.691 + 10.0 * Math.log10(Math.max(avg, 1e-12));
            }
            if (nRms > 0) {
                // True 300 ms RMS: sqrt(mean of mean-squares), then dB, then normalized 0..1
                double rmsNormL = Math.sqrt(sumRmsL / nRms);
                double rmsNormR = Math.sqrt(sumRmsR / nRms);
                double dbL = 20.0 * Math.log10(Math.max(rmsNormL, 1e-10));
                double dbR = 20.0 * Math.log10(Math.max(rmsNormR, 1e-10));
                windowedRmsL = Math.max(0.0, Math.min(1.0, (dbL + 60.0) / 60.0));
                windowedRmsR = Math.max(0.0, Math.min(1.0, (dbR + 60.0) / 60.0));
            }
        }

        // Integrated LUFS: running average across all blocks since start
        integratedPowerSum += blockLoudness;
        integratedPowerCount++;
        double avg = integratedPowerSum / integratedPowerCount;
        lufsIntegrated = -0.691 + 10.0 * Math.log10(Math.max(avg, 1e-12));
    }

    private void paintMeters(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        // High-quality image downscaling so 2x cached sprites stay crisp on HiDPI
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        int w = getWidth();
        int h = HEIGHT - CONTROL_BAR_H;

        // Select input level and smoothing based on mode
        int mode = meterMode;
        double inputL, inputR;
        double smoothing;

        // Peak/dBFS use asymmetric ballistics below (fast attack, slow release);
        // other modes use the generic lerp smoothing.
        boolean peakBallistic = (mode == MODE_PEAK || mode == MODE_DBFS);

        switch (mode) {
            case MODE_PEAK:
            case MODE_DBFS:
                inputL = currentPeakL;
                inputR = currentPeakR;
                smoothing = 0; // unused when ballistic path runs
                break;
            case MODE_RMS:
                // True 300 ms windowed RMS (sliding integration of mean-squares)
                inputL = windowedRmsL;
                inputR = windowedRmsR;
                smoothing = 0.5; // Light visual easing; 300 ms window already provides the slow response
                break;
            case MODE_MS:
                // Left meter tracks Mid, right meter tracks Side (RMS-based, VU ballistics)
                inputL = currentRmsM;
                inputR = currentRmsS;
                smoothing = NEEDLE_SMOOTHING;
                break;
            case MODE_MONITORING:
                // Main needle uses VU ballistics (RMS source, slow smoothing)
                inputL = currentRmsL;
                inputR = currentRmsR;
                smoothing = NEEDLE_SMOOTHING;
                // Phantom trackers update with their own ballistics
                phRmsL += (currentRmsL - phRmsL) * 0.35;
                phRmsR += (currentRmsR - phRmsR) * 0.35;
                phPeakL += (currentPeakL - phPeakL) * 0.6;
                phPeakR += (currentPeakR - phPeakR) * 0.6;
                phDbfsL += (currentPeakL - phDbfsL) * 0.8;
                phDbfsR += (currentPeakR - phDbfsR) * 0.8;
                phMid += (currentRmsM - phMid) * 0.35;
                phSide += (currentRmsS - phSide) * 0.35;
                break;
            default: // MODE_VU
                inputL = currentRmsL;
                inputR = currentRmsR;
                smoothing = NEEDLE_SMOOTHING; // Slow VU ballistics
                break;
        }

        // --- Smooth levels ---
        // Peak ballistics: instant attack, ~20 dB/sec release. In normalized [0..1]
        // units mapped to -60..0 dB, 20 dB/sec at 60 FPS = 0.0056 units/frame.
        // (For proper ITU-R BS.1770-4 True Peak, inter-sample peaks would need to be
        // detected via a bandlimited 4x polyphase FIR upsampler. Linear oversampling
        // cannot exceed the sample endpoints, so it's not implemented here.)
        if (peakBallistic) {
            final double RELEASE_PER_FRAME = 0.0056;
            if (inputL >= smoothedLevelL) smoothedLevelL = inputL;
            else smoothedLevelL = Math.max(inputL, smoothedLevelL - RELEASE_PER_FRAME);
            if (inputR >= smoothedLevelR) smoothedLevelR = inputR;
            else smoothedLevelR = Math.max(inputR, smoothedLevelR - RELEASE_PER_FRAME);
        } else {
            smoothedLevelL += (inputL - smoothedLevelL) * smoothing;
            smoothedLevelR += (inputR - smoothedLevelR) * smoothing;
        }

        // Peak hold with decay
        if (inputL > peakHoldL) peakHoldL = inputL;
        else peakHoldL = Math.max(0, peakHoldL - PEAK_DECAY);

        if (inputR > peakHoldR) peakHoldR = inputR;
        else peakHoldR = Math.max(0, peakHoldR - PEAK_DECAY);

        // --- Dark background ---
        GradientPaint bgGrad = new GradientPaint(0, 0, new Color(12, 12, 22),
                                                  0, h, new Color(6, 6, 14));
        g2.setPaint(bgGrad);
        g2.fillRect(0, 0, w, h);

        // Neon outer border
        for (int gl = 3; gl >= 1; gl--) {
            g2.setColor(new Color(0, 140, 220, 12 * gl));
            g2.setStroke(new BasicStroke(gl * 2 + 1));
            g2.drawRoundRect(2, 2, w - 4, h - 4, 18, 18);
        }
        g2.setColor(new Color(0, 120, 180, 150));
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawRoundRect(2, 2, w - 4, h - 4, 18, 18);

        // --- Title with neon glow ---
        g2.setFont(new Font("SansSerif", Font.BOLD, 15));
        String[] modeTitles = {"STEREO VU METER", "STEREO RMS METER", "STEREO PEAK METER", "STEREO dBFS METER", "MID / SIDE METER", "STEREO MONITORING"};
        String title = modeTitles[mode];
        FontMetrics fm = g2.getFontMetrics();
        int titleX = (w - fm.stringWidth(title)) / 2;
        // Glow layers
        for (int gl = 3; gl >= 1; gl--) {
            g2.setColor(new Color(0, 220, 255, 18 * gl));
            g2.drawString(title, titleX - gl, 22);
            g2.drawString(title, titleX + gl, 22);
            g2.drawString(title, titleX, 22 - gl);
            g2.drawString(title, titleX, 22 + gl);
        }
        g2.setColor(new Color(0, 240, 255));
        g2.drawString(title, titleX, 22);

        // --- Draw two meters side by side ---
        int gap = 20;
        int meterW = (w - gap - 40) / 2; // 40 = outer margins
        int meterX_L = 20;
        int meterX_R = 20 + meterW + gap;
        int meterY = 28;
        int meterH = 150;

        // Manage clip hold timing
        long now = System.currentTimeMillis();
        boolean clippingL = clipL && (now - clipTimeL < CLIP_HOLD_MS);
        boolean clippingR = clipR && (now - clipTimeR < CLIP_HOLD_MS);
        if (!clippingL) clipL = false;
        if (!clippingR) clipR = false;

        boolean monitoring = (mode == MODE_MONITORING);
        boolean msMode = (mode == MODE_MS);
        String chLabelL = msMode ? "M" : "L";
        String chLabelR = msMode ? "S" : "R";
        drawAnalogMeter(g2, meterX_L, meterY, meterW, meterH, smoothedLevelL, chLabelL, clippingL,
                monitoring, phRmsL, phPeakL, phDbfsL, phMid);
        drawAnalogMeter(g2, meterX_R, meterY, meterW, meterH, smoothedLevelR, chLabelR, clippingR,
                monitoring, phRmsR, phPeakR, phDbfsR, phSide);

        // --- LED bars ---
        int ledY = meterY + meterH + 6;
        int ledH = 16;
        drawLedBar(g2, meterX_L, ledY, meterW, ledH, smoothedLevelL, peakHoldL);
        drawLedBar(g2, meterX_R, ledY, meterW, ledH, smoothedLevelR, peakHoldR);

        // --- dB readouts with neon glow ---
        int dbY = ledY + ledH + 12;
        double dbL = -60.0 + smoothedLevelL * 60.0;
        double dbR = -60.0 + smoothedLevelR * 60.0;

        g2.setFont(new Font("Monospaced", Font.BOLD, 14));

        String[] modeUnits = {"dB VU", "dB RMS", "dB Peak", "dBFS", "dB VU", "dB VU"};
        String unit = modeUnits[mode];
        // Higher precision for peak-based modes (matches DAW/mastering meter conventions)
        String fmtStr = (mode == MODE_PEAK || mode == MODE_DBFS) ? "%s: %.2f %s" : "%s: %.1f %s";
        String dbTextL = String.format(fmtStr, chLabelL, dbL, unit);
        String dbTextR = String.format(fmtStr, chLabelR, dbR, unit);
        FontMetrics dbFm = g2.getFontMetrics();

        int dxL = meterX_L + (meterW - dbFm.stringWidth(dbTextL)) / 2;
        int dxR = meterX_R + (meterW - dbFm.stringWidth(dbTextR)) / 2;
        // Glow
        g2.setColor(new Color(0, 255, 200, 35));
        g2.drawString(dbTextL, dxL - 1, dbY);
        g2.drawString(dbTextL, dxL + 1, dbY);
        g2.drawString(dbTextR, dxR - 1, dbY);
        g2.drawString(dbTextR, dxR + 1, dbY);
        g2.setColor(new Color(0, 255, 200));
        g2.drawString(dbTextL, dxL, dbY);
        g2.drawString(dbTextR, dxR, dbY);

        // --- Clip LED readouts (right side of each meter column) ---
        int clipDotSize = 8;
        int clipDotY = dbY - clipDotSize + 1;
        drawClipReadout(g2, meterX_L + meterW - 32, clipDotY, clipDotSize, clippingL);
        drawClipReadout(g2, meterX_R + meterW - 32, clipDotY, clipDotSize, clippingR);

        // --- Phase correlation meter ---
        smoothedCorrelation += (currentCorrelation - smoothedCorrelation) * 0.2;
        int phaseY = dbY + 10;
        int phaseH = 12;
        drawPhaseCorrelation(g2, meterX_L, phaseY, meterX_R + meterW - meterX_L, phaseH, smoothedCorrelation);

        // --- Crest factor meter ---
        smoothedCrest += (currentCrestFactor - smoothedCrest) * 0.15;
        int crestY = phaseY + phaseH + 34;
        int crestH = 12;
        drawCrestFactor(g2, meterX_L, crestY, meterX_R + meterW - meterX_L, crestH, smoothedCrest);

        // --- LUFS readouts ---
        int lufsY = crestY + crestH + 44;
        drawLufsReadouts(g2, meterX_L, lufsY, meterX_R + meterW - meterX_L);

        // --- Logo in a circular container (centered below LUFS) ---
        int logoBottom = 0;
        int logoCenterX = w / 2;
        if (logoScaled != null) {
            int logoW = logoScaled.getWidth() / CACHE_SCALE;
            int logoH = logoScaled.getHeight() / CACHE_SCALE;
            int logoY = lufsY + 24;
            int logoX = (w - logoW) / 2;

            // Clip image to a circle and draw
            Shape savedClip = g2.getClip();
            g2.setClip(new Ellipse2D.Float(logoX, logoY, logoW, logoH));
            g2.drawImage(logoScaled, logoX, logoY, logoW, logoH, null);
            g2.setClip(savedClip);

            // Crisp cyan rim
            g2.setStroke(new BasicStroke(1.5f));
            g2.setColor(new Color(0, 180, 220, 220));
            g2.drawOval(logoX, logoY, logoW - 1, logoH - 1);
            // Faint inner highlight ring (adds depth)
            g2.setStroke(new BasicStroke(0.8f));
            g2.setColor(new Color(120, 230, 255, 80));
            g2.drawOval(logoX + 2, logoY + 2, logoW - 5, logoH - 5);

            logoBottom = logoY + logoH;
        }

        // --- "MESSIER MASTERING" brand label below logo (matches PHASE/CREST title style) ---
        if (logoBottom > 0) {
            g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            g2.setColor(new Color(0, 180, 220, 180));
            String brand = "MESSIER MASTERING";
            FontMetrics bfm = g2.getFontMetrics();
            g2.drawString(brand, logoCenterX - bfm.stringWidth(brand) / 2, logoBottom + 14);
        }

        g2.dispose();
    }

    private void drawAnalogMeter(Graphics2D g2, int mx, int my, int mw, int mh,
                                  double level, String channelLabel, boolean clipping,
                                  boolean monitoring, double phRms, double phPeak, double phDbfs,
                                  double phMs) {
        // Rebuild cached face when dimensions change (otherwise reuse from prior frame)
        // Face is channel-agnostic now; channel label is drawn dynamically below.
        if (faceCacheMw != mw || faceCacheMh != mh || faceImageL == null) {
            faceImageL = buildFaceImage(mw, mh);
            faceCacheMw = mw;
            faceCacheMh = mh;
        }
        // Draw at logical 1x size (the image stores a 2x rasterization)
        g2.drawImage(faceImageL, mx - 3, my - 3, mw + 6, mh + 6, null);

        // Clip to face rect for the dynamic overlay (needles, pivot, channel label)
        Shape oldClip = g2.getClip();
        g2.setClip(new Rectangle2D.Float(mx, my, mw, mh));

        // Channel label (L/R/M/S) drawn dynamically so M/S mode works without extra caches
        g2.setFont(FONT_SERIF_BOLD_11);
        g2.setColor(COLOR_CHANNEL_LABEL);
        g2.drawString(channelLabel, mx + 6, my + 14);

        int centerX = mx + mw / 2;
        int centerY = my + mh + 8;
        int radius = Math.min(mw / 2 - 8, mh - 10);
        double startAngle = Math.toRadians(155);
        double totalSweep = startAngle - Math.toRadians(25);

        // --- Phantom needles (MONITORING mode only) ---
        if (monitoring) {
            drawPhantomNeedle(g2, centerX, centerY, radius, startAngle, totalSweep, phRms, COLOR_PHANTOM_RMS);
            drawPhantomNeedle(g2, centerX, centerY, radius, startAngle, totalSweep, phPeak, COLOR_PHANTOM_PEAK);
            drawPhantomNeedle(g2, centerX, centerY, radius, startAngle, totalSweep, phDbfs, COLOR_PHANTOM_FS);

            // Left meter shows Mid phantom, Right meter shows Side phantom
            boolean isLeft = "L".equals(channelLabel);
            Color msColor = isLeft ? COLOR_PHANTOM_MID : COLOR_PHANTOM_SIDE;
            String msLabel = isLeft ? "MID" : "SIDE";
            drawPhantomNeedle(g2, centerX, centerY, radius, startAngle, totalSweep, phMs, msColor);

            g2.setFont(FONT_SANS_BOLD_7);
            int lgX = mx + 6;
            int lgY = my + 24;
            drawPhantomLegend(g2, lgX, lgY, COLOR_PHANTOM_RMS, "RMS");
            drawPhantomLegend(g2, lgX, lgY + 9, COLOR_PHANTOM_PEAK, "PK");
            drawPhantomLegend(g2, lgX, lgY + 18, COLOR_PHANTOM_FS, "FS");
            drawPhantomLegend(g2, lgX, lgY + 27, msColor, msLabel);
        }

        // --- Tapered needle (main) with shadow ---
        double needleAngle = startAngle - level * totalSweep;
        int needleLen = radius - 2;
        double tipX = centerX + needleLen * Math.cos(needleAngle);
        double tipY = centerY - needleLen * Math.sin(needleAngle);
        double perpX = Math.sin(needleAngle);
        double perpY = Math.cos(needleAngle);
        double baseW = 2.2;
        double tipW = 0.3;

        int[] nxPts = {
            (int)(centerX - baseW * perpX), (int)(tipX - tipW * perpX),
            (int)(tipX + tipW * perpX), (int)(centerX + baseW * perpX)
        };
        int[] nyPts = {
            (int)(centerY - baseW * perpY), (int)(tipY - tipW * perpY),
            (int)(tipY + tipW * perpY), (int)(centerY + baseW * perpY)
        };

        // Shadow (offset +2,+2)
        int[] sxPts = {nxPts[0] + 2, nxPts[1] + 2, nxPts[2] + 2, nxPts[3] + 2};
        int[] syPts = {nyPts[0] + 2, nyPts[1] + 2, nyPts[2] + 2, nyPts[3] + 2};
        g2.setColor(COLOR_NEEDLE_SHADOW);
        g2.fillPolygon(sxPts, syPts, 4);

        // Body + outline
        g2.setColor(COLOR_NEEDLE_BODY);
        g2.fillPolygon(nxPts, nyPts, 4);
        g2.setColor(COLOR_NEEDLE_OUTLINE);
        g2.setStroke(STROKE_0_5);
        g2.drawPolygon(nxPts, nyPts, 4);

        // Pivot hub
        int pivotR = 6;
        g2.setColor(COLOR_PIVOT_FILL);
        g2.fillOval(centerX - pivotR, centerY - pivotR, pivotR * 2, pivotR * 2);
        g2.setColor(COLOR_PIVOT_BORDER);
        g2.setStroke(STROKE_1_0);
        g2.drawOval(centerX - pivotR, centerY - pivotR, pivotR * 2, pivotR * 2);
        g2.setColor(COLOR_PIVOT_HIGHLIGHT);
        g2.fillOval(centerX - 2, centerY - 3, 4, 4);

        g2.setClip(oldClip);

        // --- Clip indicator LED (red circular LED on top-right of bezel) ---
        int ledSize = 10;
        int ledX = mx + mw - ledSize - 6;
        int ledY2 = my + 5;
        if (clipping) {
            for (int gl = 4; gl >= 1; gl--) {
                g2.setColor(new Color(255, 0, 0, 20 * gl));
                g2.fillOval(ledX - gl * 2, ledY2 - gl * 2, ledSize + gl * 4, ledSize + gl * 4);
            }
            RadialGradientPaint clipGlow = new RadialGradientPaint(
                    ledX + ledSize / 2, ledY2 + ledSize / 2, ledSize / 2.0f,
                    new float[]{0.0f, 0.5f, 1.0f},
                    new Color[]{
                            new Color(255, 180, 180),
                            new Color(255, 30, 30),
                            new Color(180, 0, 0)
                    });
            g2.setPaint(clipGlow);
            g2.fillOval(ledX, ledY2, ledSize, ledSize);
            g2.setColor(COLOR_LED_SPECULAR);
            g2.fillOval(ledX + 2, ledY2 + 1, 4, 3);
        } else {
            g2.setColor(COLOR_CLIP_LED_OFF_FILL);
            g2.fillOval(ledX, ledY2, ledSize, ledSize);
            g2.setColor(COLOR_CLIP_LED_OFF_BORDER);
            g2.drawOval(ledX, ledY2, ledSize, ledSize);
        }
        g2.setFont(FONT_SANS_BOLD_7);
        g2.setColor(clipping ? COLOR_CLIP_LABEL_ON : COLOR_CLIP_LABEL_OFF);
        g2.drawString("CLIP", ledX - 24, ledY2 + 9);
    }

    // Build a one-time BufferedImage containing all STATIC meter artwork:
    // bezel, amber face + glows, scale ticks, labels, arcs, "VU" text, "PEAK".
    // Channel label is NOT baked in — drawn dynamically so L/R/M/S all share one cache.
    // The image is (mw+6)x(mh+6) — bezel extends 3px around the face.
    // Reused every frame; rebuilt only when dimensions change.
    private BufferedImage buildFaceImage(int mw, int mh) {
        int iw = mw + 6;
        int ih = mh + 6;
        // 2x internal resolution for HiDPI crispness; logical drawing coords remain the same.
        BufferedImage img = new BufferedImage(iw * CACHE_SCALE, ih * CACHE_SCALE,
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.scale(CACHE_SCALE, CACHE_SCALE);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        // Image-local coords: bezel at (0,0), face at (3,3)
        int mx = 3;
        int my = 3;

        // --- Bezel ---
        g2.setColor(new Color(25, 25, 25));
        g2.fillRoundRect(0, 0, iw, ih, 8, 8);
        g2.setColor(new Color(50, 50, 50));
        g2.setStroke(new BasicStroke(1.5f));
        g2.drawRoundRect(0, 0, iw - 1, ih - 1, 8, 8);
        g2.setColor(new Color(70, 70, 70));
        g2.drawLine(mx, my - 2, mx + mw - 1, my - 2);

        // Clip to face for glow/sheen layers
        g2.setClip(new Rectangle2D.Float(mx, my, mw, mh));

        // Amber face base
        GradientPaint faceBg = new GradientPaint(
                mx, my, new Color(150, 95, 30),
                mx, my + mh, new Color(235, 175, 65));
        g2.setPaint(faceBg);
        g2.fillRect(mx, my, mw, mh);

        // Main bulb glow (origin near bottom-center)
        int bulbX = mx + mw / 2;
        int bulbY = my + mh - 4;
        float bulbRadius = mh * 1.35f;
        RadialGradientPaint bulbGlow = new RadialGradientPaint(
                bulbX, bulbY, bulbRadius,
                new float[]{0.0f, 0.15f, 0.4f, 0.75f, 1.0f},
                new Color[]{
                        new Color(255, 250, 215, 255),
                        new Color(255, 240, 170, 220),
                        new Color(255, 210, 110, 160),
                        new Color(210, 140, 50, 70),
                        new Color(120, 70, 20, 0)
                });
        g2.setPaint(bulbGlow);
        g2.fillRect(mx, my, mw, mh);

        // Intense hot spot (filament)
        RadialGradientPaint hotSpot = new RadialGradientPaint(
                bulbX, bulbY, mh * 0.5f,
                new float[]{0.0f, 0.35f, 1.0f},
                new Color[]{
                        new Color(255, 255, 240, 200),
                        new Color(255, 240, 170, 70),
                        new Color(255, 220, 100, 0)
                });
        g2.setPaint(hotSpot);
        g2.fillRect(mx, my, mw, mh);

        // Top darkening
        GradientPaint topDark = new GradientPaint(
                mx, my, new Color(30, 15, 0, 170),
                mx, my + (int)(mh * 0.6f), new Color(30, 15, 0, 0));
        g2.setPaint(topDark);
        g2.fillRect(mx, my, mw, mh);

        // Glass sheen
        GradientPaint sheen = new GradientPaint(
                mx, my, new Color(255, 255, 240, 32),
                mx, my + mh / 3f, new Color(255, 255, 240, 0));
        g2.setPaint(sheen);
        g2.fillRect(mx, my, mw, mh / 2);

        int centerX = mx + mw / 2;
        int centerY = my + mh + 8;
        int radius = Math.min(mw / 2 - 8, mh - 10);
        double startAngle = Math.toRadians(155);
        double endAngle = Math.toRadians(25);
        double totalSweep = startAngle - endAngle;

        Color black = new Color(30, 30, 30);
        Color redColor = new Color(180, 25, 25);

        // dB scale + polarity signs
        String[] dbLabels = {"20", "10", "7", "5", "3", "2", "1", "0", "1", "2", "3"};
        double[] dbPos = {0.0, 0.17, 0.27, 0.38, 0.50, 0.59, 0.66, 0.72, 0.82, 0.90, 1.0};

        g2.setFont(new Font("Serif", Font.BOLD, 11));
        double minusAngle = startAngle + Math.toRadians(2);
        int msX = centerX + (int)((radius - 20) * Math.cos(minusAngle));
        int msY = centerY - (int)((radius - 20) * Math.sin(minusAngle));
        g2.setColor(black);
        g2.drawString("\u2013", msX - 4, msY + 4);

        double plusAngle = endAngle - Math.toRadians(2);
        int psX = centerX + (int)((radius - 20) * Math.cos(plusAngle));
        int psY = centerY - (int)((radius - 20) * Math.sin(plusAngle));
        g2.setColor(redColor);
        g2.drawString("+", psX - 3, psY + 4);

        g2.setFont(new Font("Serif", Font.PLAIN, 10));
        for (int i = 0; i < dbLabels.length; i++) {
            double angle = startAngle - dbPos[i] * totalSweep;
            boolean red = dbPos[i] > 0.72;
            int tickInner = radius - 14;
            int tickOuter = radius - 2;
            int x1 = centerX + (int)(tickInner * Math.cos(angle));
            int y1 = centerY - (int)(tickInner * Math.sin(angle));
            int x2 = centerX + (int)(tickOuter * Math.cos(angle));
            int y2 = centerY - (int)(tickOuter * Math.sin(angle));
            g2.setStroke(new BasicStroke(red ? 1.5f : 1.2f));
            g2.setColor(red ? redColor : black);
            g2.drawLine(x1, y1, x2, y2);

            int lr = radius - 26;
            int lx = centerX + (int)(lr * Math.cos(angle));
            int ly = centerY - (int)(lr * Math.sin(angle));
            FontMetrics lfm = g2.getFontMetrics();
            g2.drawString(dbLabels[i], lx - lfm.stringWidth(dbLabels[i]) / 2, ly + 4);
        }

        // Minor ticks
        for (int i = 0; i <= 50; i++) {
            double pos = i / 50.0;
            double angle = startAngle - pos * totalSweep;
            boolean red = pos > 0.72;
            int tickInner = radius - 8;
            int tickOuter = radius - 2;
            int x1 = centerX + (int)(tickInner * Math.cos(angle));
            int y1 = centerY - (int)(tickInner * Math.sin(angle));
            int x2 = centerX + (int)(tickOuter * Math.cos(angle));
            int y2 = centerY - (int)(tickOuter * Math.sin(angle));
            g2.setStroke(new BasicStroke(0.6f));
            g2.setColor(red ? new Color(180, 25, 25, 140) : new Color(30, 30, 30, 140));
            g2.drawLine(x1, y1, x2, y2);
        }

        // Outer arcs
        double redStartPos = 0.72;
        double blackSweep = redStartPos * totalSweep;
        g2.setStroke(new BasicStroke(1.8f));
        g2.setColor(black);
        g2.draw(new Arc2D.Double(centerX - radius, centerY - radius,
                radius * 2, radius * 2,
                Math.toDegrees(startAngle - blackSweep),
                Math.toDegrees(blackSweep), Arc2D.OPEN));

        double redSweepAngle = (1.0 - redStartPos) * totalSweep;
        g2.setColor(new Color(200, 40, 40, 30));
        g2.fill(new Arc2D.Double(centerX - radius + 5, centerY - radius + 5,
                (radius - 5) * 2, (radius - 5) * 2,
                Math.toDegrees(endAngle), Math.toDegrees(redSweepAngle), Arc2D.PIE));
        g2.setStroke(new BasicStroke(2.5f));
        g2.setColor(redColor);
        g2.draw(new Arc2D.Double(centerX - radius, centerY - radius,
                radius * 2, radius * 2,
                Math.toDegrees(endAngle), Math.toDegrees(redSweepAngle), Arc2D.OPEN));

        // Percentage inner scale
        int pctRadius = radius - 35;
        String[] pctLabels = {"0", "20", "40", "60", "80", "100"};
        double[] pctPos = {0.0, 0.22, 0.43, 0.56, 0.65, 0.72};

        g2.setStroke(new BasicStroke(1.0f));
        g2.setColor(new Color(30, 30, 30, 180));
        double pctSweepAngle = 0.72 * totalSweep;
        g2.draw(new Arc2D.Double(centerX - pctRadius, centerY - pctRadius,
                pctRadius * 2, pctRadius * 2,
                Math.toDegrees(startAngle - pctSweepAngle),
                Math.toDegrees(pctSweepAngle), Arc2D.OPEN));

        g2.setFont(new Font("Serif", Font.PLAIN, 8));
        for (int i = 0; i < pctLabels.length; i++) {
            double angle = startAngle - pctPos[i] * totalSweep;
            int tickInner = pctRadius - 5;
            int tickOuter = pctRadius + 3;
            int x1 = centerX + (int)(tickInner * Math.cos(angle));
            int y1 = centerY - (int)(tickInner * Math.sin(angle));
            int x2 = centerX + (int)(tickOuter * Math.cos(angle));
            int y2 = centerY - (int)(tickOuter * Math.sin(angle));
            g2.setStroke(new BasicStroke(0.8f));
            g2.setColor(black);
            g2.drawLine(x1, y1, x2, y2);

            int lr = pctRadius - 13;
            int lx = centerX + (int)(lr * Math.cos(angle));
            int ly = centerY - (int)(lr * Math.sin(angle));
            FontMetrics pfm = g2.getFontMetrics();
            g2.drawString(pctLabels[i], lx - pfm.stringWidth(pctLabels[i]) / 2, ly + 3);
        }

        g2.setFont(new Font("Serif", Font.ITALIC, 8));
        g2.setColor(black);
        double pctEndAngle = startAngle - 0.75 * totalSweep;
        int pctLabelX = centerX + (int)((pctRadius - 13) * Math.cos(pctEndAngle));
        int pctLabelY = centerY - (int)((pctRadius - 13) * Math.sin(pctEndAngle));
        g2.drawString("%", pctLabelX - 2, pctLabelY + 3);

        // "VU" text
        g2.setFont(new Font("Serif", Font.BOLD | Font.ITALIC, 18));
        g2.setColor(black);
        FontMetrics vuFm = g2.getFontMetrics();
        g2.drawString("VU", centerX - vuFm.stringWidth("VU") / 2, centerY - 16);

        // (Channel label is drawn dynamically in drawAnalogMeter, not baked into the cache)

        // "PEAK" label
        g2.setFont(new Font("Serif", Font.PLAIN, 7));
        g2.setColor(redColor);
        g2.drawString("PEAK", mx + mw - 30, centerY - 8);

        g2.dispose();
        return img;
    }

    private void drawPhantomNeedle(Graphics2D g2, int cx, int cy, int radius,
                                   double startAngle, double totalSweep,
                                   double level, Color color) {
        double angle = startAngle - Math.max(0, Math.min(1, level)) * totalSweep;
        int len = radius - 4;
        int nx = cx + (int)(len * Math.cos(angle));
        int ny = cy - (int)(len * Math.sin(angle));

        int r = color.getRed(), gr = color.getGreen(), b = color.getBlue();

        // Wide soft glow (halo)
        g2.setColor(new Color(r, gr, b, 55));
        g2.setStroke(new BasicStroke(5.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.drawLine(cx, cy, nx, ny);
        // Tighter inner glow
        g2.setColor(new Color(r, gr, b, 110));
        g2.setStroke(new BasicStroke(3.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.drawLine(cx, cy, nx, ny);
        // Crisp core line (bright)
        g2.setColor(color);
        g2.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g2.drawLine(cx, cy, nx, ny);
        // Bright tip halo (soft)
        g2.setColor(new Color(r, gr, b, 140));
        g2.fillOval(nx - 4, ny - 4, 8, 8);
        // Hot white tip core
        g2.setColor(new Color(Math.min(255, r + 90),
                              Math.min(255, gr + 90),
                              Math.min(255, b + 90), 245));
        g2.fillOval(nx - 3, ny - 3, 6, 6);
    }

    private void drawPhantomLegend(Graphics2D g2, int x, int y, Color color, String label) {
        // Brighter swatch + opaque label for better contrast against the amber face
        int r = color.getRed(), gr = color.getGreen(), b = color.getBlue();
        g2.setColor(new Color(r, gr, b, 80));
        g2.fillRect(x - 1, y - 6, 8, 4);
        g2.setColor(new Color(r, gr, b, 255));
        g2.fillRect(x, y - 5, 6, 2);
        g2.setColor(new Color(r, gr, b, 255));
        g2.drawString(label, x + 10, y);
    }

    private void drawLedBar(Graphics2D g2, int x, int y, int totalW, int ledH,
                             double level, double peak) {
        int margin = 5;
        int barW = totalW - margin * 2;
        int ledWidth = (barW - (NUM_LEDS - 1) * 2) / NUM_LEDS;

        if (ledSprites == null || ledSpriteCacheW != ledWidth || ledSpriteCacheH != ledH) {
            ledSprites = buildLedSprites(ledWidth, ledH);
            ledSpriteCacheW = ledWidth;
            ledSpriteCacheH = ledH;
        }

        int spriteW = ledWidth * 5;
        int spriteH = ledH * 5;

        for (int i = 0; i < NUM_LEDS; i++) {
            double ledPos = (double) i / NUM_LEDS;
            int lx = x + margin + i * (ledWidth + 2);

            int colorIdx;
            Color offColor;
            if (ledPos < 0.6)      { colorIdx = 0; offColor = COLOR_LED_OFF_GREEN; }
            else if (ledPos < 0.8) { colorIdx = 1; offColor = COLOR_LED_OFF_YELLOW; }
            else                   { colorIdx = 2; offColor = COLOR_LED_OFF_RED; }

            boolean isLit = ledPos < level;
            boolean isPeak = Math.abs(ledPos - peak) < (1.0 / NUM_LEDS) && peak > 0.02;

            if (isLit || isPeak) {
                // Blit precomputed lit-LED sprite (body + all glow layers)
                // Sprite is stored at 2x internal resolution; draw at logical size
                int cx = lx + ledWidth / 2;
                int cy = y + ledH / 2;
                g2.drawImage(ledSprites[colorIdx], cx - spriteW / 2, cy - spriteH / 2,
                             spriteW, spriteH, null);
            } else {
                g2.setColor(offColor);
                g2.fillRoundRect(lx, y, ledWidth, ledH, 3, 3);
            }
        }
    }

    // Builds three lit-LED sprites (green/yellow/red) containing the body,
    // inner ring, hot core, specular pinpoint, plus the 3-stage glow/bloom.
    // Each sprite is (ledW*5, ledH*5) so the outermost bloom is fully captured.
    private BufferedImage[] buildLedSprites(int ledW, int ledH) {
        Color[] lit = {
            new Color(60, 255, 80),   // green
            new Color(255, 240, 40),  // yellow
            new Color(255, 50, 40)    // red
        };
        int sw = ledW * 5;
        int sh = ledH * 5;
        BufferedImage[] sprites = new BufferedImage[3];
        for (int k = 0; k < 3; k++) {
            // 2x internal resolution for HiDPI crispness
            BufferedImage img = new BufferedImage(sw * CACHE_SCALE, sh * CACHE_SCALE,
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.scale(CACHE_SCALE, CACHE_SCALE);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

            Color c = lit[k];
            int cr = c.getRed(), cg = c.getGreen(), cb = c.getBlue();
            int cx = sw / 2;
            int cy = sh / 2;
            int bx = cx - ledW / 2; // LED body top-left
            int by = cy - ledH / 2;

            // Super-wide bloom
            g.setPaint(new RadialGradientPaint(
                    cx, cy, ledW * 3.5f,
                    new float[]{0.0f, 0.35f, 0.7f, 1.0f},
                    new Color[]{
                            new Color(cr, cg, cb, 110),
                            new Color(cr, cg, cb, 55),
                            new Color(cr, cg, cb, 20),
                            new Color(cr, cg, cb, 0)
                    }));
            g.fillRect(0, 0, sw, sh);

            // Outer glow
            g.setPaint(new RadialGradientPaint(
                    cx, cy, ledW * 2.2f,
                    new float[]{0.0f, 0.4f, 1.0f},
                    new Color[]{
                            new Color(cr, cg, cb, 180),
                            new Color(cr, cg, cb, 70),
                            new Color(cr, cg, cb, 0)
                    }));
            g.fillRect(0, 0, sw, sh);

            // Mid glow
            g.setPaint(new RadialGradientPaint(
                    cx, cy, ledW * 1.3f,
                    new float[]{0.0f, 0.5f, 1.0f},
                    new Color[]{
                            new Color(cr, cg, cb, 230),
                            new Color(cr, cg, cb, 110),
                            new Color(cr, cg, cb, 0)
                    }));
            g.fillRect(0, 0, sw, sh);

            // LED body
            g.setColor(c);
            g.fillRoundRect(bx, by, ledW, ledH, 3, 3);

            // Inner bright ring
            g.setColor(new Color(
                    Math.min(255, cr + 100),
                    Math.min(255, cg + 100),
                    Math.min(255, cb + 100), 200));
            int ix = bx + Math.max(1, ledW / 5);
            int iy = by + Math.max(1, ledH / 5);
            g.fillRoundRect(ix, iy,
                    ledW - Math.max(2, ledW * 2 / 5),
                    ledH - Math.max(2, ledH * 2 / 5), 2, 2);

            // Hot white core
            g.setColor(new Color(255, 255, 255, 220));
            int hx = bx + ledW / 3;
            int hy = by + ledH / 3;
            int hw = Math.max(2, ledW / 3);
            int hh = Math.max(2, ledH / 3);
            g.fillRoundRect(hx, hy, hw, hh, 2, 2);

            // Specular pinpoint
            g.setColor(Color.WHITE);
            g.fillOval(cx - 1, cy - 1, 2, 2);

            g.dispose();
            sprites[k] = img;
        }
        return sprites;
    }

    private void drawPhaseCorrelation(Graphics2D g2, int x, int y, int totalW, int barH, double correlation) {
        int barW = totalW - 52;
        int barX = x;
        int barY = y + 14;

        // Centered title above bar
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        g2.setColor(new Color(0, 180, 220, 180));
        String phaseTitle = "PHASE CORRELATION";
        FontMetrics tfm = g2.getFontMetrics();
        g2.drawString(phaseTitle, barX + (barW - tfm.stringWidth(phaseTitle)) / 2, y + 9);

        // Bar background
        g2.setColor(new Color(20, 20, 30));
        g2.fillRoundRect(barX, barY, barW, barH, 4, 4);
        g2.setColor(new Color(50, 50, 60));
        g2.setStroke(new BasicStroke(0.8f));
        g2.drawRoundRect(barX, barY, barW, barH, 4, 4);

        // Center line (0)
        int centerX = barX + barW / 2;
        g2.setColor(new Color(80, 80, 100));
        g2.drawLine(centerX, barY + 1, centerX, barY + barH - 1);

        // Quarter marks
        int q1 = barX + barW / 4;
        int q3 = barX + 3 * barW / 4;
        g2.setColor(new Color(50, 50, 65));
        g2.drawLine(q1, barY + 2, q1, barY + barH - 2);
        g2.drawLine(q3, barY + 2, q3, barY + barH - 2);

        // Scale labels: -1, 0, +1
        g2.setFont(new Font("Monospaced", Font.PLAIN, 9));
        g2.setColor(new Color(120, 120, 140));
        g2.drawString("-1", barX + 2, barY + barH + 10);
        g2.drawString("0", centerX - 3, barY + barH + 10);
        g2.drawString("+1", barX + barW - 14, barY + barH + 10);

        // Indicator position: correlation -1..+1 maps to barX..barX+barW
        double normPos = (correlation + 1.0) / 2.0;
        int indicatorX = barX + (int)(normPos * barW);

        // Filled bar from center to indicator
        int fillStart = Math.min(centerX, indicatorX);
        int fillEnd = Math.max(centerX, indicatorX);

        // Color based on correlation value
        Color fillColor;
        if (correlation > 0.5) {
            fillColor = new Color(0, 200, 80, 140);
        } else if (correlation > 0.0) {
            int g = (int)(200 * correlation / 0.5);
            fillColor = new Color(200, 200 - g / 2, 0, 140);
        } else {
            int r = (int)(200 * Math.min(1.0, -correlation / 0.5));
            fillColor = new Color(Math.min(255, 100 + r), 40, 40, 140);
        }
        g2.setColor(fillColor);
        g2.fillRect(fillStart, barY + 2, fillEnd - fillStart, barH - 3);

        // Bright indicator line
        Color indColor;
        if (correlation > 0.3) indColor = new Color(0, 255, 120);
        else if (correlation > -0.3) indColor = new Color(255, 255, 0);
        else indColor = new Color(255, 50, 50);

        g2.setColor(new Color(indColor.getRed(), indColor.getGreen(), indColor.getBlue(), 40));
        g2.fillRect(indicatorX - 4, barY, 9, barH);
        g2.setColor(indColor);
        g2.setStroke(new BasicStroke(2.0f));
        g2.drawLine(indicatorX, barY + 1, indicatorX, barY + barH - 1);

        // Numeric readout
        g2.setFont(new Font("Monospaced", Font.BOLD, 10));
        g2.setColor(indColor);
        String corrText = String.format("%+.2f", correlation);
        g2.drawString(corrText, barX + barW + 6, barY + barH - 1);
    }

    private void drawCrestFactor(Graphics2D g2, int x, int y, int totalW, int barH, double crestDb) {
        int barW = totalW - 52;
        int barX = x;
        int barY = y + 14;
        double maxCrest = 25.0;

        // --- CREST FACTOR subtitle ---
        g2.setFont(new Font("SansSerif", Font.PLAIN, 8));
        g2.setColor(new Color(0, 140, 180, 150));
        String sub = "CREST FACTOR";
        FontMetrics sfm = g2.getFontMetrics();
        g2.drawString(sub, barX + (barW - sfm.stringWidth(sub)) / 2, y - 3);

        // --- Hysteretic zone detection (prevents LED flicker at boundaries) ---
        double[] bounds = {6.0, 10.0, 14.0, 18.0};
        final double HYST = 0.8;
        int zone = currentCrestZone;
        while (zone < 4 && crestDb > bounds[zone] + HYST) zone++;
        while (zone > 0 && crestDb < bounds[zone - 1] - HYST) zone--;
        currentCrestZone = zone;

        // --- Static 5-zone LED indicator strip ---
        String[] zoneLabels = {"SUSTAIN", "DENSE", "BALANCED", "DYNAMIC", "TRANSIENT"};
        Color[] zoneColors = {
            new Color(255, 80, 80),
            new Color(255, 180, 60),
            new Color(255, 230, 80),
            new Color(120, 255, 120),
            new Color(0, 255, 180)
        };
        Color dimDot = new Color(35, 35, 45);
        Color dimLabel = new Color(95, 95, 110);

        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        FontMetrics lfm = g2.getFontMetrics();

        int dotSize = 6;
        int dotGap = 4;
        int groupGap = 8;
        int totalGroupsW = 0;
        int[] labelW = new int[5];
        for (int i = 0; i < 5; i++) {
            labelW[i] = lfm.stringWidth(zoneLabels[i]);
            totalGroupsW += dotSize + dotGap + labelW[i];
        }
        totalGroupsW += groupGap * 4;

        int cursor = barX + (barW - totalGroupsW) / 2;
        int dotY = y + 3;
        int textBaseline = y + 9;

        for (int i = 0; i < 5; i++) {
            boolean active = (i == zone);
            Color c = active ? zoneColors[i] : dimDot;

            if (active) {
                // Outer glow
                for (int gl = 3; gl >= 1; gl--) {
                    g2.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 20 * gl));
                    g2.fillOval(cursor - gl, dotY - gl, dotSize + gl * 2, dotSize + gl * 2);
                }
            }
            g2.setColor(c);
            g2.fillOval(cursor, dotY, dotSize, dotSize);
            if (active) {
                // Hot core highlight
                g2.setColor(new Color(
                    Math.min(255, c.getRed() + 100),
                    Math.min(255, c.getGreen() + 100),
                    Math.min(255, c.getBlue() + 100), 180));
                g2.fillOval(cursor + 1, dotY + 1, 2, 2);
            }

            g2.setColor(active ? zoneColors[i] : dimLabel);
            g2.drawString(zoneLabels[i], cursor + dotSize + dotGap, textBaseline);

            cursor += dotSize + dotGap + labelW[i] + groupGap;
        }

        // Bar background
        g2.setColor(new Color(20, 20, 30));
        g2.fillRoundRect(barX, barY, barW, barH, 4, 4);
        g2.setColor(new Color(50, 50, 60));
        g2.setStroke(new BasicStroke(0.8f));
        g2.drawRoundRect(barX, barY, barW, barH, 4, 4);

        // Reference marks at 3, 6, 12, 20 dB
        double[] marks = {3, 6, 12, 20};
        for (double m : marks) {
            int mx2 = barX + (int)(m / maxCrest * barW);
            g2.setColor(new Color(50, 50, 65));
            g2.drawLine(mx2, barY + 2, mx2, barY + barH - 2);
        }

        // Scale labels
        g2.setFont(new Font("Monospaced", Font.PLAIN, 9));
        g2.setColor(new Color(120, 120, 140));
        g2.drawString("0", barX + 2, barY + barH + 10);
        g2.drawString("6", barX + (int)(6.0 / maxCrest * barW) - 3, barY + barH + 10);
        g2.drawString("12", barX + (int)(12.0 / maxCrest * barW) - 6, barY + barH + 10);
        g2.drawString("20", barX + (int)(20.0 / maxCrest * barW) - 6, barY + barH + 10);
        g2.drawString("dB", barX + barW - 12, barY + barH + 10);

        // Filled bar from left to indicator
        double normPos = Math.min(1.0, crestDb / maxCrest);
        int indicatorX = barX + (int)(normPos * barW);

        // Color based on crest factor value
        Color fillColor;
        if (crestDb >= 14) {
            fillColor = new Color(0, 200, 80, 140);
        } else if (crestDb >= 6) {
            int blend = (int)(255 * (crestDb - 6) / 8);
            fillColor = new Color(200 - blend * 200 / 255, 150 + blend * 50 / 255, 0, 140);
        } else {
            fillColor = new Color(220, 50, 30, 140);
        }
        g2.setColor(fillColor);
        g2.fillRect(barX + 2, barY + 2, indicatorX - barX - 2, barH - 3);

        // Bright indicator line
        Color indColor;
        if (crestDb >= 14) indColor = new Color(0, 255, 120);
        else if (crestDb >= 6) indColor = new Color(255, 255, 0);
        else indColor = new Color(255, 50, 50);

        g2.setColor(new Color(indColor.getRed(), indColor.getGreen(), indColor.getBlue(), 40));
        g2.fillRect(indicatorX - 4, barY, 9, barH);
        g2.setColor(indColor);
        g2.setStroke(new BasicStroke(2.0f));
        g2.drawLine(indicatorX, barY + 1, indicatorX, barY + barH - 1);

        // Numeric readout
        g2.setFont(new Font("Monospaced", Font.BOLD, 10));
        g2.setColor(indColor);
        String crestText = String.format("%.1f dB", crestDb);
        g2.drawString(crestText, barX + barW + 6, barY + barH - 1);
    }

    private void drawLufsReadouts(Graphics2D g2, int x, int y, int totalW) {
        String[] labels = {"MOMENTARY", "SHORT-TERM", "INTEGRATED"};
        double[] values = {lufsMomentary, lufsShortTerm, lufsIntegrated};

        int colW = totalW / 3;

        for (int i = 0; i < 3; i++) {
            int cx = x + i * colW + colW / 2;

            // Label
            g2.setFont(new Font("SansSerif", Font.BOLD, 9));
            g2.setColor(new Color(0, 180, 220, 180));
            FontMetrics lfm = g2.getFontMetrics();
            g2.drawString(labels[i], cx - lfm.stringWidth(labels[i]) / 2, y);

            // Value
            String val;
            double v = values[i];
            if (!Double.isFinite(v) || v <= -70.0) {
                val = "-\u221E LUFS";
            } else {
                val = String.format("%.1f LUFS", v);
            }
            g2.setFont(new Font("Monospaced", Font.BOLD, 13));
            FontMetrics vfm = g2.getFontMetrics();
            int vx = cx - vfm.stringWidth(val) / 2;
            int vy = y + 16;
            g2.setColor(new Color(0, 255, 200, 35));
            g2.drawString(val, vx - 1, vy);
            g2.drawString(val, vx + 1, vy);
            g2.setColor(new Color(0, 255, 200));
            g2.drawString(val, vx, vy);
        }
    }

    private void drawClipReadout(Graphics2D g2, int x, int y, int size, boolean clipping) {
        if (clipping) {
            // Outer glow
            for (int gl = 3; gl >= 1; gl--) {
                g2.setColor(new Color(255, 0, 0, 18 * gl));
                g2.fillOval(x - gl * 2, y - gl * 2, size + gl * 4, size + gl * 4);
            }
            // Bright red LED
            g2.setColor(new Color(255, 40, 40));
            g2.fillOval(x, y, size, size);
            // Hot center
            g2.setColor(new Color(255, 200, 200));
            g2.fillOval(x + 2, y + 1, size / 2, size / 2);
        } else {
            // Dim off-state dot
            g2.setColor(new Color(40, 20, 20));
            g2.fillOval(x, y, size, size);
            g2.setColor(new Color(70, 30, 30));
            g2.drawOval(x, y, size, size);
        }
        // "CLIP" label to the left of the dot
        g2.setFont(new Font("SansSerif", Font.BOLD, 9));
        g2.setColor(clipping ? new Color(255, 60, 60) : new Color(80, 50, 50));
        g2.drawString("CLIP", x - 28, y + size - 1);
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("Stereo VU Meter");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setResizable(false);

            VUMeter meter = new VUMeter();
            frame.add(meter);
            frame.pack();
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);

            meter.start();
        });
    }
}
