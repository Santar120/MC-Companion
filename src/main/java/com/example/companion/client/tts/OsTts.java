package com.example.companion.client.tts;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-side text-to-speech using the operating system's built-in speech engine. No downloads or
 * native libs needed — it uses whatever voice the OS provides (macOS: {@code say}, Windows: SAPI
 * via PowerShell, Linux: espeak-ng/espeak/spd-say).
 *
 * <p>Java's built-in audio API doesn't expose TTS directly, so we invoke the OS command-line tool
 * via a background process. This is the simplest cross-platform approach with zero dependencies.</p>
 */
@OnlyIn(Dist.CLIENT)
public final class OsTts {
    private static final Logger LOGGER = LoggerFactory.getLogger(OsTts.class);

    /** Whether TTS is currently speaking (to avoid overlapping speech). */
    private static volatile boolean speaking = false;

    private OsTts() {}

    /**
     * Speaks the given text aloud using the OS text-to-speech engine. Runs on a background thread
     * so it doesn't block the render thread.
     */
    public static void speak(final String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (!Boolean.TRUE.equals(com.example.companion.CompanionConfig.TTS_ENABLED.get())) {
            return;
        }
        speaking = true;
        final Thread thread = new Thread(() -> {
            try {
                speakBlocking(text);
            } finally {
                speaking = false;
            }
        }, "Companion-TTS");
        thread.setDaemon(true);
        thread.start();
    }

    /** Whether TTS is currently speaking. */
    public static boolean isSpeaking() {
        return speaking;
    }

    /**
     * Speaks the text using the OS command-line TTS tool. This is a blocking call (waits for the
     * speech to finish). Runs on a background thread.
     */
    private static void speakBlocking(final String text) {
        final String os = System.getProperty("os.name").toLowerCase();
        try {
            final ProcessBuilder pb;
            if (os.contains("mac") || os.contains("darwin")) {
                // macOS: use the 'say' command (built-in, supports many voices).
                pb = new ProcessBuilder("say", text);
            } else if (os.contains("win")) {
                // Windows: use PowerShell with SAPI (built-in).
                final String ps = "Add-Type -AssemblyName System.speech; "
                    + "$s = New-Object System.Speech.Synthesis.SpeechSynthesizer; "
                    + "$s.Speak('" + escapePowerShell(text) + "')";
                pb = new ProcessBuilder("powershell", "-NoProfile", "-Command", ps);
            } else {
                // Linux: try espeak-ng, then espeak, then spd-say.
                pb = pickLinuxTts(text);
                if (pb == null) {
                    LOGGER.debug("TTS: no Linux TTS tool found (espeak-ng/espeak/spd-say)");
                    return;
                }
            }
            pb.redirectErrorStream(true);
            final Process process = pb.start();
            // Wait for the process to finish (the speech completes when the process exits).
            final int exitCode = process.waitFor();
            if (exitCode != 0) {
                LOGGER.debug("TTS: process exited with code {}", exitCode);
            }
        } catch (final Exception e) {
            LOGGER.debug("TTS: failed to speak: {}", e.getMessage());
        }
    }

    /** Picks the first available Linux TTS tool, or null if none are found. */
    private static ProcessBuilder pickLinuxTts(final String text) {
        if (isCommandAvailable("espeak-ng")) {
            return new ProcessBuilder("espeak-ng", text);
        }
        if (isCommandAvailable("espeak")) {
            return new ProcessBuilder("espeak", text);
        }
        if (isCommandAvailable("spd-say")) {
            return new ProcessBuilder("spd-say", text);
        }
        return null;
    }

    /** Checks whether a command is available on the PATH (best-effort). */
    private static boolean isCommandAvailable(final String command) {
        try {
            final ProcessBuilder pb = new ProcessBuilder("which", command);
            pb.redirectErrorStream(true);
            final Process process = pb.start();
            return process.waitFor() == 0;
        } catch (final Exception e) {
            return false;
        }
    }

    /** Escapes a string for safe inclusion in a PowerShell single-quoted string. */
    private static String escapePowerShell(final String text) {
        // In PowerShell single-quoted strings, only the single quote itself needs escaping (doubled).
        return text.replace("'", "''");
    }
}