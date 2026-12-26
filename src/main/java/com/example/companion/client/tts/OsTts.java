package com.example.companion.client.tts;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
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
 *
 * <p><b>Spatial audio:</b> When enabled, the TTS is spatialized based on the companion's position
 * relative to the player: closer = louder/faster, farther = quieter/slower, and left/right position
 * shifts the stereo balance. This gives a directional effect without needing full 3D audio
 * (OpenAL).</p>
 */
@OnlyIn(Dist.CLIENT)
public final class OsTts {
    private static final Logger LOGGER = LoggerFactory.getLogger(OsTts.class);

    /** Whether TTS is currently speaking (to avoid overlapping speech). */
    private static volatile boolean speaking = false;

    /** Maximum distance (blocks) at which TTS becomes inaudible. */
    private static final double MAX_TTS_DISTANCE = 32.0;

    /**
     * The speech queue: messages are enqueued and played <b>one at a time, in order</b>, so two
     * messages never overlap. A single worker thread drains this queue (see {@link #enqueue}).
     */
    private static final java.util.concurrent.LinkedBlockingQueue<SpeechRequest> QUEUE =
        new java.util.concurrent.LinkedBlockingQueue<>();
    /** The single worker thread that drains the queue (started lazily on first enqueue). */
    private static volatile Thread workerThread;
    /** Guard so only one worker is ever started. */
    private static final Object WORKER_LOCK = new Object();

    /** One queued speech request: what to say, where to position it, and the bubble callback. */
    private static final class SpeechRequest {
        final String text;
        final java.util.UUID companionId;
        final Runnable onPlaybackStart;

        SpeechRequest(final String text, final java.util.UUID companionId, final Runnable onPlaybackStart) {
            this.text = text;
            this.companionId = companionId;
            this.onPlaybackStart = onPlaybackStart;
        }
    }

    private OsTts() {}

    /**
     * Speaks the given text aloud using the OS text-to-speech engine. Runs on a background thread
     * so it doesn't block the render thread.
     */
    public static void speak(final String text) {
        speak(text, null);
    }

