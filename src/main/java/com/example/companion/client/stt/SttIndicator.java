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
            final Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) {
                return;
            }

            // Show the pending-review preview (message + countdown) when a message is queued.
            final String pending = SttController.getPendingMessage();
            if (pending != null && !pending.isBlank()) {
                drawPendingPreview(graphics, mc, pending);
                if (LOGGER.isDebugEnabled()) {
                    LOGGER.debug("STT: drawing pending preview: '{}'", pending);
                }
            }

            // The activity bar only shows while actively capturing mic audio (key held).
            if (!MicCapture.isCapturing()) {
                return;
            }

            final int centerX = graphics.guiWidth() / 2;
            // Sit just above where the vanilla XP bar is drawn (bottom of screen, ~3px above hotbar).
            final int barY = graphics.guiHeight() - 22 - ABOVE_XP_OFFSET;
            final int barX = centerX - BAR_WIDTH / 2;

            // 1. Dark background track (like the empty XP bar).
            graphics.fill(barX - 1, barY - 1, barX + BAR_WIDTH + 1, barY + BAR_HEIGHT + 1, 0xC0000000);
            graphics.fill(barX, barY, barX + BAR_WIDTH, barY + BAR_HEIGHT, 0xFF101010);

            // 2. Red fill proportional to recent mic activity (0..1), growing from the CENTER
            //    outward (both directions) like a voice meter, rather than left-to-right.
            final float level = MicCapture.getLevel();
            final int halfFill = (int) ((BAR_WIDTH / 2) * Math.min(1.0f, level));
            if (halfFill > 0) {
                // Gradient from bright red (center) to dark red (edges) for a bit of life.
                graphics.fillGradient(centerX - halfFill, barY, centerX + halfFill, barY + BAR_HEIGHT,
                    0xFFFF2020, 0xFFFF2020);
                // Slightly darker caps at the very edges.
                graphics.fill(centerX - halfFill, barY, centerX - halfFill + 1, barY + BAR_HEIGHT, 0xFF8B0000);
                graphics.fill(centerX + halfFill - 1, barY, centerX + halfFill, barY + BAR_HEIGHT, 0xFF8B0000);
            }

            // 3. Live partial transcription text above the bar (if anything recognized yet). Show
            //    just the clean text (no quotes/ellipsis clutter).
            final String partial = VoskRuntime.getPartialText();
            if (partial != null && !partial.isBlank()) {
                final int textY = barY - 12;
                final String text = partial.trim();
                final int textWidth = mc.font.width(text);
                // Shadow-ish backdrop so it's readable over any background.
                graphics.fill(centerX - textWidth / 2 - 3, textY - 2,
                    centerX + textWidth / 2 + 3, textY + 10, 0x90000000);
                graphics.text(mc.font, text, centerX - textWidth / 2, textY, 0xFFFFE0E0);
            }

            // 4. If the mic has been silent for a while AND no audio has EVER been detected during
            //    this capture, show a friendly notice — this means the OS denied mic permission
            //    (silence, not error). Once any audio is detected, the notice never reappears (the
            //    mic is working, even during pauses between words).
            final long silentMs = MicCapture.getSilentDurationMs();
            if (silentMs > 2500 && !MicCapture.isAnyAudioDetected()) {
                drawMicPermissionNotice(graphics, mc, centerX, barY);
            }
        }

        /**
         * Draws a friendly notice explaining that the microphone appears to be blocked by the OS
         * (e.g. macOS denied mic permission). Shown when the mic has been silent for a couple of
         * seconds while the push-to-talk key is held.
         */
        private void drawMicPermissionNotice(final GuiGraphicsExtractor graphics, final Minecraft mc,
                                             final int centerX, final int barY) {
            final String line1 = "No microphone audio detected.";
            final String line2 = "Your OS may have blocked mic access (macOS: the Minecraft";
            final String line3 = "launcher lacks mic permission). Check Privacy & Security.";
            final int lineHeight = 10;
            final int padding = 4;
            final int boxWidth = Math.max(mc.font.width(line1),
                Math.max(mc.font.width(line2), mc.font.width(line3))) + padding * 2;
            final int boxHeight = lineHeight * 3 + padding * 2;
            final int boxY = barY - boxHeight - 16;
            final int boxX = centerX - boxWidth / 2;

            // Border, then translucent dark fill.
            graphics.fill(boxX - 1, boxY - 1, boxX + boxWidth + 1, boxY + boxHeight + 1, 0xC0FFAA00);
            graphics.fill(boxX, boxY, boxX + boxWidth, boxY + boxHeight, 0xC0101418);

            graphics.text(mc.font, line1, centerX - mc.font.width(line1) / 2, boxY + padding, 0xFFFFAA00);
            graphics.text(mc.font, line2, centerX - mc.font.width(line2) / 2, boxY + padding + lineHeight, 0xFFFFFFFF);
            graphics.text(mc.font, line3, centerX - mc.font.width(line3) / 2, boxY + padding + lineHeight * 2, 0xFFFFFFFF);
        }

        /**
         * Draws the pending-review preview: the transcribed message with a countdown, plus a hint
         * that holding the key overwrites it and tapping cancels.
         */
        private void drawPendingPreview(final GuiGraphicsExtractor graphics, final Minecraft mc,
                                        final String pending) {
            final int centerX = graphics.guiWidth() / 2;
            final int seconds = SttController.getPendingSecondsRemaining();

            final String messageLine = pending;
            final String hintLine = "Sending in " + seconds + "s — hold key to redo, tap to cancel";

            final int lineHeight = 11;
            final int padding = 6;
            final int boxWidth = Math.max(mc.font.width(messageLine), mc.font.width(hintLine)) + padding * 2;
            final int boxHeight = lineHeight * 2 + padding * 2;
            // Position above the XP bar area (same region as the activity bar), a bit higher so it's
            // clearly visible.
            final int boxY = graphics.guiHeight() - 22 - ABOVE_XP_OFFSET - boxHeight - 10;
            final int boxX = centerX - boxWidth / 2;

            // Border (bright), then a near-opaque dark fill so the text pops against any background.
            graphics.fill(boxX - 2, boxY - 2, boxX + boxWidth + 2, boxY + boxHeight + 2, 0xE055FF55);
            graphics.fill(boxX, boxY, boxX + boxWidth, boxY + boxHeight, 0xE0101418);

            // Message line (bright white, bold-ish), then hint line (dimmer, with countdown).
            graphics.text(mc.font, messageLine, centerX - mc.font.width(messageLine) / 2,
                boxY + padding, 0xFFFFFF);
            graphics.text(mc.font, hintLine, centerX - mc.font.width(hintLine) / 2,
                boxY + padding + lineHeight, 0xFFAAAAAA);
        }
    }
}