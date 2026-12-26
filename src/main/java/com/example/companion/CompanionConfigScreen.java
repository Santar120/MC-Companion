package com.example.companion;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * The in-game settings screen for Companion (title screen → Mods → Companion → Config, or the
 * pause menu). Forge 26.4 ships no built-in config screen, so this mod provides its own and
 * registers it via the {@code ConfigScreenHandler.ConfigScreenFactory} extension point — without
 * that registration the mods-screen Config button stays greyed out.
 *
 * <p>Editing a field and clicking Done writes the values into the Forge config
 * ({@code companion.toml}) and closes.</p>
 */
@OnlyIn(Dist.CLIENT)
public final class CompanionConfigScreen extends Screen {
    private static final int ROW_HEIGHT = 20; // vertical space per field row
    private static final int MIN_LABEL_WIDTH = 150; // minimum left column width
    private static final int MIN_FIELD_WIDTH = 170; // minimum right column width
    private static final int FIELD_HEIGHT = 16;
    private static final int COL_GAP = 8; // gap between label column and field column
    /** Horizontal margin kept on each side so the table never touches the screen edges. */
    private static final int SIDE_MARGIN = 16;

    // Dynamic widths, computed in init() from the screen width (with the MIN_* as floors). These
    // stretch the table to fill wider screens so long disclaimer text isn't cut off.
    private int labelWidth = MIN_LABEL_WIDTH;
    private int fieldWidth = MIN_FIELD_WIDTH;

    private static final int LABEL_COLOR = 0xC0C0C0; // light grey
    private static final int SECTION_COLOR = 0x55FF55; // green

    private final Screen parent;

    // ---- Widgets ----
    private EditBox baseUrlBox;
    private EditBox apiKeyBox;
    private EditBox modelBox;
    private EditBox maxTokensBox;
    private EditBox requestTimeoutBox;
    private EditBox contextWindowBox;
    private Checkbox speechBubblesBox;
    private EditBox bubbleRangeBox;
    private EditBox bubbleFadeNearBox;
    private EditBox bubbleFadeFarBox;
    private Checkbox ttsBox;
    private EditBox ttsVoiceBox;
    private Checkbox ttsSpatialBox;
    private Checkbox ttsPatchLauncherBox;
    private Checkbox debugTicksBox;
    private EditBox turnPacingBox;

    // ---- Page 2 (Spawn) widgets ----
    private Checkbox autoSpawnBox;
    private EditBox spawnNameBox;
    private EditBox spawnPersonalityBox;

    // ---- Page 3 (Skin) widgets ----
    private Checkbox skinOnlineBox;
    private EditBox skinUsernameBox;
    private EditBox skinModelBox;

    private Checkbox sttEnabledBox;
    private EditBox sttLanguageBox;
    private EditBox sttKeyBox;
    private Button sttModelSizeButton;
    private Checkbox sttDelaySendBox;
    private EditBox sttDelaySecondsBox;
    private EditBox sttTextPositionBox;
    private Button sttDownloadButton;
    private StringWidget sttDownloadStatusWidget;
    private String sttDownloadStatusMessage = "";

    /** Which page is currently shown: 0 = Settings, 1 = Spawn, 2 = Skin, 3 = Voice. */
    private int page = 0;

