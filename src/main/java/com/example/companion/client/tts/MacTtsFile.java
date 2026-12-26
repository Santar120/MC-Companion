package com.example.companion.client.tts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Generates speech-to-audio-file on macOS using the built-in {@code say} command, then converts the
 * result to a plain 16-bit PCM WAV that can be fed to OpenAL for positional (3D) playback.
 *
 * <p>Pipeline: {@code say -o speech.caf "text"} produces a Core Audio Format file; {@code afconvert}
 * (built into macOS) converts it to a 16-bit mono PCM WAV. The WAV bytes are then loaded into an
 * OpenAL buffer and played as a positional sound source at the companion's location, so the volume
 * and left/right panning react to where the player is relative to the companion.</p>
 *
 * <p>This is macOS-only for now (the {@code say} + {@code afconvert} tools are macOS built-ins).
 * Windows/Linux would need their own generation path.</p>
 */
final class MacTtsFile {
    private static final Logger LOGGER = LoggerFactory.getLogger(MacTtsFile.class);

    private MacTtsFile() {}

    /**
     * Generates speech audio for the given text and returns the raw 16-bit mono PCM samples (little-
     * endian) plus the sample rate. Returns null on failure. The caller feeds these to OpenAL.
     *
     * @param text  the text to speak
     * @param voice the OS voice to use (may be null/blank for the system default)
     * @return the PCM samples + sample rate, or null if generation failed
     */
    static PcmAudio generate(final String text, final String voice) {
        try {
            final Path tmpDir = Files.createTempDirectory("companion-tts");
            final Path caf = tmpDir.resolve("speech.caf");
            final Path wav = tmpDir.resolve("speech.wav");

            // 1. Generate the speech as a CAF file using 'say'.
            final java.util.List<String> sayCmd = new java.util.ArrayList<>();
            sayCmd.add("say");
            if (voice != null && !voice.isBlank()) {
                sayCmd.add("-v");
                sayCmd.add(voice.trim());
            }
            sayCmd.add("-o");
            sayCmd.add(caf.toFile().getAbsolutePath());
            sayCmd.add(text);
            runQuiet(sayCmd);
            if (!Files.exists(caf)) {
                LOGGER.debug("TTS: 'say' did not produce an output file");
                return null;
            }

            // 2. Convert CAF -> 16-bit mono PCM WAV using afconvert (built into macOS).
            final java.util.List<String> convCmd = java.util.List.of(
                "afconvert", "-f", "WAVE", "-d", "LEI16",
                caf.toFile().getAbsolutePath(), wav.toFile().getAbsolutePath());
            runQuiet(convCmd);
            if (!Files.exists(wav)) {
                LOGGER.debug("TTS: 'afconvert' did not produce a WAV file");
                return null;
            }

            // 3. Read the WAV, strip the header, and return the raw PCM + sample rate.
            final byte[] wavBytes = Files.readAllBytes(wav);
            final WavData wavData = parseWav(wavBytes);
            if (wavData == null) {
                LOGGER.debug("TTS: could not parse the generated WAV");
                return null;
            }

            // Clean up temp files.
            try {
                Files.deleteIfExists(caf);
                Files.deleteIfExists(wav);
                Files.deleteIfExists(tmpDir);
            } catch (final IOException ignored) {
            }

            return new PcmAudio(wavData.pcm, wavData.sampleRate);
        } catch (final Exception e) {
            LOGGER.debug("TTS: failed to generate speech file: {}", e.getMessage());
            return null;
        }
    }

    /** Runs a command, ignoring its output (we only care that it produces a file). */
    private static void runQuiet(final java.util.List<String> cmd) throws IOException, InterruptedException {
        final ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        final Process p = pb.start();
        p.waitFor();
    }

    /** Parsed WAV: raw PCM samples + sample rate. */
    record PcmAudio(byte[] pcm, int sampleRate) {}

    /**
     * Minimal WAV parser: finds the PCM data chunk and the sample rate from the fmt chunk. Supports
     * the 16-bit mono PCM WAV that afconvert produces. Returns null if it can't parse.
     */
    private static WavData parseWav(final byte[] wav) {
        // WAV header: "RIFF"...."WAVE" then chunks. We scan for "fmt " and "data" chunks.
        if (wav.length < 44) {
            return null;
        }
        int sampleRate = 22050;
        int i = 12; // skip "RIFF" + size + "WAVE"
        byte[] pcmData = null;
        while (i + 8 <= wav.length) {
            final String chunkId = new String(wav, i, 4, java.nio.charset.StandardCharsets.US_ASCII);
            final int chunkSize = (wav[i + 4] & 0xFF) | ((wav[i + 5] & 0xFF) << 8)
                | ((wav[i + 6] & 0xFF) << 16) | ((wav[i + 7] & 0xFF) << 24);
            final int dataStart = i + 8;
            if ("fmt ".equals(chunkId) && chunkSize >= 16) {
                // WAV fmt chunk layout: [0-1]audioFormat [2-3]channels [4-7]sampleRate [8-11]byteRate.
                // The SAMPLE RATE is at offset 4 (NOT 8 — offset 8 is the byte rate, which is 2x the
                // sample rate for 16-bit mono; reading it made the voice play 2x fast/squeaky).
                sampleRate = (wav[dataStart + 4] & 0xFF) | ((wav[dataStart + 5] & 0xFF) << 8)
                    | ((wav[dataStart + 6] & 0xFF) << 16) | ((wav[dataStart + 7] & 0xFF) << 24);
            } else if ("data".equals(chunkId)) {
                final int len = Math.min(chunkSize, wav.length - dataStart);
                pcmData = new byte[len];
                System.arraycopy(wav, dataStart, pcmData, 0, len);
            }
            // Chunks are word-aligned (pad to even size).
            i = dataStart + chunkSize + (chunkSize % 2);
        }
        if (pcmData == null) {
            return null;
        }
        return new WavData(pcmData, sampleRate);
    }

    /** Internal: parsed WAV data. */
    private static final class WavData {
        final byte[] pcm;
        final int sampleRate;

        WavData(final byte[] pcm, final int sampleRate) {
            this.pcm = pcm;
            this.sampleRate = sampleRate;
        }
    }
}