package com.example.companion.client.tts;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.sound.sampled.AudioFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plays 16-bit mono PCM audio as a <b>positional (3D) sound through Minecraft's OWN audio pipeline</b>
 * (the same machinery sheep/footsteps/etc. use), so the volume and left/right panning react correctly
 * to where the player is relative to the source (the companion).
 *
 * <p>This is "Option C" from the design research: instead of opening a separate OpenAL device (which
 * was unreliable for panning), we hand the PCM to Minecraft's {@code ChannelAccess} via its
 * {@code SoundEngine}. Minecraft already tracks the listener (camera) position/orientation every frame
 * for all its sounds, so the 3D positioning is handled automatically and correctly — no manual listener
 * syncing, no second device, no conflicts.</p>
 *
 * <p>{@code SoundBuffer} has a public constructor taking a raw PCM {@link ByteBuffer} + {@link
 * AudioFormat}, so no OGG encoding is needed. {@code ChannelAccess} is reached via reflection (the
 * {@code SoundEngine.channelAccess} field is private).</p>
 */
final class MinecraftAudioPlayer {
    private static final Logger LOGGER = LoggerFactory.getLogger(MinecraftAudioPlayer.class);

    /**
     * Max distance (blocks) at which the companion's voice is inaudible. The volume falls off
     * linearly from full (up close) to silent at this distance, giving an NPC-style "gradually
     * quieter as you walk away" feel. 32 blocks = clearly audible up close, fades as you move off,
     * gone by ~32 (consistent with the speech-bubble fade). Raise for a longer carry, lower for a
     * tighter proximity feel.
     */
    private static final float MAX_DISTANCE = 32.0f;

    /** The current channel handle (so we can stop/track it). Null if nothing is playing. */
    private static volatile net.minecraft.client.sounds.ChannelAccess.ChannelHandle currentHandle;
    /** The companion entity UUID this sound is positioned at (for tracking), or null. */
    private static volatile java.util.UUID currentCompanionId;

    private MinecraftAudioPlayer() {}

    // Reflection handles to the private fields (resolved once).
    private static Field soundEngineField;
    private static Field channelAccessField;
    private static boolean reflectionFailed = false;

    /**
     * Plays the given 16-bit mono PCM (little-endian) positionally at the companion's location,
     * through Minecraft's audio pipeline. Call from the render thread.
     *
     * @param pcm        16-bit mono little-endian PCM samples
     * @param sampleRate samples per second
     * @param companionX world X of the source (companion)
     * @param companionY world Y
     * @param companionZ world Z
     * @param companionId the companion entity UUID (for position tracking), or null
     */
    static void playPositional(final byte[] pcm, final int sampleRate,
                               final double companionX, final double companionY, final double companionZ,
                               final java.util.UUID companionId) {
        if (pcm == null || pcm.length == 0) {
            return;
        }
        try {
            final net.minecraft.client.sounds.ChannelAccess channelAccess = getChannelAccess();
            if (channelAccess == null) {
                LOGGER.debug("TTS: ChannelAccess unavailable — positional playback skipped");
                return;
            }
            // Build a SoundBuffer from the raw PCM (16-bit signed LE mono).
            final AudioFormat format = new AudioFormat(sampleRate, 16, 1, true, false);
            final ByteBuffer buffer = ByteBuffer.allocateDirect(pcm.length).order(ByteOrder.nativeOrder());
            buffer.put(pcm);
            buffer.flip();
            final com.mojang.blaze3d.audio.SoundBuffer soundBuffer =
                new com.mojang.blaze3d.audio.SoundBuffer(buffer, format);

            // Acquire a static channel (async) and configure it as a positional sound at the companion
            // once the handle is ready.
            channelAccess.createHandle(com.mojang.blaze3d.audio.Library.Pool.STATIC)
                .thenAccept(handle -> {
                    if (handle == null) {
                        LOGGER.debug("TTS: could not acquire an audio channel");
                        return;
                    }
                    handle.execute(channel -> {
                        channel.attachStaticBuffer(soundBuffer);
                        channel.setSelfPosition(new Vec3(companionX, companionY, companionZ));
                        channel.setRelative(false); // world-space position (so it pans as you move)
                        channel.linearAttenuation(MAX_DISTANCE); // volume falls off with distance
                        channel.setVolume(1.0f);
                        channel.setPitch(1.0f);
                        channel.play();
                    });
                    currentHandle = handle;
                    currentCompanionId = companionId;
                });
        } catch (final Throwable t) {
            LOGGER.debug("TTS: positional playback failed: {}", t.toString());
        }
    }

    /**
     * Keeps the playing sound positioned at the companion (in case it moves) each tick. The listener
     * (player) position is handled automatically by Minecraft's SoundEngine, so we only need to update
     * the source position if the companion moves. Call from the render thread.
     */
    static void tickPositional() {
        final net.minecraft.client.sounds.ChannelAccess.ChannelHandle handle = currentHandle;
        if (handle == null) {
            return;
        }
        if (handle.isStopped()) {
            currentHandle = null; // playback finished
            currentCompanionId = null;
            return;
        }
        final java.util.UUID id = currentCompanionId;
        if (id == null) {
            return;
        }
        final net.minecraft.world.entity.Entity companion = Minecraft.getInstance().level.getEntity(id);
        if (companion == null) {
            currentHandle = null;
            currentCompanionId = null;
            return;
        }
        // Update the source position to follow the companion (it may move while speaking).
        handle.execute(channel ->
            channel.setSelfPosition(new Vec3(companion.getX(), companion.getY(), companion.getZ())));
    }

    /** Stops any currently-playing positional audio. */
    static void stop() {
        final net.minecraft.client.sounds.ChannelAccess.ChannelHandle handle = currentHandle;
        if (handle != null) {
            try {
                // Stop the channel via its underlying Channel. We do NOT call handle.release()
                // manually — SoundEngine.tick() auto-releases stopped channels, and a manual release
                // can double-release (IllegalStateException on the sound thread → crash report).
                handle.execute(channel -> channel.stop());
            } catch (final Throwable ignored) {
            }
        }
        currentHandle = null;
        currentCompanionId = null;
    }

    /** Whether a positional sound is currently playing. */
    static boolean isPlaying() {
        final net.minecraft.client.sounds.ChannelAccess.ChannelHandle handle = currentHandle;
        return handle != null && !handle.isStopped();
    }

    /**
     * Resolves the private {@code SoundEngine.channelAccess} via reflection (cached). Returns null if
     * it can't be resolved.
     */
    private static net.minecraft.client.sounds.ChannelAccess getChannelAccess() {
        if (reflectionFailed) {
            return null;
        }
        try {
            final net.minecraft.client.sounds.SoundManager soundManager =
                Minecraft.getInstance().getSoundManager();
            if (soundEngineField == null) {
                soundEngineField = soundManager.getClass().getDeclaredField("soundEngine");
                soundEngineField.setAccessible(true);
            }
            final Object soundEngine = soundEngineField.get(soundManager);
            if (soundEngine == null) {
                return null;
            }
            if (channelAccessField == null) {
                channelAccessField = soundEngine.getClass().getDeclaredField("channelAccess");
                channelAccessField.setAccessible(true);
            }
            return (net.minecraft.client.sounds.ChannelAccess) channelAccessField.get(soundEngine);
        } catch (final Throwable t) {
            LOGGER.debug("TTS: could not resolve ChannelAccess via reflection: {}", t.toString());
            reflectionFailed = true;
            return null;
        }
    }
}