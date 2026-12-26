package com.example.companion.client.tts;

import org.lwjgl.openal.ALC;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALC11;
import org.lwjgl.openal.ALCapabilities;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.EXTThreadLocalContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manages a <b>separate</b> OpenAL device + context (NOT Minecraft's), following the proven
 * Simple Voice Chat approach. This avoids the native crash that happens when you share Minecraft's
 * OpenAL context (it's thread-local and owned by Minecraft's audio system, so concurrent access
 * races and segfaults).
 *
 * <p>Usage: call {@link #init()} once (on a dedicated thread), then wrap every OpenAL call in
 * {@link #runInContext(Runnable)} which binds the context to the calling thread, runs the callable,
 * and unbinds. All OpenAL work happens on a single dedicated executor thread so it never races with
 * Minecraft's audio.</p>
 */
final class OpenAlContext {
    private static final Logger LOGGER = LoggerFactory.getLogger(OpenAlContext.class);

    private static long device = 0L;
    private static long context = 0L;
    private static ALCapabilities alCapabilities;
    private static boolean initialized = false;
    private static boolean failed = false;

    /** The single dedicated thread that owns all OpenAL calls for this context. */
    private static java.util.concurrent.ExecutorService executor;

    private OpenAlContext() {}

    /**
     * Opens our own OpenAL device + context (default device) and creates the dedicated executor.
     * Call once from a background thread. Returns true if the context is ready.
     */
    static synchronized boolean init() {
        if (initialized) {
            return true;
        }
        if (failed) {
            return false;
        }
        try {
            // 1. Open the default device ("" = default output device).
            device = ALC10.alcOpenDevice((java.lang.CharSequence) "");
            if (device == 0L) {
                LOGGER.warn("TTS: could not open an OpenAL device");
                failed = true;
                return false;
            }
            // 2. Require the thread-local-context extension (so we can bind per-thread safely).
            if (!ALC11.alcIsExtensionPresent(device, "ALC_EXT_thread_local_context")) {
                LOGGER.warn("TTS: OpenAL device lacks ALC_EXT_thread_local_context");
                cleanup();
                failed = true;
                return false;
            }
            // 3. Create our own context (null attribute list = defaults).
            context = ALC10.alcCreateContext(device, (java.nio.IntBuffer) null);
            if (context == 0L) {
                LOGGER.warn("TTS: could not create an OpenAL context");
                cleanup();
                failed = true;
                return false;
            }
            // 4. Create the dedicated single-thread executor for all OpenAL work FIRST, so we can
            //    build the capabilities ON that thread (LWJGL binds the OpenAL function pointers to
            //    the thread that calls createCapabilities; building them on the render thread and
            //    using them on the executor thread caused invalid source/buffer operations).
            executor = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                final Thread t = new Thread(r, "Companion-TTS-OpenAL");
                t.setDaemon(true);
                return t;
            });
            // 5. Build the capabilities ON the executor thread (bind context + capabilities there).
            final java.util.concurrent.CompletableFuture<Boolean> capsReady =
                java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    if (!EXTThreadLocalContext.alcSetThreadContext(context)) {
                        LOGGER.warn("TTS: could not bind OpenAL context on the audio thread");
                        return false;
                    }
                    alCapabilities = AL.createCapabilities(ALC.createCapabilities(device));
                    // Leave the context bound on this thread for subsequent runInContext calls.
                    return true;
                }, executor);
            if (!capsReady.get()) {
                cleanup();
                failed = true;
                return false;
            }
            initialized = true;
            // Log the device name + any ALC error so we can confirm it's a real, working device.
            final String deviceName = ALC10.alcGetString(device, ALC10.ALC_DEVICE_SPECIFIER);
            final int alcErr = ALC10.alcGetError(device);
            LOGGER.info("TTS: opened dedicated OpenAL device '{}' (handle={}), ALC error after init={}",
                deviceName, device, alcErr);
            return true;
        } catch (final Throwable t) {
            LOGGER.warn("TTS: failed to initialize the dedicated OpenAL context: {}", t.toString());
            cleanup();
            failed = true;
            return false;
        }
    }

    /** Whether the dedicated OpenAL context is ready. */
    static boolean isReady() {
        return initialized && !failed;
    }

    /** The OpenAL device handle (for error checking). */
    static long getDevice() {
        return device;
    }

    /**
     * Runs the given OpenAL work on the dedicated executor thread with our context bound to it.
     * All OpenAL calls MUST go through this so they're serialized on one thread and never race with
     * Minecraft's audio. The callable runs with the context current; it's unbound afterward.
     */
    static void runInContext(final Runnable runnable) {
        if (!initialized || executor == null) {
            return;
        }
        executor.execute(() -> {
            // Bind our context to this thread.
            if (!EXTThreadLocalContext.alcSetThreadContext(context)) {
                LOGGER.debug("TTS: failed to bind OpenAL context to thread");
                return;
            }
            AL.setCurrentThread(alCapabilities);
            try {
                runnable.run();
            } finally {
                // Unbind so this thread doesn't hold the context.
                AL.setCurrentThread(null);
                EXTThreadLocalContext.alcSetThreadContext(0L);
            }
        });
    }

    /** Closes the device/context and shuts down the executor. */
    static synchronized void cleanup() {
        try {
            if (executor != null) {
                executor.shutdownNow();
                executor = null;
            }
            if (context != 0L) {
                ALC10.alcDestroyContext(context);
                context = 0L;
            }
            if (device != 0L) {
                ALC10.alcCloseDevice(device);
                device = 0L;
            }
        } catch (final Throwable ignored) {
        }
        initialized = false;
    }
}