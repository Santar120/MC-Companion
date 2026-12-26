package com.example.companion.client.stt;

import java.util.ArrayList;
import java.util.List;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.TargetDataLine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Captures microphone audio (16kHz mono 16-bit PCM, the format Vosk expects) while the
 * push-to-talk key is held. Call {@link #start()} when the key is pressed and {@link #stopAndTranscribe()}
 * when released; the latter returns the captured audio buffered for transcription.
 *
 * <p>Runs the capture on a daemon thread so it doesn't block the render thread.</p>
 */
public final class MicCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger(MicCapture.class);

    /** Vosk expects 16kHz, 16-bit, mono, little-endian PCM. */
    private static final int SAMPLE_RATE = 16000;
    private static final int SAMPLE_SIZE_BITS = 16;
    private static final int CHANNELS = 1;
    private static final int BUFFER_CHUNK = 4096;

    private static TargetDataLine line;
    private static Thread captureThread;
    private static volatile boolean capturing = false;
    private static final List<Byte> buffer = new ArrayList<>();

    private MicCapture() {}

    /** Starts capturing mic audio into a buffer. Call when the push-to-talk key is pressed. */
    public static synchronized void start() {
        if (capturing) {
            return;
        }
        try {
            final AudioFormat format = new AudioFormat(SAMPLE_RATE, SAMPLE_SIZE_BITS, CHANNELS,
                true, false); // signed, little-endian
            final javax.sound.sampled.DataLine.Info info =
                new javax.sound.sampled.DataLine.Info(TargetDataLine.class, format);
            if (!AudioSystem.isLineSupported(info)) {
                LOGGER.warn("STT: microphone line not supported");
                return;
            }
            line = (TargetDataLine) AudioSystem.getLine(info);
            line.open(format);
            line.start();

            buffer.clear();
            capturing = true;
            captureThread = new Thread(() -> {
                final byte[] chunk = new byte[BUFFER_CHUNK];
                while (capturing) {
                    final int read = line.read(chunk, 0, chunk.length);
                    if (read > 0) {
                        synchronized (buffer) {
                            for (int i = 0; i < read; i++) {
                                buffer.add(chunk[i]);
                            }
                        }
                    }
                }
            }, "Companion-STT-Capture");
            captureThread.setDaemon(true);
            captureThread.start();
            LOGGER.debug("STT: mic capture started");
        } catch (final Exception e) {
            LOGGER.error("STT: failed to start mic capture", e);
            capturing = false;
        }
    }

    /**
     * Stops capturing and returns the buffered audio as a byte array (for transcription). Call when
     * the push-to-talk key is released.
     */
    public static synchronized byte[] stopAndCapture() {
        capturing = false;
        if (captureThread != null) {
            try {
                captureThread.join(500); // Wait briefly for the capture thread to finish.
            } catch (final InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            captureThread = null;
        }
        if (line != null) {
            line.stop();
            line.close();
            line = null;
        }
        final byte[] audio;
        synchronized (buffer) {
            audio = new byte[buffer.size()];
            for (int i = 0; i < buffer.size(); i++) {
                audio[i] = buffer.get(i);
            }
            buffer.clear();
        }
        LOGGER.debug("STT: mic capture stopped, {} bytes captured", audio.length);
        return audio;
    }

    /** Whether mic capture is currently running. */
    public static boolean isCapturing() {
        return capturing;
    }
}