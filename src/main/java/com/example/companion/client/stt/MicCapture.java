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

    /** Recent mic activity level (0..1), used by the on-screen listening indicator. */
    private static volatile float level = 0.0f;
    /** Running noise floor (quietest recent RMS), used to subtract ambient noise from the level. */
    private static volatile double noiseFloor = 0.0;
    /** Last logged level, used to throttle the debug logging. */
    private static float lastLoggedLevel = -1.0f;

    /**
     * How long (ms) the mic has been capturing with NO audible activity. If this stays high while
     * the user is holding the push-to-talk key, it almost always means macOS denied mic permission
     * (CoreAudio feeds silence instead of an error). Used to show a friendly on-screen notice.
     */
    private static volatile long silentSinceMs = 0L;

    /**
     * Whether ANY audible audio has been detected during the current capture. Once true, the
     * "no mic audio" notice should never appear again for this capture (the mic is clearly working,
     * even if the user pauses between words).
     */
    private static volatile boolean anyAudioDetected = false;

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
            level = 0.0f;
            noiseFloor = 0.0;
            lastLoggedLevel = -1.0f;
            silentSinceMs = System.currentTimeMillis();
            anyAudioDetected = false;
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
                        final float chunkLevel = computeLevel(chunk, read);
                        level = chunkLevel;
                        // Reset the silence timer whenever we hear actual audio, and mark that audio
                        // has been detected at least once (so the "no mic" notice never reappears).
                        if (chunkLevel > 0.02f) {
                            silentSinceMs = System.currentTimeMillis();
                            anyAudioDetected = true;
                        }
                        // Feed the chunk to the live recognizer for on-screen partial transcription.
                        final byte[] copy = new byte[read];
                        System.arraycopy(chunk, 0, copy, 0, read);
                        VoskRuntime.feedLive(copy);
                    }
                }
                level = 0.0f;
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

    /** The recent mic activity level (0..1), for the on-screen listening indicator. */
    public static float getLevel() {
        return capturing ? level : 0.0f;
    }

    /**
     * How long (ms) the mic has been capturing with no audible activity. A high value while the
     * push-to-talk key is held almost always means the OS denied mic permission (silence instead of
     * an error). Returns 0 when not capturing.
     */
    public static long getSilentDurationMs() {
        return capturing ? System.currentTimeMillis() - silentSinceMs : 0L;
    }

    /**
     * Whether any audible audio has been detected during the current capture. Once true, the
     * "no mic audio" notice should not appear (the mic is working, even during pauses between words).
     */
    public static boolean isAnyAudioDetected() {
        return anyAudioDetected;
    }

    /**
     * Computes a 0..1 activity level from a PCM chunk (RMS of 16-bit samples). Uses a slowly-
     * adapting noise floor so a quiet room reads ~0 and speech clearly lights the bar. The floor
     * tracks the *minimum* recent RMS (so it settles to the quietest ambient level) and rises
     * slowly if the room gets louder, so it never gets stuck below the current sound.
     */
    private static float computeLevel(final byte[] chunk, final int length) {
        double sumSquares = 0.0;
        final int samples = length / 2;
        for (int i = 0; i < samples; i++) {
            final int lo = chunk[i * 2] & 0xFF;
            final int hi = chunk[i * 2 + 1];
            final double sample = (hi << 8) | lo; // signed 16-bit
            sumSquares += sample * sample;
        }
        if (samples == 0) {
            return 0.0f;
        }
        final double rms = Math.sqrt(sumSquares / samples);
        // Adapt the noise floor: snap down to a new quiet level quickly, rise slowly otherwise.
        if (rms < noiseFloor) {
            noiseFloor = rms; // got quieter — snap the floor down
        } else {
            noiseFloor = noiseFloor + (rms - noiseFloor) * 0.02; // got louder — rise slowly
        }
        // Scale relative to the noise floor. Speech is typically several times louder than the
        // floor; use a generous range so even moderate speech lights the bar clearly.
        final double effective = rms - noiseFloor;
        final float normalized = (float) (effective / 4000.0);
        final float result = Math.max(0.0f, Math.min(1.0f, normalized));
        level = result;
        // Throttled logging: only log when the level changes meaningfully (avoids spam).
        if (Math.abs(result - lastLoggedLevel) > 0.1f) {
            lastLoggedLevel = result;
            LOGGER.info("STT: mic level rms={} floor={} -> {}", (int) rms, (int) noiseFloor, String.format("%.2f", result));
        }
        return result;
    }
}