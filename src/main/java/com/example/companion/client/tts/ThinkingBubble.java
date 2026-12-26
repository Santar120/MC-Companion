package com.example.companion.client.tts;

import java.util.HashSet;
import java.util.Set;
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
 * Renders an animated "Thinking..." bubble above a companion while its LLM is processing a response.
 * The dots cycle (Thinking. → Thinking.. → Thinking... → back to Thinking.) so it looks alive, and
 * the bubble disappears when the companion stops thinking (the real response bubble takes over).
 *
 * <p>Driven by thinking-state packets from the server (see {@code CompanionSpeechPacket.Thinking}).
 * Rendered as a Forge GUI overlay layer, like the speech bubbles.</p>
 */
@OnlyIn(Dist.CLIENT)
public final class ThinkingBubble {
    private static final Logger LOGGER = LoggerFactory.getLogger(ThinkingBubble.class);

    /** Companions currently thinking (shown with the animated bubble). */
    private static final Set<UUID> THINKING = new HashSet<>();
    private static boolean registered = false;

    /** How often the dots advance (ms). */
    private static final long DOT_INTERVAL_MS = 400;

    private ThinkingBubble() {}

    /** Registers the overlay layer once (call from the client mod constructor). */
    public static void init() {
        if (registered) {
            return;
        }
        registered = true;
        AddGuiOverlayLayersEvent.BUS.addListener(event -> {
            event.getLayeredDraw().add(Identifier.withDefaultNamespace("companion_thinking_bubble"), new ThinkingLayer());
            LOGGER.info("Companion thinking bubble initialized");
        });
    }

    /** Called when a companion's thinking state changes (from the server packet). */
    public static void onThinking(final UUID entityId, final boolean thinking) {
        synchronized (THINKING) {
            if (thinking) {
                THINKING.add(entityId);
            } else {
                THINKING.remove(entityId);
            }
        }
    }

    /** The overlay layer that draws the thinking bubble each frame. */
    private static final class ThinkingLayer implements ForgeLayer {
        @Override
        public void extract(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {
            final Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) {
                return;
            }
            final GameRenderer renderer = mc.gameRenderer;

            // Number of dots (0..3) based on elapsed time, cycling.
            final int dotCount = (int) ((System.currentTimeMillis() / DOT_INTERVAL_MS) % 4);
            final String text = "Thinking" + ".".repeat(dotCount);

            synchronized (THINKING) {
                for (final UUID entityId : THINKING) {
                    final Entity entity = mc.level.getEntity(entityId);
                    if (entity == null) {
                        THINKING.remove(entityId); // entity gone
                        continue;
                    }
                    // Project a point above the entity's head (clear of the name tag, which sits right
                    // above the head) so the thinking bubble doesn't overlap it. +0.9 keeps it just
                    // above the name tag without floating too high.
                    final Vec3 headPos = entity.position().add(0.0, entity.getBbHeight() + 0.9, 0.0);
                    final Vec3 screen = renderer.projectPointToScreen(headPos);
                    if (screen.z > 1.0) {
                        continue; // Behind the camera.
                    }
                    final int screenX = (int) ((screen.x * 0.5 + 0.5) * graphics.guiWidth());
                    final int screenY = (int) ((1.0 - (screen.y * 0.5 + 0.5)) * graphics.guiHeight());
                    if (screenX < -400 || screenX > graphics.guiWidth() + 400
                        || screenY < -100 || screenY > graphics.guiHeight() + 100) {
                        continue; // Off-screen.
                    }
                    drawThinkingBubble(graphics, mc.font, text, screenX, screenY);
                }
            }
        }

        /** Draws the thinking bubble centered at (centerX, bottomY). */
        private void drawThinkingBubble(final GuiGraphicsExtractor graphics, final Font font,
                                        final String text, final int centerX, final int bottomY) {
            final int lineHeight = 9;
            final int padding = 3;
            final int textWidth = font.width(text);
            final int boxWidth = textWidth + padding * 2;
            final int boxHeight = lineHeight + padding * 2;
            final int boxX = centerX - boxWidth / 2;
            final int boxY = bottomY - boxHeight;

            // Border, then a dark fill (high contrast so the text pops).
            graphics.fill(boxX - 1, boxY - 1, boxX + boxWidth + 1, boxY + boxHeight + 1, 0xE02A3038);
            graphics.fill(boxX, boxY, boxX + boxWidth, boxY + boxHeight, 0xE00A0E12);

            // The thinking text — bright WHITE with a dark shadow behind it for max readability.
            // NOTE: Minecraft colors are ARGB, so white must be 0xFFFFFFFF (fully opaque), not 0xFFFFFF
            // (which is alpha=0 = transparent and would be invisible).
            final int textX = centerX - textWidth / 2;
            final int textY = boxY + padding;
            // Shadow (offset down-right) so the text is readable over any background.
            graphics.text(font, text, textX + 1, textY + 1, 0xE0000000);
            graphics.text(font, text, textX, textY, 0xFFFFFFFF);

            // Little tail pointing down at the companion.
            final int tailY = boxY + boxHeight;
            graphics.fill(centerX - 2, tailY, centerX + 2, tailY + 2, 0xC03A4048);
        }
    }
}