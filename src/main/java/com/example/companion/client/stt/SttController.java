package com.example.companion.client.stt;

import com.example.companion.CompanionConfig;
import com.example.companion.network.CompanionSpeechPacket;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The push-to-talk STT controller: when the configured key is held, captures mic audio; on release,
 * transcribes it via Vosk and sends the text to the server as a chat message (so the companion
 * hears it and replies).
 *
 * <p>Ticks from the client tick event (via {@link SttClientEvents}). Vosk initialization + download
 * happen on first use (off the main thread).</p>
 */
@OnlyIn(Dist.CLIENT)
public final class SttController {
    private static final Logger LOGGER = LoggerFactory.getLogger(SttController.class);

    private static boolean keyWasDown = false;
    private static boolean initializing = false;

    private SttController() {}

    /**
     * Called every client tick. Checks whether the push-to-talk key is held; starts/stops capture
     * and transcribes on release.
     */
    public static void tick() {
        if (!Boolean.TRUE.equals(CompanionConfig.STT_ENABLED.get())) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return; // Not in a world.
        }

        final boolean keyDown = isPushToTalkKeyDown(mc);

        if (keyDown && !keyWasDown) {
            // Key just pressed — start capturing (and ensure Vosk is ready).
            keyWasDown = true;
            ensureVoskReadyAsync();
            MicCapture.start();
            // Start the live recognizer for on-screen partial transcription (no-op if Vosk isn't
            // ready yet; the indicator still shows the activity bar).
            if (VoskRuntime.isReady()) {
                VoskRuntime.startLive();
            }
            LOGGER.debug("STT: push-to-talk pressed — capturing");
        } else if (!keyDown && keyWasDown) {
            // Key released — stop capturing, transcribe, and send.
            keyWasDown = false;
            VoskRuntime.stopLive();
            final byte[] audio = MicCapture.stopAndCapture();
            if (audio.length > 0) {
                transcribeAndSendAsync(audio);
            }
            LOGGER.debug("STT: push-to-talk released — transcribing");
        }
    }

    /** Whether the configured push-to-talk key is currently held. */
    private static boolean isPushToTalkKeyDown(final Minecraft mc) {
        // Map the configured key name to an SDL scancode/button. Minecraft 26.4 uses SDL3 (not GLFW).
        final String keyName = CompanionConfig.STT_KEY.get();
        if (keyName == null || keyName.isBlank()) {
            return false;
        }
        final String name = keyName.trim().toLowerCase();
        if (name.startsWith("mouse_")) {
            final int button = switch (name) {
                case "mouse_left", "left" -> org.lwjgl.sdl.SDLMouse.SDL_BUTTON_LEFT;
                case "mouse_right", "right" -> org.lwjgl.sdl.SDLMouse.SDL_BUTTON_RIGHT;
                default -> -1;
            };
            if (button < 0) {
                return false;
            }
            final java.nio.FloatBuffer x = java.nio.FloatBuffer.allocate(1);
            final java.nio.FloatBuffer y = java.nio.FloatBuffer.allocate(1);
            return (org.lwjgl.sdl.SDLMouse.SDL_GetMouseState(x, y) & button) != 0;
        }
        final int scancode = mapKeyNameToScancode(name);
        if (scancode <= 0) {
            return false;
        }
        final java.nio.ByteBuffer state = org.lwjgl.sdl.SDLKeyboard.SDL_GetKeyboardState();
        return state != null && scancode < state.capacity() && state.get(scancode) != 0;
    }

    /** Maps a key name (e.g. "o", "v", "b") to an SDL scancode. Returns -1 if unknown. */
    private static int mapKeyNameToScancode(final String name) {
        return switch (name) {
            case "o" -> org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_O;
            case "v" -> org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_V;
            case "b" -> org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_B;
            case "n" -> org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_N;
            case "m" -> org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_M;
            case "space" -> org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_SPACE;
            default -> -1;
        };
    }

    /**
     * Kicks off the one-time download of the Vosk libs + speech model when voice input is enabled.
     * Called on client init (and whenever the config is saved). Safe to call repeatedly — the
     * downloader caches everything. Runs entirely on a background thread.
     */
    public static void prefetchIfEnabled() {
        if (!Boolean.TRUE.equals(CompanionConfig.STT_ENABLED.get())) {
            return;
        }
        if (VoskRuntime.isReady()) {
            return;
        }
        final String language = CompanionConfig.STT_LANGUAGE.get();
        final String size = CompanionConfig.STT_MODEL_SIZE.get();
        net.minecraft.util.Util.backgroundExecutor().execute(() -> {
            LOGGER.info("STT: voice input enabled — preparing speech files (one-time download)...");
            final boolean ready = VoskRuntime.ensureReady(language, size);
            LOGGER.info("STT: speech files ready={}", ready);
        });
    }

    /** Ensures Vosk is downloaded + loaded (off the main thread), once. */
    private static void ensureVoskReadyAsync() {
        if (initializing || VoskRuntime.isReady()) {
            return;
        }
        initializing = true;
        final String language = CompanionConfig.STT_LANGUAGE.get();
        final String size = CompanionConfig.STT_MODEL_SIZE.get();
        net.minecraft.util.Util.backgroundExecutor().execute(() -> {
            final boolean ready = VoskRuntime.ensureReady(language, size);
            LOGGER.info("STT: Vosk ready={}", ready);
            initializing = false;
        });
    }

    /** Transcribes the audio (off the main thread) and sends the text to the server. */
    private static void transcribeAndSendAsync(final byte[] audio) {
        net.minecraft.util.Util.backgroundExecutor().execute(() -> {
            if (!VoskRuntime.isReady()) {
                // Vosk not ready yet (still downloading) — skip this utterance.
                LOGGER.debug("STT: Vosk not ready, skipping utterance");
                return;
            }
            final String text = VoskRuntime.transcribe(audio);
            if (text != null && !text.isBlank()) {
                final String cleaned = text.trim();
                LOGGER.info("STT: recognized '{}'", cleaned);
                // Send the recognized text to the server as a chat message (the companion hears it).
                final Minecraft mc = Minecraft.getInstance();
                if (mc.getConnection() != null) {
                    mc.getConnection().sendChat(cleaned);
                }
            } else {
                LOGGER.debug("STT: nothing recognized");
            }
        });
    }
}