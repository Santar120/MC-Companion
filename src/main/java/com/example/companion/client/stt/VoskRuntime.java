package com.example.companion.client.stt;

import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Loads Vosk at runtime from the auto-downloaded jar (via a custom classloader) and provides
 * speech-to-text transcription. Vosk is NOT a compile dependency — it is downloaded into
 * {@code config/companion/stt/} on first enable and loaded reflectively here.
 *
 * <p>The flow: load the Vosk + JNA jars into a URLClassLoader, load the platform native lib, then
 * use Vosk's {@code Model} + {@code Recognizer} (via reflection, since they are not on the compile
 * classpath) to transcribe captured audio.</p>
 */
public final class VoskRuntime {
    private static final Logger LOGGER = LoggerFactory.getLogger(VoskRuntime.class);

    private static URLClassLoader classLoader;
    private static Object model; // org.vosk.Model
    private static String loadedKey; // "language:size" of the currently loaded model
    private static boolean failed = false;

    // Live (partial) transcription state, used by the on-screen listening indicator.
    private static Object liveRecognizer; // org.vosk.Recognizer, kept alive during a push-to-talk hold
    private static volatile String partialText = "";
    /** Completed (finalized) words so far in the current utterance; combined with in-progress for display. */
    private static volatile String completedText = "";

    private VoskRuntime() {}

    /**
     * Ensures Vosk is loaded (jars + native lib) and the model for the language is ready. Call from
     * a background thread. Returns true when ready to transcribe.
     */
    public static synchronized boolean ensureReady(final String language, final String size) {
        if (failed) {
            return false;
        }
        try {
            // 1. Download the jars + native lib (cached).
            if (!SttDownloader.downloadLibs()) {
                return false;
            }
            if (!SttDownloader.extractNativeLib()) {
                return false;
            }
            // 2. Download the model (cached).
            if (!SttDownloader.downloadModel(language, size)) {
                return false;
            }
            // 3. Load the Vosk + JNA jars into a classloader (once).
            if (classLoader == null) {
                loadClassloader();
            }
            // 4. Load the native lib + the model for the language (once per language+size).
            final String key = language + ":" + size;
            if (model == null || !key.equals(loadedKey)) {
                loadNativeAndModel(language, size);
            }
            if (model == null) {
                LOGGER.error("STT: Vosk model failed to load for language '{}'", language);
            }
            return model != null;
        } catch (final Throwable e) {
            LOGGER.error("STT: failed to initialize Vosk", e);
            failed = true;
            return false;
        }
    }

    /** Loads the Vosk + JNA jars into a URLClassLoader. */
    private static void loadClassloader() throws Exception {
        final Path voskJar = SttDownloader.voskJar();
        final Path jnaJar = SttDownloader.jnaJar();
        final URL[] urls = new URL[]{
            voskJar.toUri().toURL(),
            jnaJar.toUri().toURL()
        };
        // Use the system classloader's parent so JNA/Minecraft classes are visible.
        classLoader = new URLClassLoader(urls, VoskRuntime.class.getClassLoader());
        LOGGER.info("STT: loaded Vosk + JNA jars into a runtime classloader");
    }

    /** Loads the native lib and the Vosk model for the language + size tier (reflectively). */
    private static void loadNativeAndModel(final String language, final String size) throws Exception {
        // Load the native lib via JNA (LibVosk.loadLibrary or set the library path).
        // Vosk's LibVosk class loads the native lib; we point it at our natives folder.
        final Path nativesDir = SttDownloader.nativesDir();
        System.setProperty("jna.library.path", nativesDir.toString());
        // Also try loading the native lib directly.
        loadNativeLib(nativesDir);

        // Reflectively create org.vosk.Model(modelPath). The model zip extracts into a nested
        // folder, so point Vosk at the folder that actually contains conf/model.conf.
        final Class<?> modelClass = classLoader.loadClass("org.vosk.Model");
        final Path modelPath = SttDownloader.modelRoot(language, size);
        model = modelClass.getConstructor(String.class).newInstance(modelPath.toString());
        loadedKey = language + ":" + size;
        LOGGER.info("STT: Vosk model loaded for language '{}' (tier '{}')", language, size);
    }

    /** Loads the platform native lib directly (best-effort; JNA may also handle it). */
    private static void loadNativeLib(final Path nativesDir) {
        try {
            final String os = System.getProperty("os.name").toLowerCase();
            final String libName;
            if (os.contains("mac") || os.contains("darwin")) {
                libName = "libvosk.dylib";
            } else if (os.contains("win")) {
                libName = "libvosk.dll";
            } else {
                libName = "libvosk.so";
            }
            final Path lib = nativesDir.resolve(libName);
            if (java.nio.file.Files.exists(lib)) {
                System.load(lib.toAbsolutePath().toString());
                LOGGER.info("STT: loaded native lib {}", lib);
            }
        } catch (final UnsatisfiedLinkError e) {
            LOGGER.warn("STT: direct native lib load failed (JNA may still load it): {}", e.getMessage());
        }
    }