    /**
     * Whether TTS is enabled and would actually speak this message (so the caller can decide whether
     * to defer the speech bubble until the audio starts, keeping bubble + voice in sync).
     */
    public static boolean willSpeak(final String text, final java.util.UUID companionId) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(com.example.companion.CompanionConfig.TTS_ENABLED.get());
    }

    public static void speak(final String text, final java.util.UUID companionId) {
        speak(text, companionId, null);
    }

    /**
     * Speaks the text, optionally positionally at the given companion entity (so the volume/panning
     * react to the player's position relative to the companion). Positional playback requires macOS
     * (the PCM is generated via {@code say} + {@code afconvert}) and spatial audio being enabled;
     * otherwise it falls back to plain OS playback.
     *
     * @param text            the text to speak
     * @param companionId     the companion's entity UUID for positional playback, or null for plain playback
     * @param onPlaybackStart a callback invoked (render thread) right when audio playback begins — used
     *                        to show the speech bubble at the same moment the voice starts, so they're in sync
     */
    public static void speak(final String text, final java.util.UUID companionId,
                             final Runnable onPlaybackStart) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (!Boolean.TRUE.equals(com.example.companion.CompanionConfig.TTS_ENABLED.get())) {
            // TTS off — fire the callback immediately so the bubble still shows.
            if (onPlaybackStart != null) {
                onPlaybackStart.run();
            }
            return;
        }
        // Enqueue the request; the worker thread plays them one at a time (no overlap).
        enqueue(new SpeechRequest(text, companionId, onPlaybackStart));
    }

    /**
     * Adds a speech request to the queue and ensures the worker thread is running. The worker drains
     * the queue sequentially, so messages never overlap.
     */
    private static void enqueue(final SpeechRequest request) {
        QUEUE.add(request);
        synchronized (WORKER_LOCK) {
            if (workerThread == null || !workerThread.isAlive()) {
                workerThread = new Thread(OsTts::drainQueue, "Companion-TTS-Worker");
                workerThread.setDaemon(true);
                workerThread.start();
            }
        }
    }

    /**
     * The queue worker: plays each request in order, waiting for the previous one to finish before
     * starting the next. Positional requests hand their PCM to the render thread and wait for
     * playback to complete; plain requests run the blocking OS TTS process.
     */
    private static void drainQueue() {
        while (true) {
            final SpeechRequest request;
            try {
                request = QUEUE.poll(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (request == null) {
                // Queue empty for a couple of seconds — exit; a new enqueue restarts the worker.
                synchronized (WORKER_LOCK) {
                    if (QUEUE.isEmpty()) {
                        workerThread = null;
                    }
                }
                return;
            }
            try {
                playOne(request);
            } catch (final Throwable t) {
                LOGGER.info("TTS: playback threw: {}", t.toString());
            } finally {
                speaking = false;
            }
        }
    }

    /** Plays a single queued request (positional or plain), blocking until it finishes. */
    private static void playOne(final SpeechRequest request) {
        final boolean spatial = Boolean.TRUE.equals(com.example.companion.CompanionConfig.TTS_SPATIAL.get());
        if (spatial && request.companionId != null && isMac()) {
            playPositionalBlocking(request);
        } else {
            // Plain (non-positional) playback via the OS tool. Fire the callback when it starts.
            speaking = true;
            if (request.onPlaybackStart != null) {
                request.onPlaybackStart.run();
            }
            speakBlocking(request.text);
        }
    }

    /**
     * Generates the positional PCM on this (worker) thread, hands it to the render thread for
     * playback, then waits for playback to finish before returning (so the next queued message
     * doesn't overlap). Falls back to plain playback if generation fails.
     */
    private static void playPositionalBlocking(final SpeechRequest request) {
        speaking = true;
        try {
            LOGGER.info("TTS: generating positional speech audio...");
            final String voice = com.example.companion.CompanionConfig.TTS_VOICE.get();
            final MacTtsFile.PcmAudio audio = MacTtsFile.generate(request.text, voice);
            if (audio == null) {
                LOGGER.info("TTS: positional generation FAILED — falling back to plain playback");
                if (request.onPlaybackStart != null) {
                    request.onPlaybackStart.run();
                }
                speakBlocking(request.text);
                return;
            }
            LOGGER.info("TTS: generated {} PCM samples @ {}Hz — handing to render thread",
                audio.pcm().length, audio.sampleRate());

            // Hand off to the render thread: it plays the audio positionally and fires the bubble
            // callback when playback starts. We then wait for playback to finish.
            pendingPcm = audio.pcm();
            pendingSampleRate = audio.sampleRate();
            pendingCompanionId = request.companionId;
            pendingOnPlaybackStart = request.onPlaybackStart;

            // Wait for the render thread to start AND finish playing this clip. Phases:
            // 0 = waiting for the render thread to claim pendingPcm (playback beginning);
            // 1 = waiting for the audio channel to actually start playing (acquired async);
            // 2 = waiting for playback to finish.
            final long start = System.currentTimeMillis();
            int phase = 0;
            while (System.currentTimeMillis() - start < 60_000L) {
                switch (phase) {
                    case 0 -> {
                        if (pendingPcm == null) {
                            phase = 1; // render thread claimed it; wait for the channel to start.
                        } else if (System.currentTimeMillis() - start > 5_000L) {
                            phase = 2; // never claimed (e.g. not in a world) — stop waiting.
                        }
                    }
                    case 1 -> {
                        if (MinecraftAudioPlayer.isPlaying()) {
                            phase = 2;
                        } else if (System.currentTimeMillis() - start > 8_000L) {
                            phase = 2; // channel never started (playback failed) — stop waiting.
                        }
                    }
                    default -> {
                        if (!MinecraftAudioPlayer.isPlaying()) {
                            return; // playback finished
                        }
                    }
                }
                Thread.sleep(50);
            }
        } catch (final Exception e) {
            LOGGER.info("TTS: positional playback threw: {}", e.toString());
        }
    }

    /** Whether we're on macOS. */
    private static boolean isMac() {
        final String os = System.getProperty("os.name").toLowerCase();
        return os.contains("mac") || os.contains("darwin");
    }

    // Pending positional audio handed off from the worker thread to the render thread.
    private static volatile byte[] pendingPcm = null;
    private static volatile int pendingSampleRate = 22050;
    private static volatile java.util.UUID pendingCompanionId = null;
    /** Callback fired (render thread) when positional playback starts — used to sync the speech bubble. */
    private static volatile Runnable pendingOnPlaybackStart = null;

    /** The companion entity currently being tracked for positional TTS (null if none). */
    private static volatile java.util.UUID activeCompanionId = null;

    /**
     * Called each client tick (render thread) to: (1) play any pending positional audio that was
     * generated on the background thread, and (2) keep the playing source tracking the companion and
     * the listener (player) so the volume/panning stay correct as things move.
     */
    public static void tickPositional() {
        final net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return;
        }

        // 1. If the background thread produced audio, play it positionally now (render thread) through
        //    Minecraft's own audio pipeline (ChannelAccess), which handles 3D panning/volume correctly.
        final byte[] pcm = pendingPcm;
        if (pcm != null) {
            pendingPcm = null; // claim it
            final java.util.UUID id = pendingCompanionId;
            try {
                final net.minecraft.world.entity.Entity companion = id != null ? mc.level.getEntity(id) : null;
                final double x = companion != null ? companion.getX() : mc.player.getX();
                final double y = companion != null ? companion.getY() : mc.player.getY();
                final double z = companion != null ? companion.getZ() : mc.player.getZ();
                LOGGER.info("TTS: playing positional audio at ({}, {}, {}) via Minecraft's audio pipeline",
                    String.format("%.1f", x), String.format("%.1f", y), String.format("%.1f", z));
                MinecraftAudioPlayer.playPositional(pcm, pendingSampleRate, x, y, z, id);
                activeCompanionId = id;
            } catch (final Throwable t) {
                LOGGER.info("TTS: positional playback threw: {}", t.toString());
            } finally {
                speaking = false;
            }
            // Fire the bubble callback NOW that the audio is actually playing, so bubble + voice sync.
            final Runnable cb = pendingOnPlaybackStart;
            pendingOnPlaybackStart = null;
            if (cb != null) {
                try {
                    cb.run();
                } catch (final Throwable ignored) {
                }
            }
            return;
        }

        // 2. Keep the playing sound tracking the companion (it may move while speaking). The listener
        //    (player) position/orientation is handled automatically by Minecraft's SoundEngine, so we
        //    only update the source position. No-op if nothing is playing.
        MinecraftAudioPlayer.tickPositional();
    }

    /** Whether TTS is currently speaking. */
    public static boolean isSpeaking() {
        return speaking;
    }

    /**
     * Stops any in-progress positional TTS playback and clears the tracking state. Called when the
     * player leaves a world / the client shuts down, so the voice doesn't keep playing after quitting.
     */
    public static void stopAll() {
        try {
            MinecraftAudioPlayer.stop();
        } catch (final Throwable ignored) {
        }
        // Clear any queued (not-yet-spoken) messages so they don't play after quitting.
        QUEUE.clear();
        activeCompanionId = null;
        pendingPcm = null;
        pendingCompanionId = null;
        pendingOnPlaybackStart = null;
        speaking = false;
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
                pb = buildMacSayCommand(text);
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

    /**
     * Builds the macOS {@code say} command, with optional voice selection and spatial audio
     * (volume + rate adjustment based on distance).
     */
    private static ProcessBuilder buildMacSayCommand(final String text) {
        final java.util.List<String> args = new java.util.ArrayList<>();
        args.add("say");

        // Voice selection (if configured).
        final String voice = com.example.companion.CompanionConfig.TTS_VOICE.get();
        if (voice != null && !voice.isBlank()) {
            args.add("-v");
            args.add(voice.trim());
        }

        // Spatial audio: adjust volume and rate based on distance to the companion.
        if (Boolean.TRUE.equals(com.example.companion.CompanionConfig.TTS_SPATIAL.get())) {
            final SpatialParams spatial = computeSpatialParams();
            if (spatial != null) {
                // macOS 'say' doesn't support volume directly, but we can adjust rate (speed) to
                // simulate distance: closer = normal rate, farther = slightly slower (more "distant").
                // Rate range: 150-250 words per minute (default ~175).
                // Closer = faster (200), farther = slower (150).
                final int rate = (int) (200 - (spatial.distanceRatio * 50)); // 200 (close) to 150 (far)
                args.add("-r");
                args.add(String.valueOf(rate));
            }
        }

        args.add(text);
        return new ProcessBuilder(args);
    }

    /**
     * Computes spatial parameters (distance ratio, pan) based on the companion's position relative
     * to the player. Returns null if the player or companion is not available.
     */
    private static SpatialParams computeSpatialParams() {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return null;
        }
        // Find the nearest companion (Mannequin) to the player.
        Entity nearestCompanion = null;
        double nearestDistSq = Double.MAX_VALUE;
        for (final Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof net.minecraft.world.entity.decoration.Mannequin) {
                final double distSq = mc.player.position().distanceToSqr(entity.position());
                if (distSq < nearestDistSq) {
                    nearestDistSq = distSq;
                    nearestCompanion = entity;
                }
            }
        }
        if (nearestCompanion == null) {
            return null;
        }
        final double distance = Math.sqrt(nearestDistSq);
        final double distanceRatio = Math.min(1.0, distance / MAX_TTS_DISTANCE); // 0 (close) to 1 (far)

        // Compute pan: left/right based on the companion's horizontal position relative to the player.
        // We use the player's look direction to determine left/right.
        final Vec3 playerPos = mc.player.position();
        final Vec3 companionPos = nearestCompanion.position();
        final Vec3 toCompanion = companionPos.subtract(playerPos).normalize();
        final Vec3 playerLook = Vec3.directionFromRotation(mc.player.getXRot(), mc.player.getYRot());

        // Cross product to determine left/right (positive = right, negative = left).
        final double cross = playerLook.z * toCompanion.x - playerLook.x * toCompanion.z;
        // Normalize the cross product to a pan value (-1 to 1).
        final double pan = Math.max(-1.0, Math.min(1.0, cross / MAX_TTS_DISTANCE));

        return new SpatialParams(distanceRatio, pan);
    }

    /** Spatial parameters for TTS: distance ratio (0=close, 1=far) and pan (-1=left, 1=right). */
    private static final class SpatialParams {
        final double distanceRatio;
        final double pan;

        SpatialParams(final double distanceRatio, final double pan) {
            this.distanceRatio = distanceRatio;
            this.pan = pan;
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