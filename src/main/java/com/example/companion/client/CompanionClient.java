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

    /**
     * The maximum size (raw bytes) of the compressed screenshot. The vanilla serverbound
     * {@code custom_payload} packet has a hard limit of 32,767 bytes
     * ({@code ServerboundCustomPayloadPacket.MAX_PAYLOAD_SIZE}); exceeding it makes the server fail
     * to decode the packet and kicks the player. The image is base64-encoded on the wire (which
     * expands it by ~4/3) plus a 16-byte request UUID, so we keep the raw image well under the limit
     * (22KB raw → ~29KB base64 + UUID, safely under 32,767).
     */
    private static final int MAX_IMAGE_BYTES = 22_000;
    /** Longest edge (px) the screenshot is downscaled to before encoding. */
    private static final int MAX_IMAGE_DIMENSION = 512;

    /** Captures the main render target, downscales + compresses it, and sends it to the server. */
    private static void captureAndSend(final Minecraft minecraft, final UUID requestId) {
        try {
            Screenshot.takeScreenshot(minecraft.gameRenderer.mainRenderTarget(), nativeImage -> {
                try {
                    final java.awt.image.BufferedImage buffered =
                        new java.awt.image.BufferedImage(nativeImage.getWidth(), nativeImage.getHeight(),
                            java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    final int[] pixels = nativeImage.getPixels();
                    buffered.setRGB(0, 0, nativeImage.getWidth(), nativeImage.getHeight(), pixels, 0, nativeImage.getWidth());

                    // Downscale + JPEG-compress to fit under the serverbound custom-payload limit
                    // (32KB). A full-resolution PNG is many megabytes and would crash the server.
                    final byte[] imageBytes = compressToFit(buffered);
                    if (imageBytes == null) {
                        LOGGER.warn("Sight screenshot could not be compressed under {} bytes — skipping",
                            MAX_IMAGE_BYTES);
                        return;
                    }
                    final String base64 = com.example.companion.network.SightManager.encode(imageBytes);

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
     * Downscales the image (longest edge to {@link #MAX_IMAGE_DIMENSION}) and JPEG-compresses it,
     * lowering quality until the result fits under {@link #MAX_IMAGE_BYTES}. Returns the encoded
     * JPEG bytes, or null if it still can't fit (shouldn't happen at these settings).
     */
    private static byte[] compressToFit(final java.awt.image.BufferedImage source) {
        final java.util.Iterator<javax.imageio.ImageWriter> writers =
            ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            return null;
        }
        final javax.imageio.ImageWriter writer = writers.next();
        try {
            final javax.imageio.ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);

            // Start at the target dimension (capped) and shrink the longest edge until the JPEG fits.
            // At each size, try progressively lower quality. (JPEG, not PNG: far smaller for photos,
            // and the LLM vision doesn't need lossless.)
            int longest = Math.min(MAX_IMAGE_DIMENSION,
                Math.max(source.getWidth(), source.getHeight()));
            while (longest >= 64) {
                final double scale = (double) longest / Math.max(source.getWidth(), source.getHeight());
                final int w = Math.max(1, (int) (source.getWidth() * scale));
                final int h = Math.max(1, (int) (source.getHeight() * scale));
                final java.awt.image.BufferedImage rgb = new java.awt.image.BufferedImage(
                    w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
                final java.awt.Graphics2D g = rgb.createGraphics();
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(source, 0, 0, w, h, null);
                g.dispose();

                for (float quality = 0.8F; quality >= 0.1F; quality -= 0.1F) {
                    param.setCompressionQuality(quality);
                    final byte[] bytes = writeJpeg(writer, param, rgb);
                    if (bytes != null && bytes.length <= MAX_IMAGE_BYTES) {
                        return bytes;
                    }
                }
                // Didn't fit at this size — shrink the longest edge and retry.
                longest = (int) (longest * 0.75);
            }
            return null;
        } finally {
            writer.dispose();
        }
    }

    /** Writes the image as a JPEG at the writer's current compression quality, or null on failure. */
    private static byte[] writeJpeg(final javax.imageio.ImageWriter writer,
                                    final javax.imageio.ImageWriteParam param,
                                    final java.awt.image.BufferedImage image) {
        try (final ByteArrayOutputStream out = new ByteArrayOutputStream();
             final javax.imageio.stream.ImageOutputStream ios =
                 javax.imageio.ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.write(null, new javax.imageio.IIOImage(image, null, null), param);
            return out.toByteArray();
        } catch (final java.io.IOException e) {
            LOGGER.warn("Failed to JPEG-encode sight screenshot", e);
            return null;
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