    public CompanionConfigScreen(final Screen parent) {
        super(Component.literal("Companion Settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        // Compute dynamic column widths from the screen width, with the MIN_* values as floors. On
        // wider screens the table stretches to fill the space (minus side margins) so long disclaimer
        // text isn't cut off; on narrow screens it falls back to the minimums.
        final int available = this.width - (SIDE_MARGIN * 2);
        // Give the label column a fixed minimum and let the field column take the remaining space.
        this.labelWidth = MIN_LABEL_WIDTH;
        this.fieldWidth = Math.max(MIN_FIELD_WIDTH, available - this.labelWidth - COL_GAP);

        // Center the two-column table horizontally.
        final int tableWidth = this.labelWidth + COL_GAP + this.fieldWidth;
        final int tableX = this.width / 2 - tableWidth / 2;
        final int labelX = tableX;
        final int fieldX = tableX + this.labelWidth + COL_GAP;

        if (page == 0) {
            buildSettingsPage(tableX, labelX, fieldX);
        } else if (page == 1) {
            buildSpawnPage(tableX, labelX, fieldX);
        } else if (page == 2) {
            buildSkinPage(tableX, labelX, fieldX);
        } else if (page == 3) {
            buildVoicePage(tableX, labelX, fieldX);
        } else {
            buildMicPatchPage(tableX, labelX, fieldX);
        }
    }

    /** Page 1: LLM connection, behavior, and debug options. */
    private void buildSettingsPage(final int tableX, final int labelX, final int fieldX) {
        int y = 24;

        y = this.section("Connection", tableX, y);
        y = this.row("Server URL", labelX, y, CompanionConfig.BASE_URL.get(), box -> this.baseUrlBox = box, fieldX);
        y = this.row("API Key", labelX, y, CompanionConfig.API_KEY.get(), box -> this.apiKeyBox = box, fieldX);
        y = this.row("Model", labelX, y, CompanionConfig.MODEL.get(), box -> this.modelBox = box, fieldX);

        y = this.section("Behavior", tableX, y);
        y = this.row("Max tokens / step", labelX, y, String.valueOf(CompanionConfig.MAX_TOKENS.get()), box -> this.maxTokensBox = box, fieldX);
        y = this.row("LLM timeout (sec, 15-600)", labelX, y,
            String.valueOf(CompanionConfig.REQUEST_TIMEOUT_SECONDS.get()), box -> this.requestTimeoutBox = box, fieldX);
        y = this.row("Context window (0=auto)", labelX, y, String.valueOf(CompanionConfig.CONTEXT_WINDOW.get()), box -> this.contextWindowBox = box, fieldX);
        y = this.row("Check-in interval (sec)", labelX, y,
            String.valueOf(CompanionConfig.TURN_PACING_TICKS.get() / 20), box -> this.turnPacingBox = box, fieldX);

        y = this.section("Debug", tableX, y);
        this.speechBubblesBox = Checkbox.builder(Component.literal("Speech bubbles (not chat)"), this.font)
            .pos(labelX, y)
            .selected(CompanionConfig.SPEECH_BUBBLES.get())
            .build();
        this.addRenderableWidget(this.speechBubblesBox);
        y += ROW_HEIGHT;

        y = this.row("Bubble range (blocks)", labelX, y,
            String.valueOf(CompanionConfig.SPEECH_BUBBLE_RANGE.get()), box -> this.bubbleRangeBox = box, fieldX);

        y = this.row("Bubble fade near (blocks)", labelX, y,
            String.valueOf(CompanionConfig.SPEECH_BUBBLE_FADE_NEAR.get()), box -> this.bubbleFadeNearBox = box, fieldX);
        y = this.row("Bubble fade far (blocks)", labelX, y,
            String.valueOf(CompanionConfig.SPEECH_BUBBLE_FADE_FAR.get()), box -> this.bubbleFadeFarBox = box, fieldX);

        this.ttsBox = Checkbox.builder(Component.literal("Speak aloud (OS text-to-speech)"), this.font)
            .pos(labelX, y)
            .selected(Boolean.TRUE.equals(CompanionConfig.TTS_ENABLED.get()))
            .build();
        this.addRenderableWidget(this.ttsBox);
        y += ROW_HEIGHT;

        y = this.row("TTS voice (macOS, blank=default)", labelX, y,
            CompanionConfig.TTS_VOICE.get(), box -> this.ttsVoiceBox = box, fieldX);

        this.ttsSpatialBox = Checkbox.builder(Component.literal("Spatial audio (volume/pan by distance)"), this.font)
            .pos(labelX, y)
            .selected(Boolean.TRUE.equals(CompanionConfig.TTS_SPATIAL.get()))
            .build();
        this.addRenderableWidget(this.ttsSpatialBox);
        y += ROW_HEIGHT;

        this.debugTicksBox = Checkbox.builder(Component.literal("Debug ticks in chat"), this.font)
            .pos(labelX, y)
            .selected(CompanionConfig.DEBUG_TICKS.get())
            .build();
        this.addRenderableWidget(this.debugTicksBox);
        y += ROW_HEIGHT + 2;

        this.addFooterButtons(y);
    }

    /** Page 2: companion auto-spawn settings (name + personality + enable toggle). */
    private void buildSpawnPage(final int tableX, final int labelX, final int fieldX) {
        int y = 24;

        y = this.section("Auto-spawn", tableX, y);
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("Spawn the companion automatically when a world loads.")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 14;

        this.autoSpawnBox = Checkbox.builder(Component.literal("Enable auto-spawn"), this.font)
            .pos(labelX, y)
            .selected(Boolean.TRUE.equals(CompanionConfig.AUTO_SPAWN.get()))
            .build();
        this.addRenderableWidget(this.autoSpawnBox);
        y += ROW_HEIGHT;

        y = this.row("Companion name", labelX, y, CompanionConfig.SPAWN_NAME.get(), box -> this.spawnNameBox = box, fieldX);
        y = this.row("Personality", labelX, y, CompanionConfig.SPAWN_PERSONALITY.get(), box -> this.spawnPersonalityBox = box, fieldX);

        this.addFooterButtons(this.height - 24);
    }

    /** Page 3: skin settings (online username skin, or local/default). */
    private void buildSkinPage(final int tableX, final int labelX, final int fieldX) {
        int y = 24;

        y = this.section("Skin", tableX, y);
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("Online mode fetches a real player's skin from Mojang by username.")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 14;

        this.skinOnlineBox = Checkbox.builder(Component.literal("Use online username skin (off = local/default)"), this.font)
            .pos(labelX, y)
            .selected(!Boolean.FALSE.equals(CompanionConfig.SKIN_ONLINE.get()))
            .build();
        this.addRenderableWidget(this.skinOnlineBox);
        y += ROW_HEIGHT;

        y = this.row("Username (skin owner)", labelX, y, CompanionConfig.SKIN_USERNAME.get(), box -> this.skinUsernameBox = box, fieldX);
        y = this.row("Model (auto/steve/alex)", labelX, y, CompanionConfig.SKIN_MODEL.get(), box -> this.skinModelBox = box, fieldX);

        this.addFooterButtons(this.height - 24);
    }

    /** Page 4: voice input (push-to-talk speech-to-text). */
    private void buildVoicePage(final int tableX, final int labelX, final int fieldX) {
        int y = 24;

        y = this.section("Voice input (push-to-talk)", tableX, y);
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("Hold the key to speak; your voice is transcribed offline (Vosk)")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 14;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("and sent to the companion. Enabling auto-downloads the speech files")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 14;

        this.sttEnabledBox = Checkbox.builder(Component.literal("Enable voice input? (requires auto-downloading)"), this.font)
            .pos(labelX, y)
            .selected(Boolean.TRUE.equals(CompanionConfig.STT_ENABLED.get()))
            .build();
        this.addRenderableWidget(this.sttEnabledBox);
        y += ROW_HEIGHT;

        // Small notice for Mac users: the launcher needs a mic-permission patch (own page).
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("macOS users: if the mic returns silence, see the 'Mic Patch' page")
                .withStyle(Style.EMPTY.withColor(0xFFAA00)), this.font));
        y += 12;

        y = this.row("Language (model)", labelX, y, CompanionConfig.STT_LANGUAGE.get(), box -> this.sttLanguageBox = box, fieldX);
        y = this.row("Push-to-talk key", labelX, y, CompanionConfig.STT_KEY.get(), box -> this.sttKeyBox = box, fieldX);

        y = this.section("Model accuracy", tableX, y);
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("small (~40MB, fast) | medium (~130MB) | large (1.5GB+, best).")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("WARNING: medium/large are much larger and use more RAM — only")
                .withStyle(Style.EMPTY.withColor(0xFF5555)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("use them if you need better accuracy. Not every language has them.")
                .withStyle(Style.EMPTY.withColor(0xFF5555)), this.font));
        y += 14;