    /**
     * Transcribes a chunk of 16kHz mono PCM audio. Returns the recognized text (may be empty if
     * nothing was recognized yet). Call from any thread (Vosk is thread-safe per recognizer, but we
     * use a single recognizer here).
     *
     * @param pcmAudio 16kHz mono 16-bit little-endian PCM samples
     * @return the recognized text so far ("" if nothing yet)
     */
    public static String transcribe(final byte[] pcmAudio) {
        if (model == null) {
            return "";
        }
        try {
            // Use a Recognizer instance. For simplicity, create one per call (Vosk recognizers are
            // stateful; for continuous capture we'd keep one alive). This is a simple approach.
            final Class<?> recognizerClass = classLoader.loadClass("org.vosk.Recognizer");
            final Object recognizer = recognizerClass
                .getConstructor(model.getClass(), float.class)
                .newInstance(model, 16000f);
            final Method acceptWaveForm = recognizerClass.getMethod("acceptWaveForm", byte[].class, int.class);
            final Method getResult = recognizerClass.getMethod("getResult");
            final Method getFinalResult = recognizerClass.getMethod("getFinalResult");

            // Feed the audio; if a complete result is ready, return it.
            String raw;
            if ((Boolean) acceptWaveForm.invoke(recognizer, pcmAudio, pcmAudio.length)) {
                raw = (String) getResult.invoke(recognizer);
            } else {
                // No complete result yet; return the final result (may be empty).
                raw = (String) getFinalResult.invoke(recognizer);
            }
            return extractText(raw);
        } catch (final Exception e) {
            LOGGER.error("STT: transcription failed", e);
            return "";
        }
    }

    /**
     * Vosk's result methods return JSON. {@code getResult()}/{@code getFinalResult()} return
     * {@code {"text": "hello"}}. {@code getPartialResult()} returns {@code {"partial": "...",
     * "text": "..."}} where {@code partial} is the in-progress words and {@code text} is the
     * completed words. Extract the clean words so we never show/send raw JSON (raw JSON contains
     * characters the chat rejects, which would kick the player). For partial results, prefer the
     * {@code partial} field (the live in-progress words); fall back to {@code text}. Falls back to
     * the raw string if it isn't parseable JSON.
     */
    private static String extractText(final String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        try {
            final com.google.gson.JsonObject obj = com.google.gson.JsonParser.parseString(raw).getAsJsonObject();
            // For partial results, the in-progress words live in "partial"; for final results they're
            // in "text". Prefer whichever is present and non-empty.
            if (obj.has("partial")) {
                final String partial = obj.get("partial").getAsString().trim();
                if (!partial.isEmpty()) {
                    return partial;
                }
            }
            if (obj.has("text")) {
                return obj.get("text").getAsString().trim();
            }
        } catch (final Exception ignored) {
            // Not JSON (or no text/partial field) — fall through and return the raw string.
        }
        return raw.trim();
    }

    /**
     * Like {@link #extractText} but NEVER returns raw JSON — if the input isn't parseable JSON with
     * a text/partial field, returns empty instead. Used for the on-screen live display so a stray
     * unparseable result during a pause can never flash raw JSON on screen.
     */
    private static String extractTextSafe(final String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        try {
            final com.google.gson.JsonObject obj = com.google.gson.JsonParser.parseString(raw).getAsJsonObject();
            if (obj.has("partial")) {
                final String partial = obj.get("partial").getAsString().trim();
                if (!partial.isEmpty()) {
                    return partial;
                }
            }
            if (obj.has("text")) {
                return obj.get("text").getAsString().trim();
            }
        } catch (final Exception ignored) {
            // Not parseable JSON — return empty rather than flashing raw JSON on screen.
        }
        return "";
    }

    /** Whether Vosk is ready to transcribe. */
    public static boolean isReady() {
        return model != null;
    }

    /**
     * Warms up a recognizer and KEEPS it alive as the persistent live recognizer, so the first real
     * push-to-talk doesn't pay the (expensive) recognizer-creation cost on the main thread — which
     * was causing a frame hitch. Creating a Vosk Recognizer for a large model allocates its neural
     * network state, so we do it once here (background) and reuse it (resetting between uses) instead
     * of recreating it on every key press. Best-effort — failures are ignored.
     */
    public static void warmUpRecognizer() {
        if (model == null || classLoader == null || liveRecognizer != null) {
            return;
        }
        try {
            liveRecognizer = createRecognizer();
            // Feed a short burst of silence to initialize the recognizer's internal state, then reset
            // it so it's clean for the first real utterance.
            final byte[] silence = new byte[3200]; // 100ms of 16kHz mono 16-bit silence
            final Method acceptWaveForm = liveRecognizer.getClass()
                .getMethod("acceptWaveForm", byte[].class, int.class);
            acceptWaveForm.invoke(liveRecognizer, silence, silence.length);
            resetRecognizer(liveRecognizer);
            LOGGER.info("STT: recognizer pre-created and warmed up (first use will be instant)");
        } catch (final Throwable t) {
            liveRecognizer = null;
            LOGGER.debug("STT: recognizer warm-up failed (will create on first use): {}", t.toString());
        }
    }

