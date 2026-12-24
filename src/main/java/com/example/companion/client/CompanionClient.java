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

    /** Called on the client main thread when a companion speech packet arrives. */
    public static void onSpeech(final UUID entityId, final String message) {
        CompanionSpeechBubbles.onSpeech(entityId, message);
    }

    /**
     * Called on the client main thread when the server asks for a screenshot (the companion's
     * {@code sight} tool). Captures the current game view, encodes it as a base64 PNG, and sends it
     * back to the server.
     *
     * <p>Note: this captures the player's current view (the main render target), which is a
     * practical proxy for the companion's surroundings since the companion is usually near the
     * player. A true companion-POV render would require a custom render pass.</p>
     */
    public static void onSightRequest(final UUID requestId, final UUID companionId) {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.gameRenderer == null) {
            LOGGER.debug("Sight request ignored: not in a world");
            return;
        }
        try {
            // Capture the main render target into a NativeImage, then encode it as a PNG.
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

                    // Send the screenshot back to the server on the main thread.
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
}