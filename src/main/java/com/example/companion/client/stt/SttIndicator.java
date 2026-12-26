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
    /** Max width (px) for transcription text before it wraps onto multiple lines. */
    private static final int MAX_TEXT_WIDTH = 220;

    /**
     * The vertical position of the transcription text block's bottom, as a fraction of the screen
     * height (0=top, 1=bottom). Read from the config (STT_TEXT_POSITION, a percent) so the user can
     * tune it; falls back to 0.72 if the config is unavailable.
     */
    private static float textBottomFraction() {
        try {
            final Integer pct = com.example.companion.CompanionConfig.STT_TEXT_POSITION.get();
            if (pct != null) {
                return pct / 100.0f;
            }
        } catch (final Exception ignored) {
            // Config not loaded yet — fall back to the default.
        }
        return 0.72f;
    }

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

            final int centerX = graphics.guiWidth() / 2;
            // Sit just above where the vanilla XP bar is drawn (bottom of screen, ~3px above hotbar).
            final int barY = graphics.guiHeight() - 22 - ABOVE_XP_OFFSET;

            // The text to show: the live partial while capturing, or the pending message during the
            // review countdown (so the words stay visible until the message is sent/cancelled).
            final boolean capturing = MicCapture.isCapturing();
            final String pending = SttController.getPendingMessage();
            final boolean pendingActive = pending != null && !pending.isBlank();
            final String displayText;
            if (capturing) {
                displayText = VoskRuntime.getPartialText();
            } else if (pendingActive) {
                displayText = pending;
            } else {
                displayText = null;
            }

            // Draw the transcription text (live or pending) above the bar area.
            if (displayText != null && !displayText.isBlank()) {
                drawTranscriptionText(graphics, mc, centerX, barY, displayText.trim());
            }

            // During the review countdown, show a simple timer line just below the text block (no big
            // box — the words above are the message). Clears when the message is sent or cancelled.
            if (pendingActive && !capturing) {
                final int seconds = SttController.getPendingSecondsRemaining();
                final String timerLine = "Sending in " + seconds + "s — hold key to redo, tap to cancel";
                // Sit just below the text block's bottom (same percentage anchor as the text).
                final int timerY = (int) (graphics.guiHeight() * textBottomFraction()) + 4;
                graphics.text(mc.font, timerLine, centerX - mc.font.width(timerLine) / 2, timerY, 0xFFAAAAAA);
            }

            // The red activity bar only shows while actively capturing mic audio (key held).
            if (!capturing) {
                return;
            }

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
         * Draws the transcription text (the live partial while speaking, or the pending message
         * during the review countdown). Wraps long text onto multiple lines and positions the block
         * at a fixed PERCENTAGE of the screen height (well above the hotbar/XP area) so it never
         * overlaps the hotbar regardless of screen size. The block's BOTTOM sits at
         * configured percentage of the screen height and grows upward as it wraps.
         */
        private void drawTranscriptionText(final GuiGraphicsExtractor graphics, final Minecraft mc,
                                           final int centerX, final int barY, final String text) {
            final java.util.List<String> lines = wrapText(mc.font, text, MAX_TEXT_WIDTH);
            final int lineHeight = 10;
            final int totalHeight = lines.size() * lineHeight;
            // Position the block's bottom at a fixed percentage of the screen height (comfortably
            // above the hotbar/XP area), instead of anchoring to the bar near the bottom.
            final int bottomY = (int) (graphics.guiHeight() * textBottomFraction());
            int textY = bottomY - totalHeight;
            // Backdrop sized to the widest line.
            int maxWidth = 0;
            for (final String line : lines) {
                maxWidth = Math.max(maxWidth, mc.font.width(line));
            }
            graphics.fill(centerX - maxWidth / 2 - 3, textY - 2,
                centerX + maxWidth / 2 + 3, textY + totalHeight + 2, 0x90000000);
            for (final String line : lines) {
                graphics.text(mc.font, line, centerX - mc.font.width(line) / 2, textY, 0xFFFFE0E0);
                textY += lineHeight;
            }
        }
    }

    /**
     * Wraps text into lines no wider than {@code maxWidth} pixels, breaking on spaces. Returns a
     * list of lines (at least one). Used so long transcriptions wrap onto multiple lines instead of
     * running off the screen as a single line.
     */
    private static java.util.List<String> wrapText(final net.minecraft.client.gui.Font font,
                                                   final String text, final int maxWidth) {
        final java.util.List<String> lines = new java.util.ArrayList<>();
        if (text == null || text.isEmpty()) {
            lines.add("");
            return lines;
        }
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