    /** Creates a fresh Vosk Recognizer for the loaded model (16kHz). */
    private static Object createRecognizer() throws Exception {
        final Class<?> recognizerClass = classLoader.loadClass("org.vosk.Recognizer");
        return recognizerClass.getConstructor(model.getClass(), float.class).newInstance(model, 16000f);
    }

    /** Resets a recognizer's state (so it's ready for a new utterance), best-effort. */
    private static void resetRecognizer(final Object recognizer) {
        try {
            recognizer.getClass().getMethod("reset").invoke(recognizer);
        } catch (final Throwable ignored) {
            // Best-effort — a fresh recognizer is already clean.
        }
    }

    // ---- Live (partial) transcription during a push-to-talk hold ----

    /**
     * Starts a live recognizer for the current utterance. Call when the push-to-talk key is pressed
     * (after Vosk is ready). Feeds audio via {@link #feedLive(byte[])} each capture chunk.
     */
    public static synchronized void startLive() {
        partialText = "";
        completedText = "";
        if (model == null || classLoader == null) {
            return;
        }
        try {
            // REUSE the persistent recognizer (pre-created during warm-up) and just reset it — do NOT
            // create a new one here. Creating a Vosk Recognizer for a large model is expensive and this
            // runs on the main thread (client tick) on every key press, which caused a frame hitch.
            if (liveRecognizer == null) {
                liveRecognizer = createRecognizer();
            } else {
                resetRecognizer(liveRecognizer);
            }
        } catch (final Exception e) {
            LOGGER.warn("STT: failed to start live recognizer", e);
            liveRecognizer = null;
        }
    }

    /**
     * Feeds a chunk of captured audio into the live recognizer and updates the partial text. Call
     * from the capture thread with each chunk while the key is held.
     */
    public static void feedLive(final byte[] pcmAudio) {
        final Object recognizer = liveRecognizer;
        if (recognizer == null) {
            return;
        }
        try {
            final Class<?> recognizerClass = recognizer.getClass();
            final Method acceptWaveForm = recognizerClass.getMethod("acceptWaveForm", byte[].class, int.class);
            final Method getPartial = recognizerClass.getMethod("getPartialResult");
            if ((Boolean) acceptWaveForm.invoke(recognizer, pcmAudio, pcmAudio.length)) {
                // A complete result is ready. getResult() returns JSON {"text": "..."} — extract the
                // clean words, append them to the completed transcript (so multi-sentence speech
                // accumulates instead of replacing), then reset the recognizer for the next phrase.
                final Method getResult = recognizerClass.getMethod("getResult");
                final String resultText = extractText((String) getResult.invoke(recognizer));
                if (!resultText.isBlank()) {
                    completedText = (completedText + " " + resultText).trim();
                }
                final Method reset = recognizerClass.getMethod("reset");
                reset.invoke(recognizer);
            } else {
                // No complete result yet: getPartialResult() returns {"partial": "...", "text": "..."}.
                // The "partial" field is the in-progress words. Show completed + in-progress so the
                // live preview reads as one continuous transcript. Use extractTextSafe so a stray
                // unparseable result during a pause never flashes raw JSON on screen.
                final String partialJson = (String) getPartial.invoke(recognizer);
                final String inProgress = extractTextSafe(partialJson);
                if (!inProgress.isBlank()) {
                    partialText = (completedText + " " + inProgress).trim();
                }
                // If nothing in progress, keep showing the completed text (don't clear to JSON).
            }
            // Keep partialText in sync with completedText when there's no in-progress speech yet.
            if (partialText.isEmpty()) {
                partialText = completedText;
            }
        } catch (final Exception e) {
            LOGGER.debug("STT: live feed failed", e);
        }
    }

    /** The live partial transcription text ("" if nothing recognized yet). */
    public static String getPartialText() {
        return partialText;
    }

    /** Stops the live recognizer and clears the partial text. Call when the key is released. */
    public static synchronized void stopLive() {
        // Keep the persistent recognizer alive (don't null it) so the next push-to-talk reuses it
        // instead of paying the expensive creation cost on the main thread. Just clear the text.
        partialText = "";
        completedText = "";
    }
}