        // Model size: a cycling toggle button (small -> medium -> large -> small) instead of a text
        // box. Just a label on the left + the button on the right (no empty text box).
        this.addRenderableWidget(new StringWidget(labelX, y + 3, labelWidth, 9,
            Component.literal("Model size").withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        this.sttModelSizeButton = Button.builder(modelSizeButtonLabel(), button -> {
                // Cycle to the next tier and save immediately.
                final String next = nextModelSize(CompanionConfig.STT_MODEL_SIZE.get());
                CompanionConfig.STT_MODEL_SIZE.set(next);
                button.setMessage(modelSizeButtonLabel());
            })
            .bounds(fieldX, y, fieldWidth, 18)
            .build();
        this.addRenderableWidget(this.sttModelSizeButton);
        y += ROW_HEIGHT;

        // "Download model now" button: kicks off the download for the currently-selected tier and
        // shows the status (in progress / downloaded / failed) in a line below.
        this.addRenderableWidget(new StringWidget(labelX, y + 3, labelWidth, 9,
            Component.literal("Download").withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        this.sttDownloadButton = Button.builder(Component.literal("Download model now"), button -> {
                com.example.companion.client.stt.SttController.downloadModelNow();
                this.sttDownloadStatusMessage = com.example.companion.client.stt.SttController.getLastDownloadMessage();
            })
            .bounds(fieldX, y, fieldWidth, 18)
            .build();
        this.addRenderableWidget(this.sttDownloadButton);
        y += ROW_HEIGHT;
        // Status line (updated as the download progresses; refreshed each render via the tick below).
        this.sttDownloadStatusWidget = new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("").withStyle(Style.EMPTY.withColor(0x55FF55)), this.font);
        this.addRenderableWidget(this.sttDownloadStatusWidget);
        y += 12;

        y = this.section("Review before sending", tableX, y);
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("Preview the message before it's sent. Hold the key to redo it,")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("or tap the key once to cancel. Default on, 5 seconds.")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 14;

        this.sttDelaySendBox = Checkbox.builder(Component.literal("Enable review before sending"), this.font)
            .pos(labelX, y)
            .selected(Boolean.TRUE.equals(CompanionConfig.STT_DELAY_SEND.get()))
            .build();
        this.addRenderableWidget(this.sttDelaySendBox);
        y += ROW_HEIGHT;

        y = this.row("Review delay (sec)", labelX, y,
            String.valueOf(CompanionConfig.STT_DELAY_SECONDS.get()), box -> this.sttDelaySecondsBox = box, fieldX);

        y = this.row("Preview text position (%)", labelX, y,
            String.valueOf(CompanionConfig.STT_TEXT_POSITION.get()), box -> this.sttTextPositionBox = box, fieldX);

        this.addFooterButtons(this.height - 24);
    }

    /** Page 5: macOS microphone-permission launcher patch (opt-in, modifies the launcher). */
    private void buildMicPatchPage(final int tableX, final int labelX, final int fieldX) {
        int y = 24;

        y = this.section("macOS Microphone Patch", tableX, y);
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("The official Minecraft Launcher lacks microphone permission, so")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("voice input returns silence on macOS. This patches the launcher so")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("macOS will prompt for mic access. It adds the mic usage description,")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("strips the launcher's signature, and re-signs it ad-hoc.")
                .withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));
        y += 16;

        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("WARNING: this MODIFIES your Minecraft Launcher on disk.")
                .withStyle(Style.EMPTY.withColor(0xFF5555).withBold(true)), this.font));
        y += 14;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("A launcher update undoes the patch — it will NOT auto-re-patch.")
                .withStyle(Style.EMPTY.withColor(0xFF5555)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("To re-patch after an update, toggle this OFF and ON again.")
                .withStyle(Style.EMPTY.withColor(0xFF5555)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("NOTE: after patching, the launcher may ask for your Microsoft")
                .withStyle(Style.EMPTY.withColor(0xFF5555)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("credentials a few times — just click through them all; it works")
                .withStyle(Style.EMPTY.withColor(0xFF5555)), this.font));
        y += 12;
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal("after that. Restart the launcher/game for the patch to take effect.")
                .withStyle(Style.EMPTY.withColor(0xFF5555)), this.font));
        y += 18;

        this.ttsPatchLauncherBox = Checkbox.builder(Component.literal("Patch launcher for mic access (macOS, risky)"), this.font)
            .pos(labelX, y)
            .selected(Boolean.TRUE.equals(CompanionConfig.TTS_PATCH_LAUNCHER.get()))
            .build();
        this.addRenderableWidget(this.ttsPatchLauncherBox);
        y += ROW_HEIGHT;

        this.addFooterButtons(this.height - 24);
    }

    /**
     * Adds the footer buttons (a page-switch button on the left, Done on the right), centered at the
     * bottom. The left button advances to the next page, or goes back when on the last page.
     * Switching pages saves the current page's values first.
     */
    private void addFooterButtons(final int y) {
        final int buttonWidth = 120;
        final int gap = 8;
        final int totalWidth = buttonWidth * 2 + gap;
        final int startX = this.width / 2 - totalWidth / 2;
        final int lastPage = 4; // 0=Settings, 1=Spawn, 2=Skin, 3=Voice, 4=MicPatch

        if (this.page < lastPage) {
            // Advance to the next page.
            final int nextPage = this.page + 1;
            this.addRenderableWidget(Button.builder(Component.literal("Next Page »"), button -> {
                    this.saveCurrentPageValues();
                    this.page = nextPage;
                    this.clearWidgets();
                    this.init();
                })
                .bounds(startX, y, buttonWidth, 18)
                .build());
        } else {
            // On the last page — go back to the first.
            this.addRenderableWidget(Button.builder(Component.literal("« Back"), button -> {
                    this.saveCurrentPageValues();
                    this.page = 0;
                    this.clearWidgets();
                    this.init();
                })
                .bounds(startX, y, buttonWidth, 18)
                .build());
        }

        this.addRenderableWidget(Button.builder(Component.literal("Done"), button -> this.saveAndClose())
            .bounds(startX + buttonWidth + gap, y, buttonWidth, 18)
            .build());
    }

    /** Adds a green section header and returns the y for the next row. */
    private int section(final String title, final int tableX, final int y) {
        this.addRenderableWidget(new StringWidget(tableX, y, labelWidth + fieldWidth, 9,
            Component.literal(title).withStyle(Style.EMPTY.withColor(SECTION_COLOR).withBold(true)), this.font));
        return y + 11;
    }

    /**
     * Adds one field row: a label in the left column and a text box in the right column. Returns
     * the y for the next row.
     */
    private int row(final String label, final int labelX, final int y, final String value,
                    final java.util.function.Consumer<EditBox> capture, final int fieldX) {
        this.addRenderableWidget(new StringWidget(labelX, y + 3, labelWidth, 9,
            Component.literal(label).withStyle(Style.EMPTY.withColor(LABEL_COLOR)), this.font));

        final EditBox box = new EditBox(this.font, fieldX, y, fieldWidth, FIELD_HEIGHT, Component.literal(label));
        // The default max length is 32 chars, which truncates long values like server URLs. Allow
        // plenty of room so nothing gets cut off.
        box.setMaxLength(512);
        box.setValue(value == null ? "" : value);
        this.addRenderableWidget(box);
        capture.accept(box);

        return y + ROW_HEIGHT;
    }

    @Override
    public void extractRenderState(final GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        graphics.centeredText(this.font, Component.literal("Companion Settings"), this.width / 2, 12, 0xFFFFFF);
        // Keep the download-status line in sync with the background download (in progress / done /
        // failed), including a live percentage while downloading.
        if (this.sttDownloadStatusWidget != null && this.page == 3) {
            final com.example.companion.client.stt.SttController.DownloadStatus status =
                com.example.companion.client.stt.SttController.getLastDownloadStatus();
            String message = com.example.companion.client.stt.SttController.getLastDownloadMessage();
            final int color;
            switch (status) {
                case SUCCESS -> { color = 0x55FF55; } // green
                case FAILURE -> { color = 0xFF5555; } // red
                case IN_PROGRESS -> {
                    color = 0xFFAA00; // orange
                    // Append a live percentage while the download is in progress.
                    final double progress = com.example.companion.client.stt.SttDownloader.getDownloadProgress();
                    if (progress >= 0.0) {
                        final int percent = (int) (progress * 100);
                        message = (message == null ? "" : message) + " " + percent + "%";
                    }
                }
                default -> { color = 0xC0C0C0; } // grey
            }
            this.sttDownloadStatusWidget.setMessage(
                Component.literal(message == null ? "" : message).withStyle(Style.EMPTY.withColor(color)));
        }
    }

    /**
     * Writes the widgets of the CURRENT page into the Forge config (without saving to disk yet).
     * Called when switching pages so values aren't lost, and by {@link #saveAndClose()}.
     */
    private void saveCurrentPageValues() {
        if (page == 0) {
            if (this.baseUrlBox != null) {
                CompanionConfig.BASE_URL.set(this.baseUrlBox.getValue());
            }
            if (this.apiKeyBox != null) {
                CompanionConfig.API_KEY.set(this.apiKeyBox.getValue());
            }
            if (this.modelBox != null) {
                CompanionConfig.MODEL.set(this.modelBox.getValue());
            }
            setInt(CompanionConfig.MAX_TOKENS, this.maxTokensBox, 1, 32768);
            setInt(CompanionConfig.REQUEST_TIMEOUT_SECONDS, this.requestTimeoutBox, 15, 600);
            setInt(CompanionConfig.CONTEXT_WINDOW, this.contextWindowBox, 0, 100000000);
            // The box is in seconds; convert to ticks (x20) and clamp to the config range
            // (1s = 20 ticks min, 30min = 36000 ticks max).
            if (this.turnPacingBox != null) {
                try {
                    final int seconds = Integer.parseInt(this.turnPacingBox.getValue().trim());
                    final int ticks = Math.max(20, Math.min(36000, seconds * 20));
                    CompanionConfig.TURN_PACING_TICKS.set(ticks);
                } catch (final NumberFormatException ignored) {
                    // Leave the previous value if the input isn't a valid number.
                }
            }
            if (this.speechBubblesBox != null) {
                CompanionConfig.SPEECH_BUBBLES.set(this.speechBubblesBox.selected());
            }
            setInt(CompanionConfig.SPEECH_BUBBLE_RANGE, this.bubbleRangeBox, 1, 256);
            setInt(CompanionConfig.SPEECH_BUBBLE_FADE_NEAR, this.bubbleFadeNearBox, 1, 128);
            setInt(CompanionConfig.SPEECH_BUBBLE_FADE_FAR, this.bubbleFadeFarBox, 2, 256);
            if (this.ttsBox != null) {
                CompanionConfig.TTS_ENABLED.set(this.ttsBox.selected());
            }
            if (this.ttsVoiceBox != null) {
                CompanionConfig.TTS_VOICE.set(this.ttsVoiceBox.getValue());
            }
            if (this.ttsSpatialBox != null) {
                CompanionConfig.TTS_SPATIAL.set(this.ttsSpatialBox.selected());
            }
            if (this.ttsPatchLauncherBox != null) {
                CompanionConfig.TTS_PATCH_LAUNCHER.set(this.ttsPatchLauncherBox.selected());
            }
            if (this.debugTicksBox != null) {
                CompanionConfig.DEBUG_TICKS.set(this.debugTicksBox.selected());
            }
        } else if (page == 1) {
            if (this.autoSpawnBox != null) {
                CompanionConfig.AUTO_SPAWN.set(this.autoSpawnBox.selected());
            }
            if (this.spawnNameBox != null) {
                CompanionConfig.SPAWN_NAME.set(this.spawnNameBox.getValue());
            }
            if (this.spawnPersonalityBox != null) {
                CompanionConfig.SPAWN_PERSONALITY.set(this.spawnPersonalityBox.getValue());
            }
        } else if (page == 2) {
            if (this.skinOnlineBox != null) {
                CompanionConfig.SKIN_ONLINE.set(this.skinOnlineBox.selected());
            }
            if (this.skinUsernameBox != null) {
                CompanionConfig.SKIN_USERNAME.set(this.skinUsernameBox.getValue());
            }
            if (this.skinModelBox != null) {
                CompanionConfig.SKIN_MODEL.set(this.skinModelBox.getValue());
            }
        } else {
            if (this.sttEnabledBox != null) {
                CompanionConfig.STT_ENABLED.set(this.sttEnabledBox.selected());
            }
            if (this.sttLanguageBox != null) {
                CompanionConfig.STT_LANGUAGE.set(this.sttLanguageBox.getValue());
            }
            if (this.sttKeyBox != null) {
                CompanionConfig.STT_KEY.set(this.sttKeyBox.getValue());
            }
            // Note: the model-size toggle button saves immediately on click, so nothing to save here.
            if (this.sttDelaySendBox != null) {
                CompanionConfig.STT_DELAY_SEND.set(this.sttDelaySendBox.selected());
            }
            setInt(CompanionConfig.STT_DELAY_SECONDS, this.sttDelaySecondsBox, 1, 30);
            setInt(CompanionConfig.STT_TEXT_POSITION, this.sttTextPositionBox, 10, 95);
        }
    }

    /** Writes the current page's widget values into the Forge config, saves it, and closes. */
    private void saveAndClose() {
        this.saveCurrentPageValues();
        CompanionConfig.SPEC.save();
        // If voice input just got enabled, kick off the one-time speech-file download right away
        // (no reboot needed). No-op when it's disabled or already prepared. Wrapped in try/catch so
        // a classloader hiccup here can never crash the game when closing the config screen.
        try {
            com.example.companion.client.stt.SttController.prefetchIfEnabled();
        } catch (final Throwable t) {
            // Ignore — the prefetch is best-effort; it'll retry on the next key press / launch.
        }
        this.minecraft.gui.setScreen(this.parent);
    }

    /** The label for the model-size toggle button (shows the current tier). */
    private Component modelSizeButtonLabel() {
        final String size = CompanionConfig.STT_MODEL_SIZE.get();
        return Component.literal("Model: " + (size == null ? "small" : size));
    }

    /** Cycles the model size to the next tier: small -> medium -> large -> small. */
    private static String nextModelSize(final String current) {
        if (current == null) {
            return "medium";
        }
        return switch (current.toLowerCase()) {
            case "small" -> "medium";
            case "medium" -> "large";
            case "large" -> "small";
            default -> "medium";
        };
    }

    /** Parses the box as an int in [min, max]; keeps the previous value if the input is invalid. */
    private static void setInt(final net.minecraftforge.common.ForgeConfigSpec.ConfigValue<Integer> value,
                               final EditBox box, final int min, final int max) {
        if (box == null) {
            return;
        }
        try {
            final int parsed = Integer.parseInt(box.getValue().trim());
            value.set(Math.max(min, Math.min(max, parsed)));
        } catch (final NumberFormatException ignored) {
            // Leave the previous value if the input isn't a valid number.
        }
    }

    @Override
    public void onClose() {
        this.saveAndClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}