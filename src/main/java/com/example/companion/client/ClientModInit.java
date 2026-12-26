package com.example.companion.client;

import com.example.companion.CompanionConfigScreen;
import net.minecraftforge.client.ConfigScreenHandler;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * Client-only initialization, isolated in its own class so the shared {@code CompanionMod}
 * constructor never references client classes (like {@code Screen}) in a way the dedicated-server
 * dist cleaner would reject. This class is ONLY loaded/invoked on the client side.
 */
public final class ClientModInit {
    private ClientModInit() {}

    /**
     * Registers the mod's config screen (the mods-screen Config button) and the client-side
     * renderers. Must only be called on the client.
     */
    public static void init(final FMLJavaModLoadingContext context) {
        // Forge 26.4 ships no built-in config screen: the mods-screen Config button only becomes
        // clickable when the mod registers a ConfigScreenFactory extension point (otherwise it
        // stays greyed out). Register our own settings screen.
        context.getContainer().registerExtensionPoint(
            ConfigScreenHandler.ConfigScreenFactory.class,
            () -> new ConfigScreenHandler.ConfigScreenFactory(modsScreen -> new CompanionConfigScreen(modsScreen))
        );

        // Entity renderer for the companion brain (no-op; the Mannequin face is what renders).
        CompanionMobRenderer.init();

        // Overhead speech-bubble renderer for companion speech.
        CompanionSpeechBubbles.init();

        // Animated "Thinking..." bubble shown while the companion's LLM is processing.
        com.example.companion.client.tts.ThinkingBubble.init();

        // Push-to-talk speech-to-text (only active when enabled in config).
        com.example.companion.client.stt.SttClientEvents.init();
        // On-screen "listening" indicator (red XP-style bar + live partial text) while holding the key.
        com.example.companion.client.stt.SttIndicator.init();
        // If voice input is enabled, kick off the one-time download of the Vosk libs + model.
        com.example.companion.client.stt.SttController.prefetchIfEnabled();
        // Opt-in macOS launcher patch (adds mic usage description + strips signature) so the
        // launcher can prompt for microphone access. Off by default; see the config warning.
        com.example.companion.client.tts.MacMicPatcher.patchIfEnabled();
    }
}