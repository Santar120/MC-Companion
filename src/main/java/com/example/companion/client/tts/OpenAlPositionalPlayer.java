package com.example.companion.client.tts;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plays 16-bit mono PCM audio as a <b>positional (3D) OpenAL sound source</b> using a SEPARATE
 * OpenAL device/context (see {@link OpenAlContext}), so the volume and left/right panning react to
 * where the listener (player) is relative to the source (the companion).
 *
 * <p>This follows the proven Simple Voice Chat approach: a dedicated OpenAL context on a dedicated
 * thread (never sharing Minecraft's, which would race and crash), with the listener position/
 * orientation updated from a volatile camera snapshot captured on the render thread.</p>
 *
 * <p>macOS-first (the PCM comes from {@link MacTtsFile}); the OpenAL playback itself is
 * cross-platform.</p>
 */
final class OpenAlPositionalPlayer {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenAlPositionalPlayer.class);

    /** Max distance (blocks) at which the sound is inaudible. */
    private static final float MAX_DISTANCE = 48.0f;
    /** Distance (blocks) within which the sound is at full volume (before attenuation starts). */
    private static final float REFERENCE_DISTANCE = 8.0f;

    private static int bufferId = -1;
    private static int sourceId = -1;

    // Volatile camera snapshot, updated on the render thread, read on the OpenAL thread.
    private static volatile float listenerX, listenerY, listenerZ;
    private static volatile float lookX = 0, lookY = 0, lookZ = -1; // forward vector (default: -Z)
    private static volatile float upX = 0, upY = 1, upZ = 0;        // up vector (default: +Y)

    private OpenAlPositionalPlayer() {}

    /**
     * Plays the given 16-bit mono PCM (little-endian) positionally at the given world position.
     * Also sets the listener (camera) position/orientation so the FIRST play is positioned correctly
     * (otherwise the listener defaults to the origin and the source can be out of hearing range).
     * Schedules the OpenAL work on the dedicated context thread. Call from any thread.
     */
    static void playPositional(final byte[] pcm, final int sampleRate,
                               final double x, final double y, final double z,
                               final double listenerPosX, final double listenerPosY, final double listenerPosZ,
                               final float[] forward, final float[] up) {
        if (pcm == null || pcm.length == 0) {
            return;
        }
        if (!OpenAlContext.isReady() && !OpenAlContext.init()) {
            return; // context unavailable — give up (caller falls back to plain TTS)
        }
        // Capture the listener snapshot now (render thread) so the OpenAL thread uses current values.
        listenerX = (float) listenerPosX;
        listenerY = (float) listenerPosY;
        listenerZ = (float) listenerPosZ;
        if (forward != null && forward.length >= 3) {
            lookX = forward[0]; lookY = forward[1]; lookZ = forward[2];
        }
        if (up != null && up.length >= 3) {
            upX = up[0]; upY = up[1]; upZ = up[2];
        }
        OpenAlContext.runInContext(() -> {
            try {
                loadBuffer(pcm, sampleRate);
                ensureSource();
                // CRITICAL: attach the buffer to the source. Without this, the source has no audio
                // and alSourcePlay leaves it STOPPED (state 4116) — no sound. Re-attach every play
                // because loadBuffer deletes the old buffer.
                AL10.alSourcei(sourceId, AL10.AL_BUFFER, bufferId);
                AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) x, (float) y, (float) z);
                AL10.alSourcef(sourceId, AL10.AL_PITCH, 1.0f);
                AL10.alSourcef(sourceId, AL10.AL_GAIN, 1.0f);
                // Set the listener so the source is positioned relative to where the player actually is.
                AL10.alListener3f(AL10.AL_POSITION, listenerX, listenerY, listenerZ);
                AL10.alListenerfv(AL10.AL_ORIENTATION,
                    new float[]{lookX, lookY, lookZ, upX, upY, upZ});
                AL10.alSourceStop(sourceId);
                AL10.alSourcePlay(sourceId);
                // Diagnostics: report the source state + any OpenAL error after playing.
                final int state = AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE);
                LOGGER.info("TTS: alSourcePlay called — source state={} (1=INITIAL,2=PLAYING,4=STOPPED,5=PAUSED), bufferId={}, sourceId={}",
                    state, bufferId, sourceId);
                final int err = org.lwjgl.openal.ALC10.alcGetError(OpenAlContext.getDevice());
                if (err != 0) {
                    LOGGER.info("TTS: OpenAL/ALC error after play: {}", err);
                }
            } catch (final Throwable t) {
                LOGGER.info("TTS: positional playback failed: {}", t.toString());
            }
        });
    }

    /**
     * Updates the source position and the listener (camera) position/orientation so the audio tracks
     * the companion and pans as the player moves. Call from the render thread (captures the camera
     * snapshot); the OpenAL work is scheduled on the dedicated thread.
     */
    static void updatePosition(final double x, final double y, final double z,
                               final double listenerPosX, final double listenerPosY, final double listenerPosZ,
                               final float[] forward, final float[] up) {
        if (sourceId < 0 && bufferId < 0) {
            return; // nothing playing yet
        }
        // Capture the camera snapshot on the render thread (volatile fields).
        listenerX = (float) listenerPosX;
        listenerY = (float) listenerPosY;
        listenerZ = (float) listenerPosZ;
        if (forward != null && forward.length >= 3) {
            lookX = forward[0]; lookY = forward[1]; lookZ = forward[2];
        }
        if (up != null && up.length >= 3) {
            upX = up[0]; upY = up[1]; upZ = up[2];
        }
        OpenAlContext.runInContext(() -> {
            try {
                if (sourceId < 0) {
                    return;
                }
                AL10.alSource3f(sourceId, AL10.AL_POSITION, (float) x, (float) y, (float) z);
                AL10.alListener3f(AL10.AL_POSITION, listenerX, listenerY, listenerZ);
                AL10.alListenerfv(AL10.AL_ORIENTATION,
                    new float[]{lookX, lookY, lookZ, upX, upY, upZ});
            } catch (final Throwable ignored) {
            }
        });
    }

    /** Stops any currently-playing positional audio. */
    static void stop() {
        if (sourceId < 0 || !OpenAlContext.isReady()) {
            return;
        }
        OpenAlContext.runInContext(() -> {
            try {
                AL10.alSourceStop(sourceId);
            } catch (final Throwable ignored) {
            }
        });
    }

    /** Whether a positional source is currently playing. */
    static boolean isPlaying() {
        if (sourceId < 0 || !OpenAlContext.isReady()) {
            return false;
        }
        // Reading source state requires the context; do it on the OpenAL thread.
        final boolean[] result = new boolean[1];
        OpenAlContext.runInContext(() -> {
            try {
                result[0] = AL10.alGetSourcei(sourceId, AL10.AL_SOURCE_STATE) == AL10.AL_PLAYING;
            } catch (final Throwable ignored) {
            }
        });
        return result[0];
    }

    /** Loads (or reloads) the OpenAL buffer with the PCM samples. Must run on the OpenAL thread. */
    private static void loadBuffer(final byte[] pcm, final int sampleRate) {
        if (bufferId >= 0) {
            AL10.alDeleteBuffers(bufferId);
        }
        bufferId = AL10.alGenBuffers();
        final ByteBuffer buffer = ByteBuffer.allocateDirect(pcm.length).order(ByteOrder.nativeOrder());
        buffer.put(pcm);
        buffer.flip();
        AL10.alBufferData(bufferId, AL10.AL_FORMAT_MONO16, buffer, sampleRate);
    }

    /** Ensures a source exists with positional attenuation configured. Must run on the OpenAL thread. */
    private static void ensureSource() {
        if (sourceId >= 0) {
            return;
        }
        sourceId = AL10.alGenSources();
        AL10.alSourcei(sourceId, AL10.AL_SOURCE_RELATIVE, AL10.AL_FALSE);
        // Full volume within REFERENCE_DISTANCE, then linear falloff to silence at MAX_DISTANCE.
        AL10.alSourcef(sourceId, AL10.AL_REFERENCE_DISTANCE, REFERENCE_DISTANCE);
        AL10.alSourcef(sourceId, AL10.AL_MAX_DISTANCE, MAX_DISTANCE);
        AL10.alSourcef(sourceId, AL10.AL_ROLLOFF_FACTOR, 1.0f);
        // Linear distance attenuation so volume falls off with distance (enables 3D panning + volume).
        // (AL_LINEAR_DISTANCE lives in AL11, not AL10.)
        AL10.alDistanceModel(AL11.AL_LINEAR_DISTANCE);
    }
}