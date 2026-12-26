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
    /**
     * Whether the background model prefetch has been successfully kicked off. The prefetch is retried
     * from the client tick until this is true (the config isn't loaded at client init, so the initial
     * prefetch call is a no-op). Once the model load has started (or the model is ready), we stop
     * retrying.
     */
    private static boolean prefetchKickedOff = false;

    // ---- Delayed-send review state ----
    // volatile: pendingMessage/pendingSince are written on a background thread (transcription) and
    // read on the render thread (the preview overlay), so they must be visible across threads.
    /** The message currently being previewed before send (null when nothing is pending). */
    private static volatile String pendingMessage = null;
    /** When the pending preview started (ms since epoch). */
    private static volatile long pendingSince = 0L;
    /** Whether the key was tapped (pressed + released quickly) to cancel the pending preview. */
    private static boolean cancelTap = false;

    // ---- Double-tap-to-send ----
    /** Window (ms) in which a second tap counts as a double-tap (sends immediately). */
    private static final long DOUBLE_TAP_WINDOW_MS = 350;
    /** Whether we're waiting to see if a first tap becomes a double-tap (send) or stays a cancel. */
    private static boolean awaitingDoubleTap = false;
    /** When the first tap happened (ms), for the double-tap window. */
    private static long firstTapTime = 0L;

    private SttController() {}

    /**
     * Called every client tick. Checks whether the push-to-talk key is held; starts/stops capture
     * and transcribes on release.
     */
    public static void tick() {
        // Retry the model prefetch until it's actually kicked off. The prefetch is also called at
        // client init, but Forge config values aren't loaded that early, so STT_ENABLED reads as
        // null/false and the prefetch is skipped — which left the model loading on the FIRST key
        // press (a lag spike). Retrying here (once the config is available) preloads it in the
        // background before the player ever presses the key. Runs even at the main menu (before the
        // world check) so the model is ready by the time the player joins a world.
        tryPrefetchWhenConfigReady();

        if (!Boolean.TRUE.equals(CompanionConfig.STT_ENABLED.get())) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            return; // Not in a world.
        }

        // Safety: don't TRIGGER push-to-talk while a screen is open (chat, inventory, pause menu,
        // etc.). Without this, typing in chat — e.g. typing a letter that happens to be the
        // push-to-talk key — would light up the mic/indicator. (If a capture is already in progress
        // from before the screen opened, we let the normal release logic finish it rather than
        // orphaning the capture.) Reset keyWasDown so the key state is clean when the screen closes.
        if (mc.gui.screen() != null && !MicCapture.isCapturing()) {
            keyWasDown = false;
            return;
        }

        final boolean keyDown = isPushToTalkKeyDown(mc);

        // Handle the delayed-send review window (if a message is pending preview). If the review
        // logic consumed this key event (tap/double-tap/hold during review), skip the normal capture
        // flow so the key presses don't also start a new recording.
        if (pendingMessage != null && handlePendingReview(keyDown)) {
            // The review logic handled the key state; keep keyWasDown in sync so the next press/release
            // is detected correctly, but don't start a new capture.
            keyWasDown = keyDown;
            return;
        }

        if (keyDown && !keyWasDown) {
            // Key just pressed — start capturing (and ensure Vosk is ready).
            keyWasDown = true;
            pressTime = System.currentTimeMillis();
            ensureVoskReadyAsync();
            // By now the Forge config is definitely loaded, so re-check the opt-in macOS launcher
            // patch here (the early-init check may have read a not-yet-loaded config). Idempotent.
            com.example.companion.client.tts.MacMicPatcher.patchIfEnabled();
            MicCapture.start();
            // Start the live recognizer for on-screen partial transcription (no-op if Vosk isn't
            // ready yet; the indicator still shows the activity bar).
            if (VoskRuntime.isReady()) {
                VoskRuntime.startLive();
            }
            LOGGER.debug("STT: push-to-talk pressed — capturing");
        } else if (!keyDown && keyWasDown) {
            // Key released — stop capturing, transcribe, and send (or queue for review).
            keyWasDown = false;
            VoskRuntime.stopLive();
            final byte[] audio = MicCapture.stopAndCapture();
            if (audio.length > 0) {
                transcribeAndSendAsync(audio);
            }
            LOGGER.debug("STT: push-to-talk released — transcribing");
        }
    }

    /** When the key was pressed (ms), used to distinguish a tap (cancel) from a hold (overwrite). */
    private static long pressTime = 0L;

    /**
     * Handles the delayed-send review window. While a message is pending preview:
     * <ul>
     *   <li>If the delay has elapsed, send it.</li>
     *   <li>Double-tap the key (two taps within {@link #DOUBLE_TAP_WINDOW_MS}) — send immediately.</li>
     *   <li>Single tap — cancel (after the double-tap window expires without a second tap).</li>
     *   <li>Hold (released after {@code >= 300ms}) — overwrite with a new utterance (the normal
     *       capture flow handles the new recording).</li>
     * </ul>
     *
     * @return true if this method consumed the key event (so the caller skips the normal capture
     *         flow); false if the normal capture flow should run (e.g. a hold-to-redo).
     */
    private static boolean handlePendingReview(final boolean keyDown) {
        if (pendingMessage == null) {
            return false;
        }
        final long now = System.currentTimeMillis();
        final long elapsed = now - pendingSince;
        final long delayMs = Math.max(1, CompanionConfig.STT_DELAY_SECONDS.get()) * 1000L;

        // Key just pressed during the review window.
        if (keyDown && !keyWasDown) {
            // If we're mid double-tap window, this press is the SECOND tap — send now.
            if (awaitingDoubleTap && (now - firstTapTime) < DOUBLE_TAP_WINDOW_MS) {
                awaitingDoubleTap = false;
                final String message = pendingMessage;
                pendingMessage = null;
                LOGGER.info("STT: double-tap — sending now");
                sendToServer(message);
                return true;
            }
            // First interaction: remember the press so we can tell tap vs. hold on release.
            cancelTap = true;
            pressTime = now;
            return true;
        }

        // Resolve a pending double-tap window on key release / idle: if it expired without a second
        // tap, cancel.
        if (awaitingDoubleTap) {
            if (now - firstTapTime >= DOUBLE_TAP_WINDOW_MS) {
                awaitingDoubleTap = false;
                LOGGER.info("STT: preview cancelled by tap");
                pendingMessage = null;
            }
            return true;
        }

        // Key released after a press during the review window.
        if (!keyDown && cancelTap) {
            cancelTap = false;
            final long heldMs = now - pressTime;
            if (heldMs < 300) {
                // Quick tap — start the double-tap window (second tap sends; expiry cancels).
                awaitingDoubleTap = true;
                firstTapTime = now;
                LOGGER.info("STT: first tap — waiting for a possible second tap to send (or cancel)");
                return true;
            }
            // Held — let the normal capture flow record a new utterance that overwrites the pending
            // message. Don't consume; return false so the capture flow runs.
            pendingMessage = null;
            return false;
        }

        // No key interaction — if the review timer elapsed, send.
        if (elapsed >= delayMs) {
            final String message = pendingMessage;
            pendingMessage = null;
            sendToServer(message);
        }
        return false;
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
    /**
     * Retries the model prefetch from the client tick until it's actually kicked off. The config
     * isn't loaded at client init (so the initial {@link #prefetchIfEnabled} call is a no-op), which
     * would otherwise leave the model loading on the first key press (a lag spike). This retries each
     * tick until STT is enabled and the load has started. Cheap to call every tick.
     */
    private static void tryPrefetchWhenConfigReady() {
        if (prefetchKickedOff || VoskRuntime.isReady()) {
            return; // Already kicked off, or the model is already loaded.
        }
        final Boolean enabled;
        try {
            enabled = CompanionConfig.STT_ENABLED.get();
        } catch (final Exception e) {
            return; // Config not loaded yet — retry next tick.
        }
        if (!Boolean.TRUE.equals(enabled)) {
            return; // STT disabled (or config not ready) — retry next tick.
        }
        // STT is enabled and the config is readable — kick off the prefetch (and stop retrying).
        prefetchKickedOff = true;
        prefetchIfEnabled();
    }

    public static void prefetchIfEnabled() {
        if (!Boolean.TRUE.equals(CompanionConfig.STT_ENABLED.get())) {
            return;
        }
        if (VoskRuntime.isReady() || initializing) {
            return; // Already ready, or a load is already in progress (prefetch or first use).
        }
        final String language = CompanionConfig.STT_LANGUAGE.get();
        final String size = CompanionConfig.STT_MODEL_SIZE.get();
        // Mark initializing so the key-press path (ensureVoskReadyAsync) doesn't start a duplicate
        // load while the prefetch is running.
        initializing = true;
        net.minecraft.util.Util.backgroundExecutor().execute(() -> {
            LOGGER.info("STT: voice input enabled — preloading speech model (one-time)...");
            final boolean ready = VoskRuntime.ensureReady(language, size);
            LOGGER.info("STT: speech model ready={}", ready);
            // Warm up a recognizer so the FIRST push-to-talk doesn't pay the recognizer-creation
            // cost (which can cause a frame hitch). Done here (background) so first use is instant.
            if (ready) {
                VoskRuntime.warmUpRecognizer();
            }
            initializing = false;
        });
    }

    /**
     * Status of the most recent on-demand model download (set by {@link #downloadModelNow}). Used by
     * the config-screen button to show the user what happened.
     */
    public enum DownloadStatus { IDLE, IN_PROGRESS, SUCCESS, FAILURE }

    private static volatile DownloadStatus lastDownloadStatus = DownloadStatus.IDLE;
    private static volatile String lastDownloadMessage = "";

    /**
     * Kicks off an on-demand download of the Vosk libs + the currently-configured model (for the
     * "Download model now" button). Runs on a background thread and updates {@link #lastDownloadStatus}
     * / {@link #lastDownloadMessage} so the UI can report progress. Returns immediately.
     */
    public static void downloadModelNow() {
        if (lastDownloadStatus == DownloadStatus.IN_PROGRESS) {
            lastDownloadMessage = "Already downloading — please wait.";
            return;
        }
        lastDownloadStatus = DownloadStatus.IN_PROGRESS;
        final String language = CompanionConfig.STT_LANGUAGE.get();
        final String size = CompanionConfig.STT_MODEL_SIZE.get();
        lastDownloadMessage = "Downloading '" + size + "' model for '" + language + "'...";
        LOGGER.info("STT: on-demand download started (language='{}', size='{}')", language, size);
        net.minecraft.util.Util.backgroundExecutor().execute(() -> {
            try {
                final boolean ready = VoskRuntime.ensureReady(language, size);
                if (ready) {
                    lastDownloadStatus = DownloadStatus.SUCCESS;
                    lastDownloadMessage = "Downloaded and loaded the '" + size + "' model. Ready to use!";
                    LOGGER.info("STT: on-demand download SUCCESS");
                } else {
                    lastDownloadStatus = DownloadStatus.FAILURE;
                    lastDownloadMessage = "Download failed. Check the log / your connection, or try a smaller model.";
                    LOGGER.error("STT: on-demand download FAILED");
                }
            } catch (final Throwable t) {
                lastDownloadStatus = DownloadStatus.FAILURE;
                lastDownloadMessage = "Download failed: " + t.getMessage();
                LOGGER.error("STT: on-demand download threw", t);
            }
        });
    }

    /** The status of the most recent on-demand download. */
    public static DownloadStatus getLastDownloadStatus() {
        return lastDownloadStatus;
    }

    /** A human-readable message about the most recent on-demand download. */
    public static String getLastDownloadMessage() {
        return lastDownloadMessage;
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

    /** Transcribes the audio (off the main thread), then sends or queues for review. */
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
                if (Boolean.TRUE.equals(CompanionConfig.STT_DELAY_SEND.get())) {
                    // Queue the message for review instead of sending immediately.
                    pendingMessage = cleaned;
                    pendingSince = System.currentTimeMillis();
                    LOGGER.info("STT: previewing message for {}s (hold key to overwrite, tap to cancel)",
                        CompanionConfig.STT_DELAY_SECONDS.get());
                } else {
                    sendToServer(cleaned);
                }
            } else {
                LOGGER.debug("STT: nothing recognized");
            }
        });
    }

    /** Sends the recognized text to the server as a chat message (the companion hears it). */
    /**
     * Minecraft's chat packet has a hard 256-character limit; exceeding it throws an
     * EncoderException ("String too big") that crashes the connection. So sanitize AND truncate the
     * message to fit before sending.
     */
    private static final int CHAT_MAX_LENGTH = 256;

    private static void sendToServer(final String message) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() != null) {
            mc.getConnection().sendChat(sanitizeAndTruncateForChat(message));
        }
    }

    /**
     * Strips characters the chat/signing system rejects (control characters, and the section symbol
     * which Minecraft uses for formatting codes) so a stray transcription can never kick the player
     * with "Illegal characters in chat", AND truncates to the 256-char chat limit so a long
     * transcription can't crash the packet encoder ("String too big").
     */
    private static String sanitizeAndTruncateForChat(final String message) {
        if (message == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(Math.min(message.length(), CHAT_MAX_LENGTH));
        for (int i = 0; i < message.length() && sb.length() < CHAT_MAX_LENGTH; i++) {
            final char c = message.charAt(i);
            // Drop control chars (< 0x20) and the section symbol (0xA7, Minecraft formatting code).
            if (c >= 0x20 && c != 0xA7) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    /**
     * The message currently pending review (null if nothing is pending). Used by the on-screen
     * indicator to show the preview + countdown.
     */
    public static String getPendingMessage() {
        return pendingMessage;
    }

    /** Seconds remaining before the pending message is sent (0 if nothing is pending). */
    public static int getPendingSecondsRemaining() {
        if (pendingMessage == null) {
            return 0;
        }
        final long delayMs = Math.max(1, CompanionConfig.STT_DELAY_SECONDS.get()) * 1000L;
        final long remaining = delayMs - (System.currentTimeMillis() - pendingSince);
        return (int) Math.max(0, Math.ceil(remaining / 1000.0));
    }
}