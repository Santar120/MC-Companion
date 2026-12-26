package com.example.companion.client;

import java.io.ByteArrayOutputStream;
import java.util.UUID;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-side entry point for companion network packets. Forwards speech to the overhead
 * speech-bubble renderer and handles {@code sight} screenshot requests. Kept separate from
 * {@code CompanionSpeechPacket} so the packet class stays side-neutral (it's registered on both
 * server and client) while the client-only handling lives here.
 */
@OnlyIn(Dist.CLIENT)
public final class CompanionClient {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionClient.class);

    private CompanionClient() {}

    /** Called on the client main thread when a companion's thinking state changes. */
    public static void onThinking(final UUID entityId, final boolean thinking) {
        com.example.companion.client.tts.ThinkingBubble.onThinking(entityId, thinking);
    }

    /** Called on the client main thread when a companion speech packet arrives. */
    public static void onSpeech(final UUID entityId, final String message) {
        // If TTS will speak this, defer the bubble until the audio actually starts playing (so the
        // bubble and the voice appear together, instead of the bubble showing seconds early). If TTS
        // is off or won't play, show the bubble immediately.
        final boolean ttsWillPlay = com.example.companion.client.tts.OsTts.willSpeak(message, entityId);
        if (ttsWillPlay) {
            com.example.companion.client.tts.OsTts.speak(message, entityId,
                () -> CompanionSpeechBubbles.onSpeech(entityId, message));
        } else {
            CompanionSpeechBubbles.onSpeech(entityId, message);
            com.example.companion.client.tts.OsTts.speak(message, entityId);
        }
    }

    /**
     * Invalidates the {@code PlayerSkinRenderCache} so entities re-resolve their skins. Used after
     * loading the companion's local skin, so a stale no-skin entry (cached before the skin loaded)
     * doesn't persist and show the default skin. Uses reflection because the cache fields are
     * private with no public invalidate method.
     */
    private static void invalidateSkinRenderCache() {
        try {
            final Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            final net.minecraft.client.renderer.PlayerSkinRenderCache cache = mc.playerSkinRenderCache();
            if (cache == null) {
                return;
            }
            // Clear both LoadingCache fields (renderInfoCache, defaultSkinCache) reflectively.
            for (final java.lang.reflect.Field field :
                    net.minecraft.client.renderer.PlayerSkinRenderCache.class.getDeclaredFields()) {
                if (field.getType().equals(com.google.common.cache.LoadingCache.class)) {
                    field.setAccessible(true);
                    final Object value = field.get(cache);
                    if (value instanceof com.google.common.cache.LoadingCache<?, ?> loadingCache) {
                        loadingCache.invalidateAll();
                    }
                }
            }
            LOGGER.debug("Invalidated PlayerSkinRenderCache after loading companion skin");

            // The ClientMannequin caches its resolved skin in a private `skin` field (getSkin() just
            // returns it), so invalidating the cache alone isn't enough - the entity keeps showing the
            // stale default skin. Force each ClientMannequin to re-resolve by reflectively calling its
            // private updateSkin() (which re-runs skinRenderCache.lookup and picks up the local skin).
            if (mc.level != null) {
                for (final net.minecraft.world.entity.Entity entity : mc.level.entitiesForRendering()) {
                    if (entity instanceof net.minecraft.client.entity.ClientMannequin mannequin) {
                        try {
                            final java.lang.reflect.Method updateSkin =
                                net.minecraft.client.entity.ClientMannequin.class.getDeclaredMethod("updateSkin");
                            updateSkin.setAccessible(true);
                            updateSkin.invoke(mannequin);
                        } catch (final Exception ignored) {
                            // updateSkin may not exist in this MC version; skip.
                        }
                    }
                }
            }
        } catch (final Exception e) {
            LOGGER.warn("Failed to invalidate PlayerSkinRenderCache", e);
        }
    }

    /**
     * Called on the client main thread when the server tells us a companion spawned: load the local
     * custom skin (config/companion/skin.png) as a GPU texture and mark this companion's UUID so the
     * {@code PlayerSkinRenderCacheMixin} swaps its skin to the local texture.
     */
    public static void onLoadSkin(final UUID companionId) {
        // Only load in offline skin mode (online mode uses the username skin from Mojang).
        if (Boolean.FALSE.equals(com.example.companion.CompanionConfig.SKIN_ONLINE.get())) {
            final java.nio.file.Path skinPath = com.example.companion.SkinLoader.getSkinPath();
            if (skinPath != null && java.nio.file.Files.exists(skinPath)) {
                // Detect Steve/Alex from the skin (or use the config override).
                final String model = com.example.companion.SkinLoader.effectiveModel();
                final boolean slim = "alex".equalsIgnoreCase(model);
                final net.minecraft.world.entity.player.PlayerSkin skin =
                    LocalSkinTexture.load(skinPath, slim);
                if (skin != null) {
                    LocalSkinTexture.setCompanionUuid(companionId);
                    LOGGER.info("Loaded local custom skin for companion {}", companionId);
                    // Invalidate the player-skin render cache so the companion re-resolves its skin
                    // with the local texture (otherwise a stale no-skin entry cached before the skin
                    // loaded would persist, showing the default skin).
                    invalidateSkinRenderCache();
                }
            }
        }
    }

    /** How long (ms) to wait after switching the camera so the renderer produces a POV frame. */
    private static final long POV_SETTLE_MS = 120;

    /**
     * Called on the client main thread when the server asks for a screenshot (the companion's
     * {@code sight} tool). Captures a <b>true companion-POV</b> image: it temporarily points the
     * game's camera at the companion's brain (so the world renders from the companion's eyes),
     * waits for a frame to render, captures the framebuffer, sends it back, and restores the
     * player's camera.
     *
     * <p>This uses the game's own render pipeline via {@link Minecraft#setCameraEntity}, so it's
     * safe (no manual matrix math) and gives a genuine first-person view from the companion.</p>
     */
    public static void onSightRequest(final UUID requestId, final UUID companionId) {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.gameRenderer == null) {
            LOGGER.debug("Sight request ignored: not in a world");
            return;
        }

        // Find the companion's brain (CompanionMob) to use as the camera entity. The brain carries
        // the companion's position and movement rotation. Fall back to the face if no brain.
        final net.minecraft.world.entity.Entity cameraEntity = findCompanionCameraEntity(minecraft, companionId);
        if (cameraEntity == null) {
            LOGGER.debug("Sight request ignored: companion {} not found on client", companionId);
            return;
        }

        final net.minecraft.world.entity.Entity previousCamera = minecraft.getCameraEntity();
        try {
            // Point the camera at the companion so the next frames render from its POV.
            minecraft.setCameraEntity(cameraEntity);

            // Wait for the renderer to produce a frame from the new camera, then capture on the
            // main thread. A short real-time delay lets several frames render.
            java.util.concurrent.CompletableFuture.delayedExecutor(POV_SETTLE_MS,
                    java.util.concurrent.TimeUnit.MILLISECONDS)
                .execute(() -> minecraft.execute(() -> {
                    try {
                        captureAndSend(minecraft, requestId);
                    } finally {
                        // Restore the player's camera.
                        minecraft.setCameraEntity(previousCamera);
                    }
                }));
        } catch (final Exception e) {
            LOGGER.error("Failed to capture companion-POV screenshot", e);
            minecraft.setCameraEntity(previousCamera);
        }
    }

    /** Captures the main render target, encodes it as a base64 PNG, and sends it to the server. */
    private static void captureAndSend(final Minecraft minecraft, final UUID requestId) {
        try {
            Screenshot.takeScreenshot(minecraft.gameRenderer.mainRenderTarget(), nativeImage -> {
                try {
                    final java.awt.image.BufferedImage buffered =
                        new java.awt.image.BufferedImage(nativeImage.getWidth(), nativeImage.getHeight(),
                            java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    final int[] pixels = nativeImage.getPixels();
                    buffered.setRGB(0, 0, nativeImage.getWidth(), nativeImage.getHeight(), pixels, 0, nativeImage.getWidth());

                    final ByteArrayOutputStream out = new ByteArrayOutputStream();
                    ImageIO.write(buffered, "png", out);
                    final String base64 = com.example.companion.network.SightManager.encode(out.toByteArray());

                    minecraft.execute(() ->
                        com.example.companion.network.CompanionSpeechPacket.sendSightResponse(requestId, base64));
                } catch (final Exception e) {
                    LOGGER.error("Failed to encode sight screenshot", e);
                }
            });
        } catch (final Exception e) {
            LOGGER.error("Failed to capture sight screenshot", e);
        }
    }

    /**
     * Finds the entity to use as the companion's camera: its brain (CompanionMob, which carries the
     * movement rotation) if present, otherwise the visible face (Mannequin).
     */
    private static net.minecraft.world.entity.Entity findCompanionCameraEntity(final Minecraft minecraft,
                                                                               final UUID companionId) {
        if (minecraft.level == null) {
            return null;
        }
        // Prefer the brain (CompanionMob) — it has the companion's movement rotation.
        for (final net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof com.example.companion.CompanionMob brain
                    && companionId.equals(brain.getLinkedMannequinUuid())) {
                return brain;
            }
        }
        // Fall back to the face (Mannequin) if no brain is loaded.
        return minecraft.level.getEntity(companionId);
    }
}