package com.example.companion.client;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.gui.overlay.ForgeLayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Client-side overhead speech bubbles for the companion. When the companion "says" something (the
 * {@code say} tool), the server broadcasts it to nearby players; instead of (or in addition to)
 * spamming chat, the message is shown in a bubble floating above the companion's head, like a
 * villager's speech.
 *
 * <p>Bubbles are rendered as a Forge GUI overlay layer ({@link ForgeLayer}), which runs every frame
 * on the client. Each frame, every tracked bubble's world position is projected to screen space and
 * drawn as a text box above the entity. Bubbles fade out and are removed a few seconds after they
 * appear.</p>
 */
@OnlyIn(Dist.CLIENT)
public final class CompanionSpeechBubbles {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionSpeechBubbles.class);

    /** How long a bubble stays visible (milliseconds). */
    private static final long BUBBLE_LIFETIME_MS = 6000;
    /** How long the bubble fades out (the last portion of its life). */
    private static final long FADE_MS = 1200;
    /** Maximum characters shown per line before wrapping. */
    private static final int MAX_LINE_WIDTH = 180;
    /**
     * Distance-based fade factor (1.0 = fully visible, 0.0 = invisible). Full opacity within the
     * configured fade-near distance, fading linearly to invisible by the configured fade-far
     * distance, so the bubble is "quieter" as the companion gets farther away. The distances are
     * configurable (so each player can find their sweet spot); falls back to 6/24 if unavailable.
     */
    private static float distanceFadeFactor(final double distance) {
        double near = 6.0;
        double far = 24.0;
        try {
            near = com.example.companion.CompanionConfig.SPEECH_BUBBLE_FADE_NEAR.get();
            far = com.example.companion.CompanionConfig.SPEECH_BUBBLE_FADE_FAR.get();
        } catch (final Exception ignored) {
            // Config not loaded — use defaults.
        }
        if (far <= near) {
            far = near + 1.0; // avoid divide-by-zero / inverted range
        }
        if (distance <= near) {
            return 1.0f;
        }
        if (distance >= far) {
            return 0.0f;
        }
        return (float) ((far - distance) / (far - near));
    }

    /** One floating bubble: an entity, its message, and when it was shown. */
    private static final class Bubble {
        final UUID entityId;
        final String message;
        final long shownAt;

        Bubble(final UUID entityId, final String message, final long shownAt) {
            this.entityId = entityId;
            this.message = message;
            this.shownAt = shownAt;
        }
    }

    /** Active bubbles, newest last. */
    private static final List<Bubble> BUBBLES = new ArrayList<>();
    private static boolean registered = false;

    private CompanionSpeechBubbles() {}

    /** Registers the overlay layer once (call from the client mod constructor). */
    public static void init() {
        if (registered) {
            return;
        }
        registered = true;
        AddGuiOverlayLayersEvent.BUS.addListener(event -> {
            // Add our bubble layer to the vanilla HUD stack so it renders over the world but under
            // GUI screens.
            event.getLayeredDraw().add(Identifier.withDefaultNamespace("companion_speech_bubbles"), new BubbleLayer());
            LOGGER.info("Companion speech bubbles initialized");
        });
    }

    /** Called (client-side) when a nearby player receives a companion speech broadcast. */
    public static void onSpeech(final UUID entityId, final String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        synchronized (BUBBLES) {
            // Replace any existing bubble from the same entity so rapid speech doesn't stack.
            BUBBLES.removeIf(b -> b.entityId.equals(entityId));
            BUBBLES.add(new Bubble(entityId, message, System.currentTimeMillis()));
        }
    }

    /** The overlay layer that draws the bubbles each frame. */
    private static final class BubbleLayer implements ForgeLayer {
        @Override
        public void extract(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {
            final Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player == null || minecraft.level == null) {
                return; // Not in a world.
            }
            final GameRenderer renderer = minecraft.gameRenderer;
            final long now = System.currentTimeMillis();

            synchronized (BUBBLES) {
                BUBBLES.removeIf(b -> now - b.shownAt > BUBBLE_LIFETIME_MS);
                for (final Bubble bubble : BUBBLES) {
                    final Entity entity = minecraft.level.getEntity(bubble.entityId);
                    if (entity == null) {
                        continue; // Entity gone; the lifetime sweep will remove it.
                    }

                    // Project the point just above the entity's head to screen space.
                    final Vec3 headPos = entity.position().add(0.0, entity.getBbHeight() + 0.5, 0.0);
                    final Vec3 screen = renderer.projectPointToScreen(headPos);
                    // projectPointToScreen returns NDC: x/y in [-1,1], z > 1 means behind the camera.
                    if (screen.z > 1.0) {
                        continue; // Behind the camera.
                    }
                    final int screenX = (int) ((screen.x * 0.5 + 0.5) * graphics.guiWidth());
                    final int screenY = (int) ((1.0 - (screen.y * 0.5 + 0.5)) * graphics.guiHeight());
                    if (screenX < -400 || screenX > graphics.guiWidth() + 400
                        || screenY < -100 || screenY > graphics.guiHeight() + 100) {
                        continue; // Off-screen.
                    }

                    // Distance-based fade: the bubble is fully visible up close and fades out as the
                    // companion gets farther away (so it's "quieter" at a distance, per the player).
                    final double distance = minecraft.player.position().distanceTo(entity.position());
                    final float distanceFade = distanceFadeFactor(distance);
                    drawBubble(graphics, minecraft.font, bubble, screenX, screenY, now, distanceFade);
                }
            }
        }

        /** Draws one bubble centered at (centerX, bottomY). */
        private void drawBubble(final GuiGraphicsExtractor graphics, final Font font,
                                final Bubble bubble, final int centerX, final int bottomY, final long now,
                                final float distanceFade) {
            final long age = now - bubble.shownAt;
            // Fade alpha: full opacity, then fade out over the last FADE_MS.
            int alpha = 255;
            if (age > BUBBLE_LIFETIME_MS - FADE_MS) {
                final float fadeProgress = (float) (age - (BUBBLE_LIFETIME_MS - FADE_MS)) / FADE_MS;
                alpha = (int) (255 * (1.0f - Math.min(1.0f, fadeProgress)));
            }
            // Apply the distance fade (1.0 up close, fading toward 0 at range) on top of the lifetime fade.
            alpha = (int) (alpha * Math.max(0.0f, Math.min(1.0f, distanceFade)));
            if (alpha <= 8) {
                return; // Effectively invisible — skip drawing.
            }
            final int bgColor = (alpha << 24) | 0x101418; // near-black, translucent
            final int textColor = (alpha << 24) | 0xFFFFFF;
            final int borderColor = (alpha << 24) | 0x3A4048;

            // Wrap the message into lines.
            final List<String> lines = wrap(font, bubble.message, MAX_LINE_WIDTH);
            final int lineHeight = 9;
            final int padding = 3;
            int maxWidth = 0;
            for (final String line : lines) {
                maxWidth = Math.max(maxWidth, font.width(line));
            }
            final int boxWidth = maxWidth + padding * 2;
            final int boxHeight = lines.size() * lineHeight + padding * 2;
            final int boxX = centerX - boxWidth / 2;
            final int boxY = bottomY - boxHeight;

            // Border, then fill.
            graphics.fill(boxX - 1, boxY - 1, boxX + boxWidth + 1, boxY + boxHeight + 1, borderColor);
            graphics.fill(boxX, boxY, boxX + boxWidth, boxY + boxHeight, bgColor);

            // Text.
            int textY = boxY + padding;
            for (final String line : lines) {
                graphics.text(font, line, centerX - font.width(line) / 2, textY, textColor);
                textY += lineHeight;
            }

            // Little tail pointing down at the companion.
            final int tailY = boxY + boxHeight;
            graphics.fill(centerX - 2, tailY, centerX + 2, tailY + 2, borderColor);
        }

        /** Wraps text into lines no wider than maxWidth pixels. */
        private static List<String> wrap(final Font font, final String text, final int maxWidth) {
            final List<String> lines = new ArrayList<>();
            final String[] words = text.split(" ");
            final StringBuilder current = new StringBuilder();
            for (final String word : words) {
                final String candidate = current.isEmpty() ? word : current + " " + word;
                if (font.width(candidate) > maxWidth && !current.isEmpty()) {
                    lines.add(current.toString());
                    current.setLength(0);
                    current.append(word);
                } else {
                    current.setLength(0);
                    current.append(candidate);
                }
            }
            if (!current.isEmpty()) {
                lines.add(current.toString());
            }
            return lines;
        }
    }
}