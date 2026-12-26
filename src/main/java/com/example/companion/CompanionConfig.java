package com.example.companion;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.config.ModConfig;

/**
 * The mod's Forge config, registered with the mod container so it shows up in the in-game mod
 * settings screen (title screen → Mods → Companion → Config) and is editable through the GUI.
 *
 * <p>Stored as a TOML file in the standard Forge config folder
 * ({@code <minecraft>/config/companion.toml}).</p>
 */
public final class CompanionConfig {
    private CompanionConfig() {}

    // ---- The spec (defines the editable fields + their defaults) ----

    public static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.ConfigValue<String> BASE_URL;
    public static final ForgeConfigSpec.ConfigValue<String> API_KEY;
    public static final ForgeConfigSpec.ConfigValue<String> MODEL;
    public static final ForgeConfigSpec.ConfigValue<Integer> MAX_TOKENS;
    public static final ForgeConfigSpec.ConfigValue<Integer> REQUEST_TIMEOUT_SECONDS;
    public static final ForgeConfigSpec.ConfigValue<Integer> CONTEXT_WINDOW;
    public static final ForgeConfigSpec.ConfigValue<Boolean> SPEECH_BUBBLES;
    public static final ForgeConfigSpec.ConfigValue<Integer> SPEECH_BUBBLE_RANGE;
    public static final ForgeConfigSpec.ConfigValue<Integer> SPEECH_BUBBLE_FADE_NEAR;
    public static final ForgeConfigSpec.ConfigValue<Integer> SPEECH_BUBBLE_FADE_FAR;
    public static final ForgeConfigSpec.ConfigValue<Boolean> TTS_ENABLED;
    public static final ForgeConfigSpec.ConfigValue<String> TTS_VOICE;
    public static final ForgeConfigSpec.ConfigValue<Boolean> TTS_SPATIAL;
    public static final ForgeConfigSpec.ConfigValue<Boolean> TTS_PATCH_LAUNCHER;
    public static final ForgeConfigSpec.ConfigValue<Boolean> DEBUG_TICKS;
    public static final ForgeConfigSpec.ConfigValue<Integer> TURN_PACING_TICKS;

    // ---- Auto-spawn (config-page spawning, no in-game command needed) ----

    public static final ForgeConfigSpec.ConfigValue<Boolean> AUTO_SPAWN;
    public static final ForgeConfigSpec.ConfigValue<String> SPAWN_NAME;
    public static final ForgeConfigSpec.ConfigValue<String> SPAWN_PERSONALITY;

    // ---- Skin ----

    public static final ForgeConfigSpec.ConfigValue<Boolean> SKIN_ONLINE;
    public static final ForgeConfigSpec.ConfigValue<String> SKIN_USERNAME;
    public static final ForgeConfigSpec.ConfigValue<String> SKIN_MODEL;

    // ---- Speech-to-text (push-to-talk voice) ----

    public static final ForgeConfigSpec.ConfigValue<Boolean> STT_ENABLED;
    public static final ForgeConfigSpec.ConfigValue<String> STT_LANGUAGE;
    public static final ForgeConfigSpec.ConfigValue<String> STT_KEY;
    public static final ForgeConfigSpec.ConfigValue<String> STT_MODEL_SIZE;
    public static final ForgeConfigSpec.ConfigValue<Boolean> STT_DELAY_SEND;
    public static final ForgeConfigSpec.ConfigValue<Integer> STT_DELAY_SECONDS;
    public static final ForgeConfigSpec.ConfigValue<Integer> STT_TEXT_POSITION;

