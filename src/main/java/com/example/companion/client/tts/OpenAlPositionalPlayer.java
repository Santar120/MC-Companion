package com.example.companion.client.tts;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plays 16-bit mono PCM audio as a <b>positional (3D) OpenAL sound source</b>, so the volume and
 * left/right panning react to where the listener (player) is relative to the source (the companion).
 *
 * <p>This hooks into the OpenAL context that Minecraft has already created (via
 * {@link ALC10#alcGetCurrentContext()}), so it shares the game's existing 3D audio device. We:
 * <ol>
 *   <li>Generate an OpenAL buffer and load the PCM samples into it.</li>
 *   <li>Generate a source, attach the buffer, and position it at the companion's location.</li>
 *   <li>Set distance attenuation so volume falls off with distance.</li>
 *   <li>Play it; the caller updates the source position (and the listener position) each tick so the
 *       audio tracks the companion and pans as the player moves around it.</li>
 * </ol>
 *
 * <p>OpenAL handles the actual panning/attenuation — we just position the source and listener. This
 * is macOS-first (the PCM comes from {@link MacTtsFile}); the OpenAL playback itself is
 * cross-platform.</p>
 */
final class OpenAlPositionalPlayer {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenAlPositionalPlayer.class);

    /** OpenAL distance units: how far the sound stays at full volume before attenuating. */
    private static final float REFERENCE_DISTANCE = 4.0f;
    /** Max distance at which the sound is inaudible. */
    private static final float MAX_DISTANCE = 32.0f;
    /** Rolloff factor (how quickly volume drops with distance). */
    private static final float ROLLOFF_FACTOR = 1.0f;

    private static int bufferId = -1;
    private static int sourceId = -1;
    private static boolean initialized = false;

    private OpenAlPositionalPlayer() {}

    /**
     * Plays the given 16-bit mono PCM (little-endian) at the given world position, positionally.
     * The volume/panning react to the listener (player) vs this position. Call from the render thread
     * (OpenAL context is current there).
     *
     * @param pcm        16-bit mono little-endian PCM samples
     * @param sampleRate samples per second
     * @param x          world X of the source (companion)
     * @param y          world Y
     * @param z          world Z
     */
    static void playPositional(final byte[] pcm, final int sampleRate,
                               final double x, final double y, final double z) {
        if (pcm == null || pcm.length == 0) {
            return;
        }
        try {
            ensureContextAndDistanceModel();
            loadBuffer(pcm, sampleRate);
            ensureSource();
            // Position the source at the companion and play.
            AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) x, (float) y, (float) z);
            AL10.alSourcef(sourceId, AL10.AL_PITCH, 1.0f);
            AL10.alSourcef(sourceId, AL10.AL_GAIN, 1.0f);
            AL10.alSourceStop(sourceId);
            AL10.alSourcePlay(sourceId);
        } catch (final Throwable t) {
            LOGGER.debug("TTS: positional playback failed: {}", t.getMessage());
        }
    }

    /**
     * Updates the source position (and optionally the listener position) each tick so the audio tracks
     * the companion and pans as the player moves. Call from the render thread.
     */
    static void updatePosition(final double x, final double y, final double z,
                               final double listenerX, final double listenerY, final double listenerZ) {
        if (sourceId < 0) {
            return;
        }
        try {
            AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) x, (float) y, (float) z);
            AL10.alListener3f(AL10.AL_POSITION, (float) listenerX, (float) listenerY, (float) listenerZ);
        } catch (final Throwable t) {
            // Ignore — context may be gone.
        }
    }

    /** Stops any currently-playing positional audio. */
    static void stop() {
        if (sourceId >= 0) {
            try {
                AL10.alSourceStop(sourceId);
            } catch (final Throwable ignored) {
            }
        }
    }

    /** Whether a positional source is currently playing. */
    static boolean isPlaying() {
        if (sourceId < 0) {
            return false;
        }
        try {
            final java.nio.IntBuffer state = java.nio.IntBuffer.allocate(1);
            AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE, state);
            return state.get(0) == AL10.AL_PLAYING;
        } catch (final Throwable t) {
            return false;
        }
    }

    /** Ensures the OpenAL context is current and the distance model is set for attenuation. */
    private static void ensureContextAndDistanceModel() {
        if (initialized) {
            return;
        }
        // Minecraft already created the context; make sure it's current on this thread.
        final long context = ALC10.alcGetCurrentContext();
        if (context != 0) {
            ALC10.alcMakeContextCurrent(context);
        }
        // Inverse-distance attenuation (clamped) so volume falls off with distance — this enables the
        // 3D panning + volume-by-distance effect. (AL_LINEAR_DISTANCE isn't exposed in this LWJGL
        // version; inverse-distance-clamped is the standard game-audio choice.)
        AL10.alDistanceModel(AL10.AL_INVERSE_DISTANCE_CLAMPED);
        initialized = true;
        LOGGER.info("TTS: OpenAL positional player initialized (context={})", context != 0);
    }

    /** Loads (or reloads) the OpenAL buffer with the PCM samples. */
    private static void loadBuffer(final byte[] pcm, final int sampleRate) {
        if (bufferId >= 0) {
            AL10.alDeleteBuffers(bufferId);
        }
        bufferId = AL10.alGenBuffers();
        final ByteBuffer buffer = ByteBuffer.allocateDirect(pcm.length).order(ByteOrder.nativeOrder());
        buffer.put(pcm);
        buffer.flip();
        // 16-bit mono = AL_FORMAT_MONO16.
        AL10.alBufferData(bufferId, AL10.AL_FORMAT_MONO16, buffer, sampleRate);
    }

    /** Ensures a source exists with distance attenuation configured. */
    private static void ensureSource() {
        if (sourceId >= 0) {
            return;
        }
        sourceId = AL10.alGenSources();
        AL10.alSourcef(sourceId, AL10.AL_REFERENCE_DISTANCE, REFERENCE_DISTANCE);
        AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, MAX_DISTANCE);
        AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, ROLLOFF_FACTOR);
    }
}