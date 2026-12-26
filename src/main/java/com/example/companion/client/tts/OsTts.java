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
        // Positional (3D) playback: macOS + spatial enabled + we have a companion to position at.
        // NOTE: positional OpenAL playback is EXPERIMENTAL and has caused native crashes on some
        // setups, so it's gated behind TTS_SPATIAL (off by default). When off, we use plain OS
        // playback (stable). Enable TTS_SPATIAL only if you want to try the 3D audio.
        final boolean spatial = Boolean.TRUE.equals(com.example.companion.CompanionConfig.TTS_SPATIAL.get());
        if (spatial && companionId != null && isMac()) {
            speakPositional(text, companionId, onPlaybackStart);
            return;
        }
        // Plain (non-positional) playback via the OS tool. Fire the callback when playback starts.
        speaking = true;
        if (onPlaybackStart != null) {
            onPlaybackStart.run();
        }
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

    /** Whether we're on macOS. */
    private static boolean isMac() {
        final String os = System.getProperty("os.name").toLowerCase();
        return os.contains("mac") || os.contains("darwin");
    }

    /**
     * Generates the speech audio on a background thread, then hands it to the render thread (via
     * {@link #tickPositional}) for positional playback. The generation is async so it doesn't block;
     * the actual OpenAL playback happens on the render thread where the OpenAL context is current.
     */
    private static void speakPositional(final String text, final java.util.UUID companionId,
                                        final Runnable onPlaybackStart) {
        speaking = true;
        // Stash the callback so the render thread can fire it when playback actually starts.
        pendingOnPlaybackStart = onPlaybackStart;
        final Thread thread = new Thread(() -> {
            try {
                // Generate the PCM audio file (macOS say + afconvert) on this background thread.
                LOGGER.info("TTS: generating positional speech audio...");
                final String voice = com.example.companion.CompanionConfig.TTS_VOICE.get();
                final MacTtsFile.PcmAudio audio = MacTtsFile.generate(text, voice);
                if (audio == null) {
                    LOGGER.info("TTS: positional generation FAILED — falling back to plain playback");
                    speakBlocking(text);
                    return;
                }
                LOGGER.info("TTS: generated {} PCM samples @ {}Hz — handing to render thread",
                    audio.pcm().length, audio.sampleRate());
                // Hand off to the render thread: store the pending audio + target companion; the
                // tickPositional() handler (running on the render thread) will play it positionally.
                pendingPcm = audio.pcm();
                pendingSampleRate = audio.sampleRate();
                pendingCompanionId = companionId;
            } catch (final Exception e) {
                LOGGER.info("TTS: positional generation threw: {}", e.toString());
                speaking = false;
                pendingOnPlaybackStart = null;
            }
        }, "Companion-TTS-Gen");
        thread.setDaemon(true);
        thread.start();
    }

    // Pending positional audio handed off from the generation thread to the render thread.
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

        // 1. If the background thread produced audio, play it positionally now (render thread).
        final byte[] pcm = pendingPcm;
        if (pcm != null) {
            pendingPcm = null; // claim it
            final java.util.UUID id = pendingCompanionId;
            try {
                final net.minecraft.world.entity.Entity companion = id != null ? mc.level.getEntity(id) : null;
                final double x = companion != null ? companion.getX() : mc.player.getX();
                final double y = companion != null ? companion.getY() : mc.player.getY();
                final double z = companion != null ? companion.getZ() : mc.player.getZ();
                // Capture the camera (listener) position/orientation so the FIRST play is positioned
                // correctly (otherwise the listener defaults to the origin and the source is out of range).
                final net.minecraft.client.Camera camera = mc.gameRenderer.mainCamera();
                final org.joml.Vector3fc forward = camera.forwardVector();
                final org.joml.Vector3fc up = camera.upVector();
                LOGGER.info("TTS: playing positional audio at ({}, {}, {}), listener at ({}, {}, {})",
                    String.format("%.1f", x), String.format("%.1f", y), String.format("%.1f", z),
                    String.format("%.1f", mc.player.getX()), String.format("%.1f", mc.player.getY()),
                    String.format("%.1f", mc.player.getZ()));
                OpenAlPositionalPlayer.playPositional(pcm, pendingSampleRate, x, y, z,
                    mc.player.getX(), mc.player.getY(), mc.player.getZ(),
                    new float[]{forward.x(), forward.y(), forward.z()},
                    new float[]{up.x(), up.y(), up.z()});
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

        // 2. Otherwise, keep tracking the companion + listener so the 3D panning/volume stay correct
        //    as the player moves. Update the position EVERY tick (don't gate on isPlaying(), which is
        //    a blocking cross-thread call and could drop updates); OpenAlPositionalPlayer.updatePosition
        //    is a no-op if nothing is playing.
        final java.util.UUID id = activeCompanionId;
        if (id == null) {
            return;
        }
        final net.minecraft.world.entity.Entity companion = mc.level.getEntity(id);
        if (companion == null) {
            activeCompanionId = null;
            return;
        }
        // Capture the camera's forward/up vectors for correct 3D panning (so "left/right" matches
        // where you're actually looking).
        final net.minecraft.client.Camera camera = mc.gameRenderer.mainCamera();
        final org.joml.Vector3fc forward = camera.forwardVector();
        final org.joml.Vector3fc up = camera.upVector();
        OpenAlPositionalPlayer.updatePosition(
            companion.getX(), companion.getY(), companion.getZ(),
            mc.player.getX(), mc.player.getY(), mc.player.getZ(),
            new float[]{forward.x(), forward.y(), forward.z()},
            new float[]{up.x(), up.y(), up.z()});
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
            OpenAlPositionalPlayer.stop();
        } catch (final Throwable ignored) {
        }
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