    static {
        final ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
        builder.comment("Companion LLM configuration").push("llm");

        BASE_URL = builder
            .comment("The OpenAI-compatible LLM server base URL (e.g. https://your-server/v1/).")
            .define("baseUrl", "");
        API_KEY = builder
            .comment("The API key for the LLM server.")
            .define("apiKey", "");
        MODEL = builder
            .comment("The model to use (e.g. Qwen4-35B-A3B-4-SF).")
            .define("model", "");

        builder.pop();
        builder.comment("Autonomy / behavior settings").push("behavior");

        MAX_TOKENS = builder
            .comment("Maximum completion tokens per model step. Default 1024.")
            .defineInRange("maxTokens", 1024, 1, 32768);
        REQUEST_TIMEOUT_SECONDS = builder
            .comment("Maximum seconds to wait for one LLM response (15-600). Default 120.")
            .defineInRange("requestTimeoutSeconds", 120, 15, 600);
        CONTEXT_WINDOW = builder
            .comment("The context window (tokens) that context usage is measured against. 0 = auto-detect from the LLM server (recommended; uses the slot's real active window). Set a positive value to override detection. Default 0.")
            .defineInRange("contextWindow", 0, 0, 100000000);
        SPEECH_BUBBLES = builder
            .comment("When true, what the companion says is shown in an overhead speech bubble above its head (like a villager) instead of spamming chat. Default true.")
            .define("speechBubbles", true);
        SPEECH_BUBBLE_RANGE = builder
            .comment("How close (in blocks) a player must be to see the companion's speech bubbles. Players farther away get the message in chat instead. Default 16.")
            .defineInRange("speechBubbleRange", 16, 1, 256);
        SPEECH_BUBBLE_FADE_NEAR = builder
            .comment("Speech bubble fade: the distance (blocks) within which the bubble is fully opaque. Beyond this it fades out toward SPEECH_BUBBLE_FADE_FAR. Lower = bubble stays solid only when very close. Default 6.")
            .defineInRange("speechBubbleFadeNear", 6, 1, 128);
        SPEECH_BUBBLE_FADE_FAR = builder
            .comment("Speech bubble fade: the distance (blocks) at which the bubble is fully invisible. Between FADE_NEAR and this it fades out linearly. Raise this to keep the bubble visible from farther away (find your sweet spot). Default 24.")
            .defineInRange("speechBubbleFadeFar", 24, 2, 256);
        TTS_ENABLED = builder
            .comment("When true, the companion's speech is also spoken aloud using your operating system's text-to-speech voice (no download needed). Default false.")
            .define("ttsEnabled", false);
        TTS_VOICE = builder
            .comment("The OS TTS voice to use (macOS only; leave blank for your system default). Use 'say -v ?' in Terminal to list available voices. Default blank (system default).")
            .define("ttsVoice", "");
        TTS_SPATIAL = builder
            .comment("EXPERIMENTAL (macOS only): when true, the companion's TTS is played as a 3D positional sound (volume + left/right panning react to your position relative to the companion). This uses OpenAL and has caused crashes on some setups, so it's OFF by default — enable only if you want to try the 3D audio. Default false.")
            .define("ttsSpatial", false);
        TTS_PATCH_LAUNCHER = builder
            .comment("WARNING (macOS only): the official Minecraft Launcher lacks microphone permission, so voice input returns silence. When enabled, this patches the launcher's Info.plist (adds NSMicrophoneUsageDescription), strips its code signature, and re-signs it ad-hoc so macOS will prompt for mic access. This MODIFIES your launcher on disk. A launcher update will undo the patch — it will NOT auto-re-patch; toggle this OFF and ON again to re-patch. NOTE: after patching, the launcher may ask for your Microsoft credentials a few times — just click through them all; it works after that. Only enable if you understand this. Default false.")
            .define("ttsPatchLauncher", false);
        DEBUG_TICKS = builder
            .comment("When true, each autonomous companion tick is announced in chat (debug aid). Default false.")
            .define("debugTicks", false);
        TURN_PACING_TICKS = builder
            .comment("How many game ticks between the companion's autonomous check-in turns (20 ticks = 1 second). This is how often the companion proactively 'thinks' / checks in on its job. Higher = fewer LLM calls (calmer, cheaper); lower = more proactive. Set very high (e.g. 36000 = 30 min) for near-reply-only behavior. Range: 20 (1s) to 36000 (30 min). Default 600 (30 seconds).")
            .defineInRange("turnPacingTicks", 600, 20, 36000);

        builder.pop();
        builder.comment("Companion auto-spawn (spawned automatically when a world loads, no command needed)").push("spawn");

        AUTO_SPAWN = builder
            .comment("When true, the companion is spawned automatically when a world loads (near the first player). Default false.")
            .define("autoSpawn", false);
        SPAWN_NAME = builder
            .comment("The name of the auto-spawned companion. Default 'Companion'.")
            .define("name", "Companion");
        SPAWN_PERSONALITY = builder
            .comment("The personality/identity guide for the auto-spawned companion (free text). Default empty.")
            .define("personality", "");

        builder.pop();
        builder.comment("Companion skin").push("skin");

        SKIN_ONLINE = builder
            .comment("When true, the companion uses an online username skin (fetched from Mojang by username). When false, it uses the local skin file (config/companion/skin.png) if present, else the default skin. Default true.")
            .define("online", true);
        SKIN_USERNAME = builder
            .comment("The username whose skin to use (online mode). The companion will wear this player's skin. Default empty (uses the companion's name).")
            .define("username", "");
        SKIN_MODEL = builder
            .comment("The skin model: 'auto' (detect from the skin), 'steve' (classic 4px arms), or 'alex' (slim 3px arms). Default 'auto'.")
            .define("model", "auto");

        builder.pop();
        builder.comment("Speech-to-text (push-to-talk voice). Hold the key to speak to the companion; it transcribes your voice offline (Vosk) and sends it as a message.")
            .push("stt");

        STT_ENABLED = builder
            .comment("When true, push-to-talk voice input is enabled (hold the key to speak). Default false.")
            .define("enabled", false);
        STT_LANGUAGE = builder
            .comment("The speech-recognition language/model (Vosk model id). Default 'en-us' (English). Examples: 'en-us', 'en-gb', 'fr', 'de', 'es', 'it', 'ru', 'zh-cn'. The model is auto-downloaded on first use.")
            .define("language", "en-us");
        STT_KEY = builder
            .comment("The push-to-talk key (a GLFW key name, e.g. 'o', 'v', 'b', or a mouse button like 'mouse_left'). Default 'o'. Also configurable in the vanilla Controls menu.")
            .define("key", "o");
        STT_MODEL_SIZE = builder
            .comment("Model accuracy tier: 'small' (~40MB, fast, default), 'medium' (~130MB, better accuracy), or 'large' (1.5GB+, best accuracy but needs lots of RAM). WARNING: medium/large are much larger and use more memory — only use them if you need better accuracy and have the RAM. Not every language has a medium/large model; those fall back to small.")
            .define("model_size", "small", v -> v instanceof String s
                && (s.equals("small") || s.equals("medium") || s.equals("large")));
        STT_DELAY_SEND = builder
            .comment("When true, a transcribed message is previewed for a short delay before sending, so you can review it. Hold the push-to-talk key again to overwrite it with a new utterance, or tap the key once to cancel. Default true.")
            .define("delay_send", true);
        STT_DELAY_SECONDS = builder
            .comment("How many seconds the message preview is shown before sending (only used when delay_send is true). Default 5.")
            .defineInRange("delay_seconds", 5, 1, 30);
        STT_TEXT_POSITION = builder
            .comment("Vertical position of the voice-input preview text, as a percent of the screen height (0=top, 100=bottom). Lower = higher on screen. Default 72 (comfortably above the hotbar).")
            .defineInRange("text_position", 72, 10, 95);

        builder.pop();
        SPEC = builder.build();
    }

    /**
     * Registers this config with the mod container so it appears in the in-game mod settings GUI.
     * Called once during mod construction.
     */
    public static void register(final ModContainer container) {
        // IMPORTANT: the fileName must include the ".toml" extension — Forge uses a custom fileName
        // as-is (it does NOT append the extension), so omitting it makes the config loader fail with
        // "No suitable format" (it can't infer a format from a name with no extension).
        container.addConfig(new ModConfig(ModConfig.Type.COMMON, SPEC, container, "companion.toml"));
    }
}