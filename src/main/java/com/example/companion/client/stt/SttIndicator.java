package com.example.companion.client.stt;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.gui.overlay.ForgeLayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The on-screen "listening" indicator shown while the push-to-talk key is held: a red XP-style bar
 * that fills with mic activity (so you can see the mod is hearing you), plus the live partial
 * transcription text above it. Rendered as a Forge GUI overlay layer, just above the vanilla XP bar.
 */
@OnlyIn(Dist.CLIENT)
public final class SttIndicator {
    private static final Logger LOGGER = LoggerFactory.getLogger(SttIndicator.class);

    /** Bar geometry (mirrors the vanilla XP bar: 182 wide, 5 tall, centered). */
    private static final int BAR_WIDTH = 182;
    private static final int BAR_HEIGHT = 5;
    /** How far above the vanilla XP bar position this indicator sits. */
    private static final int ABOVE_XP_OFFSET = 14;

    private static boolean registered = false;

    private SttIndicator() {}

    /** Registers the overlay layer once (call from the client mod constructor). */
    public static void init() {
        if (registered) {
            return;
        }
        registered = true;
        AddGuiOverlayLayersEvent.BUS.addListener(event -> {
            event.getLayeredDraw().add(Identifier.withDefaultNamespace("companion_stt_indicator"), new IndicatorLayer());
            LOGGER.info("Companion STT indicator initialized");
        });
    }

    /** The overlay layer that draws the listening indicator each frame. */
    private static final class IndicatorLayer implements ForgeLayer {
        @Override
        public void extract(final GuiGraphicsExtractor graphics, final DeltaTracker deltaTracker) {
            // Only show while actively capturing mic audio (push-to-talk key held).
            if (!MicCapture.isCapturing()) {
                return;
            }
            final Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) {
                return;
            }

            final int centerX = graphics.guiWidth() / 2;
            // Sit just above where the vanilla XP bar is drawn (bottom of screen, ~3px above hotbar).
            final int barY = graphics.guiHeight() - 22 - ABOVE_XP_OFFSET;
            final int barX = centerX - BAR_WIDTH / 2;

            // 1. Dark background track (like the empty XP bar).
            graphics.fill(barX - 1, barY - 1, barX + BAR_WIDTH + 1, barY + BAR_HEIGHT + 1, 0xC0000000);
            graphics.fill(barX, barY, barX + BAR_WIDTH, barY + BAR_HEIGHT, 0xFF101010);

            // 2. Red fill proportional to recent mic activity (0..1).
            final float level = MicCapture.getLevel();
            final int fillWidth = (int) (BAR_WIDTH * Math.min(1.0f, level));
            if (fillWidth > 0) {
                // Gradient from dark red to bright red for a bit of life.
                graphics.fillGradient(barX, barY, barX + fillWidth, barY + BAR_HEIGHT,
                    0xFF8B0000, 0xFFFF2020);
            }

            // 3. Live partial transcription text above the bar (if anything recognized yet).
            final String partial = VoskRuntime.getPartialText();
            if (partial != null && !partial.isBlank()) {
                final int textY = barY - 12;
                final String text = "\"... " + partial + "\"";
                final int textWidth = mc.font.width(text);
                // Shadow-ish backdrop so it's readable over any background.
                graphics.fill(centerX - textWidth / 2 - 3, textY - 2,
                    centerX + textWidth / 2 + 3, textY + 10, 0x90000000);
                graphics.text(mc.font, text, centerX - textWidth / 2, textY, 0xFFFFE0E0);
            }
        }
    }
}