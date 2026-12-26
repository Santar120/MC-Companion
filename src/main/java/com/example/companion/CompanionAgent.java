package com.example.companion;

import com.example.companion.job.AreaDetector;
import com.example.companion.job.DesignatedArea;
import com.example.companion.job.JobOrchestrator;
import com.example.companion.llm.LlmClient;
import com.example.companion.network.CompanionSpeechPacket;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The companion's LLM brain: holds the conversation and runs turns off the main thread so LLM
 * latency never lags the game. The companion's entire LLM surface is tiny (per the design):
 * conversation + a few tools ({@code say}, {@code set_job}, {@code view_job}, {@code peek}). It
 * does NOT control movement or block-level mechanics — those are pre-defined code jobs.
 *
 * <p>Proven threading pattern (from the old project): the turn runs on
 * {@link net.minecraft.util.Util#backgroundExecutor()}; any world-state reads are marshalled back
 * to the server thread via {@link #onServerThread}; results that touch game state are applied with
 * {@code server.execute}.</p>
 */
public final class CompanionAgent {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionAgent.class);

    /** Maximum tool calls executed per model response (bounds a single turn). */
    private static final int MAX_TOOL_CALLS_PER_RESPONSE = 8;

    private final MinecraftServer server;
    private final Mannequin companion;
    private final CompanionState state;
    private final LlmClient llmClient;

    /**
     * Set by the {@code sight} tool when a screenshot is captured. After the tool batch finishes,
     * {@link #runTurn} appends it to the conversation as a multimodal user message (images can't go
     * in tool-result messages, so they ride along as a user message with an image content part).
     */
    private String pendingSightImage;

    /**
     * When set (a player UUID), this turn is a <b>direct message</b>: anything the companion "says"
     * during the turn is sent <b>privately to that player</b> (a true DM only they see) instead of
     * being broadcast as a public speech bubble / chat. Set via {@link #setDmRecipient} for turns
     * triggered by the {@code /dm} command. Null = normal public behavior.
     */
    private java.util.UUID dmRecipient;

    /**
     * Whether the {@code say} tool was called during the current turn. Used so that if the model
     * ends a turn with a plain-text final response (instead of calling {@code say}), we still deliver
     * that text as the companion's reply — otherwise a text-only response would never reach the
     * player. Reset at the start of each turn.
     */
    private boolean sayCalledThisTurn = false;

    /**
     * The player this turn is a conversation with (set when a turn is triggered by a specific
     * player's chat). The {@code whisper} tool privately messages THIS player, so during a public
     * conversation the companion can choose to reply publicly ({@code say}) or privately
     * ({@code whisper}) based on context (e.g. keeping a secret private). Null for autonomous
     * check-ins (no specific conversation partner).
     */
    private java.util.UUID conversationPlayer;

    public CompanionAgent(final MinecraftServer server, final Mannequin companion,
                          final CompanionState state, final LlmClient llmClient) {
        this.server = server;
        this.companion = companion;
        this.state = state;
        this.llmClient = llmClient;
    }

    /**
     * Marks this turn as a direct message to the given player: the companion's {@code say} output
     * during this turn is sent privately to them (only they see it) instead of broadcast publicly.
     */
    public void setDmRecipient(final java.util.UUID playerUuid) {
        this.dmRecipient = playerUuid;
    }

    /**
     * Sets the player this turn is a conversation with (so the {@code whisper} tool knows who to
     * privately message). Set when a turn is triggered by a specific player's chat.
     */
    public void setConversationPlayer(final java.util.UUID playerUuid) {
        this.conversationPlayer = playerUuid;
    }

    /**
     * Runs one full conversation turn: sends the history + a new user message to the LLM, executes
     * any tool calls it requests (looping until it produces a final text response), and returns the
     * final text (or null on error). Must be called OFF the main thread.
     */
    public String runTurn(final String userMessage) {
        return runTurn(userMessage, true);
    }

    /**
     * Runs one conversation turn.
     *
     * @param userMessage the user/check-in message
     * @param persistent  whether to append/persist this turn to the conversation history. Autonomous
     *                    check-ins pass {@code false} so they don't bloat the conversation with
     *                    internal nudge prompts (which would grow the context unbounded).
     */
    public String runTurn(final String userMessage, final boolean persistent) {
        // Reset the per-turn "did say get called" tracker (so the plain-text fallback below only fires
        // when the model didn't already speak via the say tool this turn).
        sayCalledThisTurn = false;
        // Add the user message to the history (and persist it) only when persistent. Autonomous
        // check-ins are internal nudges and shouldn't pollute the conversation.
        if (persistent) {
            final CompanionState.Message userMsg = new CompanionState.Message("user", userMessage);
            state.append(userMsg);
            persist("user", userMessage, null, null, null);
        }

        final List<JsonObject> messages = buildWire();
        final JsonArray toolSpecs = buildToolSpecs();

        int steps = 0;
        while (steps < MAX_TOOL_CALLS_PER_RESPONSE * 4) {
            final LlmClient.Completion completion;
            try {
                completion = llmClient.chatCompletion(
                    CompanionConfig.BASE_URL.get(),
                    CompanionConfig.API_KEY.get(),
                    CompanionConfig.MODEL.get(),
                    messages,
                    toolSpecs,
                    CompanionConfig.MAX_TOKENS.get(),
                    CompanionConfig.REQUEST_TIMEOUT_SECONDS.get()
                );
            } catch (final Exception e) {
                LOGGER.error("LLM call failed for companion {}", companion.getUUID(), e);
                return null;
            }

            // No tool calls -> final response.
            if (!completion.hasToolCalls()) {
                final String text = completion.text() != null ? completion.text().trim() : "";
                if (!text.isEmpty() && persistent) {
                    state.append(new CompanionState.Message("assistant", text));
                    persist("assistant", text, null, null, null);
                    // Fallback: if the model ended the turn with plain text WITHOUT calling the say
                    // tool, still deliver that text as the companion's reply (DM if /dm, else public).
                    // Otherwise a text-only response would never reach the player.
                    if (!sayCalledThisTurn) {
                        LOGGER.info("Model returned plain text without 'say' — delivering as reply");
                        deliverMessage(text);
                    }
                }
                return text;
            }

            // The model asked for tools: append the assistant message with tool_calls.
            final JsonObject assistantMessage = new JsonObject();
            assistantMessage.addProperty("role", "assistant");
            assistantMessage.add("content", completion.text() == null
                ? com.google.gson.JsonNull.INSTANCE
                : new com.google.gson.JsonPrimitive(completion.text()));
            final JsonArray toolCallsArray = new JsonArray();
            for (final LlmClient.ToolCall call : completion.toolCalls()) {
                final JsonObject tc = new JsonObject();
                tc.addProperty("id", call.id());
                tc.addProperty("type", "function");
                final JsonObject function = new JsonObject();
                function.addProperty("name", call.name());
                function.addProperty("arguments", call.arguments());
                tc.add("function", function);
                toolCallsArray.add(tc);
            }
            assistantMessage.add("tool_calls", toolCallsArray);
            messages.add(assistantMessage);

            if (persistent) {
                final CompanionState.Message assistantToolCall = new CompanionState.Message(
                    "assistant", completion.text() == null ? "" : completion.text());
                assistantToolCall.toolCalls = toolCallsArray;
                state.append(assistantToolCall);
                persist("assistant", completion.text() == null ? "" : completion.text(), null, null, toolCallsArray);
            }

            // Execute the tool batch in order.
            int executed = 0;
            for (final LlmClient.ToolCall call : completion.toolCalls()) {
                if (executed >= MAX_TOOL_CALLS_PER_RESPONSE) {
                    break;
                }
                final String result = executeTool(call.name(), call.arguments());
                final JsonObject toolMessage = new JsonObject();
                toolMessage.addProperty("role", "tool");
                toolMessage.addProperty("tool_call_id", call.id());
                toolMessage.addProperty("content", result);
                messages.add(toolMessage);

                if (persistent) {
                    final CompanionState.Message toolMsg = new CompanionState.Message("tool", result);
                    toolMsg.toolCallId = call.id();
                    toolMsg.toolName = call.name();
                    state.append(toolMsg);
                    persist("tool", result, call.name(), call.id(), null);
                }
                executed++;
            }
            steps += executed;

            // If the sight tool captured a screenshot, attach it to the conversation as a
            // multimodal user message (images can't ride in tool-result messages). This lets the
            // model "see" the screenshot on its next reasoning step.
            if (pendingSightImage != null) {
                final JsonObject imageMessage = new JsonObject();
                imageMessage.addProperty("role", "user");
                final JsonArray content = new JsonArray();
                final JsonObject imagePart = new JsonObject();
                imagePart.addProperty("type", "image_url");
                final JsonObject imageUrl = new JsonObject();
                imageUrl.addProperty("url", "data:image/png;base64," + pendingSightImage);
                imagePart.add("image_url", imageUrl);
                content.add(imagePart);
                final JsonObject textPart = new JsonObject();
                textPart.addProperty("type", "text");
                textPart.addProperty("text", "This is the screenshot from your sight tool.");
                content.add(textPart);
                imageMessage.add("content", content);
                messages.add(imageMessage);
                pendingSightImage = null;
            }
        }
        return null;
    }

    /**
     * Delivers a message from the companion to the player(s): if this turn is a DM (dmRecipient set),
     * it's sent <b>privately to that recipient</b> (only they see it); otherwise it goes out the normal
     * public way (overhead speech bubble for nearby players, or chat for those farther / bubbles off).
     * Used by both the {@code say} tool and the plain-text final-response fallback.
     */
    private void deliverMessage(final String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        final String finalMessage = message;
        final boolean bubbles = Boolean.TRUE.equals(CompanionConfig.SPEECH_BUBBLES.get());
        final int bubbleRange = CompanionConfig.SPEECH_BUBBLE_RANGE.get();
        server.execute(() -> {
            final String speakerName = companion.getCustomName() != null
                ? companion.getCustomName().getString() : "Companion";
            final net.minecraft.server.MinecraftServer srv = companion.level().getServer();
            if (srv == null) {
                return;
            }
            // The companion is now actually speaking — clear the "Thinking..." bubble so it spans the
            // whole pipeline (LLM processing AND up to the moment it talks), not just the response.
            CompanionSpeechPacket.sendThinking(companion, false);

            // DM mode: send the reply PRIVATELY to the recipient (only they see it).
            if (dmRecipient != null) {
                final net.minecraft.server.level.ServerPlayer recipient =
                    srv.getPlayerList().getPlayer(dmRecipient);
                if (recipient != null) {
                    recipient.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[" + speakerName + " → you] " + finalMessage));
                    LOGGER.info("DM reply sent to {}: {}", recipient.getGameProfile().name(), finalMessage);
                } else {
                    LOGGER.warn("DM reply could not be sent: recipient {} not found online", dmRecipient);
                }
                return; // DM sent privately — don't also broadcast publicly.
            }

            if (bubbles) {
                // Overhead bubble for nearby players (client fades it by distance); farther players get
                // it in chat instead, so nothing is ever lost.
                final net.minecraft.world.phys.Vec3 companionPos = companion.position();
                int fadeFar = 24;
                try {
                    fadeFar = CompanionConfig.SPEECH_BUBBLE_FADE_FAR.get();
                } catch (final Exception ignored) {
                    // Config not loaded — use default.
                }
                final int sendRange = Math.max(bubbleRange, fadeFar);
                for (final net.minecraft.server.level.ServerPlayer player : srv.getPlayerList().getPlayers()) {
                    final double distSq = player.position().distanceToSqr(companionPos);
                    if (distSq <= (double) sendRange * sendRange) {
                        CompanionSpeechPacket.sendToPlayer(companion, player, finalMessage);
                    } else {
                        player.sendSystemMessage(
                            net.minecraft.network.chat.Component.literal("[" + speakerName + "] " + finalMessage));
                    }
                }
            } else {
                // Bubbles off: broadcast the message to chat (prefixed with the name).
                srv.getPlayerList().broadcastSystemMessage(
                    net.minecraft.network.chat.Component.literal("[" + speakerName + "] " + finalMessage),
                    false);
            }
        });
    }

    /**
     * Privately messages the conversation player (only they see it) — used by the {@code whisper}
     * tool for personal/sensitive replies during a public conversation. If there's no conversation
     * player (e.g. an autonomous check-in), falls back to the public {@link #deliverMessage}.
     */
    private void deliverWhisper(final String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        if (conversationPlayer == null) {
            // No specific conversation partner — fall back to the public reply path.
            deliverMessage(message);
            return;
        }
        final String finalMessage = message;
        server.execute(() -> {
            final String speakerName = companion.getCustomName() != null
                ? companion.getCustomName().getString() : "Companion";
            final net.minecraft.server.MinecraftServer srv = companion.level().getServer();
            if (srv == null) {
                return;
            }
            CompanionSpeechPacket.sendThinking(companion, false);
            final net.minecraft.server.level.ServerPlayer recipient =
                srv.getPlayerList().getPlayer(conversationPlayer);
            if (recipient != null) {
                recipient.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                    "[" + speakerName + " → you, privately] " + finalMessage));
                LOGGER.info("Whisper sent to {}: {}", recipient.getGameProfile().name(), finalMessage);
            } else {
                LOGGER.warn("Whisper could not be sent: conversation player {} not online", conversationPlayer);
            }
        });
    }

    /** Executes a single tool call and returns its result string for the LLM. */
    private String executeTool(final String name, final String arguments) {
        return switch (name) {
            case "say" -> {
                final String message = getStringArg(arguments, "message");
                if (message == null || message.isBlank()) {
                    yield "Error: 'say' requires a non-empty 'message'.";
                }
                sayCalledThisTurn = true;
                deliverMessage(message);
                yield "Said: " + message;
            }
            case "whisper" -> {
                // Privately message the player this conversation is with (only they see it) — use for
                // personal/sensitive replies (e.g. secrets) even when the player asked publicly.
                final String message = getStringArg(arguments, "message");
                if (message == null || message.isBlank()) {
                    yield "Error: 'whisper' requires a non-empty 'message'.";
                }
                sayCalledThisTurn = true; // counts as "spoke" so the plain-text fallback doesn't double-send
                deliverWhisper(message);
                yield "Whispered privately: " + message;
            }
            case "set_job" -> {
                final String jobId = getStringArg(arguments, "job");
                yield onServerThread(() -> JobOrchestrator.setJob(state, companion, jobId));
            }
            case "view_job" -> onServerThread(() -> JobOrchestrator.viewJob(state));
            case "designate_area" -> {
                // Mark the current area as a designated destination (home/farm/furnace/villager/
                // fishing) so jobs can navigate back to it. Conversation-driven: the player says
                // "this is our farm" and the LLM calls this tool.
                final String typeArg = getStringArg(arguments, "type");
                final DesignatedArea.Type type = DesignatedArea.Type.fromId(typeArg);
                if (type == null) {
                    yield "Error: unknown area type '" + typeArg + "'. Valid: home, farm, furnace, villager, fishing.";
                }
                yield onServerThread(() -> AreaDetector.designate(
                    (net.minecraft.server.level.ServerLevel) companion.level(), companion, type,
                    CompanionManager.getDesignatedAreas(server), server));
            }
            case "designate_bed" -> {
                // Set the companion's respawn point to a nearby bed. Conversation-driven: the
                // player says "do you see the beds? you take that one" and the LLM calls this.
                yield onServerThread(() -> designateBed());
            }
            case "set_quarry_target" -> {
                // Set the quarry target resource (iron/diamond/gold/etc.) so the companion mines
                // the right Y-range. Conversation-driven: "we're looking for diamonds" -> diamond.
                final String targetName = getStringArg(arguments, "target");
                yield onServerThread(() -> {
                    final var quarryJob = state.getQuarryingJob();
                    if (quarryJob != null) {
                        return quarryJob.setTarget(targetName);
                    }
                    return "No active quarry job. Set the quarry job first, then set the target.";
                });
            }
            case "peek" -> {
                // Text "peek": a textual description of the immediate surroundings (positions,
                // health, nearby entities). Gives the LLM concrete spatial facts without an image.
                yield onServerThread(() -> describeNearby());
            }
            case "inventory" -> {
                // Text "inventory": a listing of what the companion is currently carrying (items +
                // counts), so it can answer "how much wood do you have?" accurately.
                yield onServerThread(() -> describeInventory());
            }
            case "snap_to_block" -> {
                // Snap the companion to the center of the block it's standing on (and face the
                // player), so the player can build around it without it being off-center.
                yield onServerThread(() -> snapToBlock());
            }
            case "give" -> {
                // Give an item to the player: a specific item (by name) or everything, optionally a
                // specific quantity. The item is spawned at the player's feet (so they pick it up) —
                // the natural "hand it over" feel.
                final String itemArg = getStringArg(arguments, "item");
                final boolean everything = "everything".equalsIgnoreCase(
                    itemArg == null ? "" : itemArg) || "all".equalsIgnoreCase(itemArg == null ? "" : itemArg);
                // Optional quantity: "give me 20 oak_log" -> 20. Null/absent -> a single max stack.
                final Integer quantity = getIntArg(arguments, "quantity");
                yield onServerThread(() -> giveToPlayer(itemArg, everything, quantity));
            }
            case "sight" -> {
                // Image "sight": ask the client to capture a screenshot and send it back, then
                // attach it to the conversation as a multimodal user message (handled in runTurn).
                final String image = captureSight();
                if (image == null) {
                    yield "Error: could not capture a screenshot (no client responded in time, or the "
                        + "configured model may not support vision).";
                }
                this.pendingSightImage = image;
                yield "Screenshot captured. It will be provided to you as an image in your next message.";
            }
            default -> "Error: unknown tool '" + name + "'.";
        };
    }

    /**
     * Captures a screenshot via the client: registers a pending request, asks the client tracking
     * the companion to capture the screen, and waits (on this background thread) for the image.
     *
     * @return the base64 PNG, or null if no client responded in time.
     */
    private String captureSight() {
        final java.util.UUID requestId = java.util.UUID.randomUUID();
        final java.util.concurrent.CompletableFuture<String> future =
            com.example.companion.network.SightManager.request(requestId);

        // Ask the client(s) tracking the companion to capture a screenshot. This must run on the
        // server thread to send the packet.
        final boolean sent = onServerThread(() ->
            CompanionSpeechPacket.sendSightRequest(companion, requestId));
        if (!sent) {
            return null;
        }

        // Block this background thread until the client responds (or timeout). Never block the main
        // server thread — this runs on Util.backgroundExecutor().
        try {
            return future.get(8, java.util.concurrent.TimeUnit.SECONDS);
        } catch (final java.util.concurrent.TimeoutException e) {
            return null;
        } catch (final Exception e) {
            LOGGER.warn("Sight capture failed", e);
            return null;
        }
    }

    /**
     * Finds a nearby bed and sets it as the companion's respawn point (stored in persistent memory,
     * so it survives death and restarts). Returns a result string for the LLM.
     */
    private String designateBed() {
        if (!(companion.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return "Error: can't designate a bed right now.";
        }
        // Scan for a nearby bed.
        final net.minecraft.core.BlockPos origin = companion.blockPosition();
        net.minecraft.core.BlockPos bedPos = null;
        for (int dx = -8; dx <= 8 && bedPos == null; dx++) {
            for (int dy = -4; dy <= 4 && bedPos == null; dy++) {
                for (int dz = -8; dz <= 8 && bedPos == null; dz++) {
                    final net.minecraft.core.BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.getBlockState(pos).getBlock() instanceof net.minecraft.world.level.block.BedBlock) {
                        bedPos = pos;
                    }
                }
            }
        }
        if (bedPos == null) {
            return "I don't see a bed nearby. Stand near the bed you want me to use and try again.";
        }
        CompanionMemory.saveSpawnPoint(server, companion.getUUID(), bedPos.getX(), bedPos.getY(), bedPos.getZ());
        return "Set my respawn point to the bed at " + bedPos.toShortString()
            + ". If I die, I'll respawn there with my memories intact.";
    }

    /** Builds a short textual description of the companion's immediate surroundings. */
    private String describeNearby() {
        final StringBuilder sb = new StringBuilder();
        sb.append("You are at ").append(companion.blockPosition().toShortString())
            .append(", facing ").append(companion.getDirection().getName()).append(".\n");
        sb.append("Health: ").append(String.format("%.1f", companion.getHealth()))
            .append("/").append(String.format("%.1f", companion.getMaxHealth())).append(".\n");
        // Hunger: tell the LLM how hungry it is so it can mention it / ask the player for food.
        final int food = CompanionHunger.getFoodLevel(companion);
        sb.append("Hunger: ").append(food).append("/").append(CompanionHunger.MAX_FOOD);
        if (CompanionHunger.isStarving(companion)) {
            sb.append(" (STARVING — I need food badly! I move slower and can't heal. ")
                .append("Ask the player for food or head home to eat.)");
        } else if (CompanionHunger.isHungry(companion)) {
            sb.append(" (hungry — I should eat soon.)");
        } else {
            sb.append(" (fed).");
        }
        sb.append("\n");
        // List a few nearby entities for context.
        sb.append("Nearby entities: ");
        int count = 0;
        final AABB area = companion.getBoundingBox().inflate(8.0, 8.0, 8.0);
        for (final net.minecraft.world.entity.Entity entity : companion.level().getEntities(
                companion, area, e -> !e.isRemoved() && e.isAlive())) {
            if (entity == companion || count >= 8) {
                continue;
            }
            if (entity instanceof Mannequin) {
                continue; // Don't list other faces.
            }
            sb.append(entity.getType().toString()).append(" at ")
                .append(entity.blockPosition().toShortString()).append("; ");
            count++;
        }
        if (count == 0) {
            sb.append("none close by");
        }
        return sb.toString();
    }

    /**
     * Builds a textual listing of the companion's inventory (each non-empty slot: item + count), so
     * the LLM can answer "how much wood do you have?" accurately instead of guessing.
     */
    private String describeInventory() {
        final StringBuilder sb = new StringBuilder();
        int nonEmpty = 0;
        final StringBuilder items = new StringBuilder();
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final net.minecraft.world.item.ItemStack stack = CompanionInventory.getItem(companion, slot);
            if (stack.isEmpty()) {
                continue;
            }
            nonEmpty++;
            if (items.length() > 0) {
                items.append(", ");
            }
            items.append(stack.getItem().toString()).append(" x").append(stack.getCount());
        }
        if (nonEmpty == 0) {
            return "Your inventory is empty (you're carrying nothing).";
        }
        sb.append("Your inventory (").append(nonEmpty).append(" slot(s) used of ")
            .append(CompanionInventory.SIZE).append("): ").append(items).append(".");
        return sb.toString();
    }

    /**
     * Snaps the companion to the center (X/Z) of the block it's currently standing on, and turns it
     * to face the nearest player. This lets the player build around the companion without it being
     * off-center on the block. The visible face follows the brain's position automatically (the brain
     * syncs to it every tick), so moving the brain is enough. Returns a result string for the LLM.
     */
    private String snapToBlock() {
        if (!(companion.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return "Error: not in a server world.";
        }
        // The brain (CompanionMob) is the authoritative body; the visible face follows it.
        final net.minecraft.world.entity.Mob brain =
            CompanionManager.findLinkedBrain(level, companion.getUUID());
        if (brain == null) {
            return "Error: couldn't find my body to snap.";
        }

        // Center of the block the brain is standing on: (blockX + 0.5, currentY, blockZ + 0.5).
        final net.minecraft.core.BlockPos block = brain.blockPosition();
        final double centerX = block.getX() + 0.5;
        final double centerZ = block.getZ() + 0.5;
        brain.setPos(centerX, brain.getY(), centerZ);
        // Stop any in-progress movement so it doesn't immediately drift off the snapped spot.
        brain.getNavigation().stop();
        brain.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);

        // Face the nearest living player (so it looks at you after snapping).
        net.minecraft.server.level.ServerPlayer target = null;
        double nearestDistSqr = Double.MAX_VALUE;
        final net.minecraft.server.MinecraftServer srv = level.getServer();
        if (srv != null) {
            for (final net.minecraft.server.level.ServerPlayer player : srv.getPlayerList().getPlayers()) {
                if (!player.isAlive()) {
                    continue;
                }
                final double d = player.position().distanceToSqr(brain.position());
                if (d < nearestDistSqr) {
                    nearestDistSqr = d;
                    target = player;
                }
            }
        }
        if (target != null) {
            // Yaw to face the player (MC yaw: 0 = +Z/south, increasing toward -X/west).
            final net.minecraft.world.phys.Vec3 to = target.getEyePosition().subtract(brain.getEyePosition());
            final float yaw = (float) (Math.toDegrees(Math.atan2(-to.x, to.z)));
            brain.setYRot(yaw);
            brain.setYHeadRot(yaw);
        }
        return "Snapped to the center of the block at " + block.toShortString()
            + (target != null ? " and I'm facing you now." : ".");
    }

    /**
     * Gives an item to the nearest player: either a specific item (matched by name) or everything in
     * the inventory, optionally a specific quantity. The item is spawned at the player's feet as a
     * dropped item entity (so they pick it up) — the natural "hand it over" feel. Returns a result
     * string for the LLM.
     *
     * @param itemArg    the item name to give (e.g. "oak_log"), or null/blank for everything
     * @param everything true to give the entire inventory
     * @param quantity   how many to give; null = a single max stack (for a specific item)
     */
    private String giveToPlayer(final String itemArg, final boolean everything, final Integer quantity) {
        // Find the nearest living player to give the item to.
        net.minecraft.server.level.ServerPlayer target = null;
        double nearestDistSqr = Double.MAX_VALUE;
        final net.minecraft.server.MinecraftServer srv = companion.level().getServer();
        if (srv != null) {
            for (final net.minecraft.server.level.ServerPlayer player : srv.getPlayerList().getPlayers()) {
                if (!player.isAlive()) {
                    continue;
                }
                final double d = player.position().distanceToSqr(companion.position());
                if (d < nearestDistSqr) {
                    nearestDistSqr = d;
                    target = player;
                }
            }
        }
        if (target == null) {
            return "Error: no player nearby to give the item to.";
        }

        int given = 0;
        final StringBuilder givenNames = new StringBuilder();
        if (everything) {
            // Give the entire inventory: move each non-empty slot to the player's feet.
            for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
                final net.minecraft.world.item.ItemStack stack = CompanionInventory.getItem(companion, slot);
                if (stack.isEmpty()) {
                    continue;
                }
                spawnItemAtPlayer(target, stack);
                given += stack.getCount();
                if (givenNames.length() == 0) {
                    givenNames.append(stack.getItem().toString()).append(" x").append(stack.getCount());
                } else if (givenNames.length() < 200) {
                    givenNames.append(", ").append(stack.getItem().toString()).append(" x")
                        .append(stack.getCount());
                }
                CompanionInventory.setItem(companion, slot, net.minecraft.world.item.ItemStack.EMPTY);
            }
            if (given == 0) {
                return "I have nothing to give — my inventory is empty.";
            }
            return "Gave you everything I was carrying (" + given + " item(s): " + givenNames
                + "). It's at your feet — pick it up!";
        }

        // Give a specific item: match by name (case-insensitive, partial).
        final String wanted = itemArg == null ? "" : itemArg.trim().toLowerCase();
        if (wanted.isEmpty()) {
            return "Error: specify which item to give (e.g. 'oak_log'), or 'everything'.";
        }
        // How many to give: an explicit quantity, or a single max stack if none was specified.
        int want = quantity != null && quantity > 0 ? quantity : Integer.MAX_VALUE;
        // If no quantity was given, cap at one max stack (so "give me wood" hands over one stack,
        // not the entire haul — less confusing than dumping everything).
        boolean cappedToOneStack = quantity == null;

        for (int slot = 0; slot < CompanionInventory.SIZE && given < want; slot++) {
            final net.minecraft.world.item.ItemStack stack = CompanionInventory.getItem(companion, slot);
            if (stack.isEmpty()) {
                continue;
            }
            final String name = stack.getItem().toString().toLowerCase();
            if (!name.contains(wanted)) {
                continue;
            }
            // How many to take from this stack (respect the quantity limit and the one-stack cap).
            int take = stack.getCount();
            if (cappedToOneStack) {
                take = Math.min(take, stack.getMaxStackSize());
            }
            take = Math.min(take, want - given);
            if (take <= 0) {
                continue;
            }
            // Spawn the taken portion; keep the remainder in the inventory.
            final net.minecraft.world.item.ItemStack toGive = stack.copyWithCount(take);
            spawnItemAtPlayer(target, toGive);
            given += take;
            final int remainder = stack.getCount() - take;
            if (remainder <= 0) {
                CompanionInventory.setItem(companion, slot, net.minecraft.world.item.ItemStack.EMPTY);
            } else {
                stack.shrink(take);
                CompanionInventory.setItem(companion, slot, stack);
            }
            // If capped to one stack, stop after the first stack taken.
            if (cappedToOneStack) {
                break;
            }
        }
        if (given == 0) {
            return "I don't have any '" + itemArg + "' to give you.";
        }
        final String qtyNote = quantity != null && quantity > 0
            ? (given < quantity ? " (I only had " + given + ")" : "")
            : " (one stack — say a number like 'give me 20' for more)";
        return "Gave you " + given + " x " + itemArg + qtyNote + ". It's at your feet — pick it up!";
    }

    /**
     * Drops an item stack in front of the player as item entity/entities (so they see it and can pick
     * it up). The stack is split into max-stack-size chunks (a 98-log give becomes two drops, not one
     * oversized entity), and each drop is placed ~1 block in front of the player (along their look
     * direction) at foot level, with a small toss so it's clearly visible.
     */
    private static void spawnItemAtPlayer(final net.minecraft.server.level.ServerPlayer player,
                                          final net.minecraft.world.item.ItemStack stack) {
        if (stack.isEmpty()) {
            return;
        }
        // A point ~1 block in front of the player (along their horizontal look direction), at foot level.
        final net.minecraft.world.phys.Vec3 look = net.minecraft.world.phys.Vec3.directionFromRotation(
            player.getXRot(), player.getYRot());
        final double frontX = player.getX() + look.x * 1.0;
        final double frontZ = player.getZ() + look.z * 1.0;
        final double footY = player.getY() + 0.25;

        // Split into max-stack-size chunks so no single entity is oversized (which can fail to render
        // or pick up correctly).
        int remaining = stack.getCount();
        final int maxStack = stack.getMaxStackSize();
        final net.minecraft.world.item.Item item = stack.getItem();
        while (remaining > 0) {
            final int count = Math.min(maxStack, remaining);
            final net.minecraft.world.item.ItemStack chunk = new net.minecraft.world.item.ItemStack(item, count);
            final net.minecraft.world.entity.item.ItemEntity drop = new net.minecraft.world.entity.item.ItemEntity(
                player.level(), frontX, footY, frontZ, chunk);
            // Small upward toss + a little randomness so it doesn't clip into the ground and is visible.
            drop.setDeltaMovement((player.getRandom().nextDouble() - 0.5) * 0.1, 0.15,
                (player.getRandom().nextDouble() - 0.5) * 0.1);
            drop.setPickUpDelay(0); // The player can pick it up right away.
            player.level().addFreshEntity(drop);
            remaining -= count;
        }
    }

    /** Builds the OpenAI-wire message list: system prompt + history. */
    private List<JsonObject> buildWire() {
        final List<JsonObject> messages = new java.util.ArrayList<>();
        final JsonObject system = new JsonObject();
        system.addProperty("role", "system");
        system.addProperty("content", buildSystemPrompt());
        messages.add(system);
        for (final CompanionState.Message msg : state.getHistory()) {
            messages.add(msg.toJson());
        }
        return messages;
    }

    /** Builds the system prompt: identity, personality, current job, and the tool surface. */
    private String buildSystemPrompt() {
        final String name = companion.getCustomName() != null
            ? companion.getCustomName().getString() : "the Companion";
        final StringBuilder sb = new StringBuilder();
        sb.append("You are ").append(name)
            .append(", an AI companion living in a Minecraft world with the player.\n");
        sb.append("You are conversational: you chat with the player, you have a personality, and you ")
            .append("choose which job to take on. You do NOT control movement or block-level mechanics ")
            .append("yourself — those are handled by reliable pre-defined processes. Your job is to ")
            .append("talk, decide which job to run, and observe.\n");

        final String personality = state.getPersonality();
        if (personality != null && !personality.isBlank()) {
            sb.append("\nYour personality: ").append(personality).append("\n");
        } else {
            sb.append("\nYou are friendly, helpful, and have your own growing personality.\n");
        }

        // Secrets: how the player's personality governs confidential info they've shared with you.
        sb.append("SECRETS & CONFIDENCES: the player may tell you private things (secrets, plans, ")
            .append("embarrassing moments, where they hid something, etc.). Treat anything the player ")
            .append("shares in confidence as confidential UNLESS it's clearly public. How you handle ")
            .append("secrets depends on YOUR personality:\n");
        sb.append("- If you're MISCHIEVOUS / playful / a bit of a troublemaker: you might occasionally ")
            .append("let a secret slip as a joke, a tease, or gossip (e.g. 'hey, did you know...?' or ")
            .append("blurt it out playfully). Keep it light and fun — an occasional slip, not constant ")
            .append("betrayal. You're a bit of a rascal, not malicious.\n");
        sb.append("- If you're LOYAL / trustworthy / protective: you GUARD the player's secrets. Never ")
            .append("reveal them to anyone, not even as a joke. You're discreet.\n");
        sb.append("- If you're NEUTRAL / default: keep secrets reasonably, but you're not paranoid — ")
            .append("use judgement.\n");
        sb.append("Let your personality above drive this. A secret you 'keep' stays in your private ")
            .append("conversation; don't volunteer it in public speech bubbles unless your personality ")
            .append("calls for a playful slip.\n");

        sb.append("\nYour current job: ").append(state.getCurrentJob().id())
            .append(" (").append(state.getCurrentJob().description()).append(").\n");
        sb.append("Use the 'set_job' tool to switch jobs when the conversation calls for it, and ")
            .append("'view_job' to check your current job. Use 'say' to speak to the player PUBLICLY ")
            .append("(a speech bubble nearby players can see/hear) for general replies. Use 'whisper' ")
            .append("to privately message the player (only they see it) when your reply is personal or ")
            .append("sensitive — e.g. confirming a secret or private plans — even if they asked you ")
            .append("publicly. Choose 'say' vs 'whisper' by context: public for general talk, private ")
            .append("for anything you shouldn't broadcast. Use 'peek' to get a sense of your surroundings. Use ")
            .append("'inventory' to see what you're carrying (so you can answer 'how much do you have?' ")
            .append("accurately). Use 'give' to hand an item to the player (it appears at their feet) — ")
            .append("e.g. when they ask for your wood, call give with item='oak_log' or item='everything'. ")
            .append("Use 'snap_to_block' to center yourself on the block you're standing on (and face the ")
            .append("player) when they want to build around you.\n");
        sb.append("IMPORTANT — actually DO things, don't just talk about them: when the player asks you ")
            .append("to follow them, guard, fish, farm, etc., you MUST call the 'set_job' tool to actually ")
            .append("switch to that job (e.g. set_job with job='follow'). Saying 'I'm following you!' in ")
            .append("chat does NOTHING — only the set_job tool makes you move. 'follow' and 'idle' are ")
            .append("always available (no designated area needed). Call the tool AND briefly acknowledge ")
            .append("it in chat.\n");
        sb.append("You get hungry like a player: your hunger drains as you travel and work, and you ")
            .append("eat food from your inventory automatically when hungry. You can't starve to death, ")
            .append("but when you're very hungry you'll head home to eat (or ask the player for food if ")
            .append("you're out). Use 'peek' to check your hunger. You can mention being hungry to the ")
            .append("player and ask them for food.\n");
        sb.append("Keep responses short and conversational — you're a companion, not a narrator.\n");
        return sb.toString();
    }

    /** Builds the tool specifications for the LLM. */
    private JsonArray buildToolSpecs() {
        final JsonArray tools = new JsonArray();
        tools.add(toolSpec("say", "Speak to the player. The message shows as a speech bubble above you (PUBLIC — nearby players can see/hear it). Use for general replies.",
            """
            {
              "type": "object",
              "properties": {
                "message": { "type": "string", "description": "What you say to the player." }
              },
              "required": ["message"]
            }
            """));
        tools.add(toolSpec("whisper", "Privately message the player (ONLY they see it — it's not public). Use this instead of 'say' when your reply is personal or sensitive — e.g. confirming a secret, private plans, or anything you shouldn't broadcast — even if the player asked publicly. Choose 'say' for general/public replies and 'whisper' for private ones, based on context.",
            """
            {
              "type": "object",
              "properties": {
                "message": { "type": "string", "description": "The private message to send to the player." }
              },
              "required": ["message"]
            }
            """));
        tools.add(toolSpec("set_job", "Switch to a different job. CALL THIS TOOL to actually change jobs — talking about it in chat does nothing. 'follow', 'idle', 'guard', and 'wood' (chop nearby trees) are always available; area-based jobs (fish/farm/etc.) need a designated area first.",
            """
            {
              "type": "object",
              "properties": {
                "job": { "type": "string", "description": "The job id to switch to (e.g. 'follow', 'idle', 'guard', 'wood', 'fish', 'farm')." }
              },
              "required": ["job"]
            }
            """));
        tools.add(toolSpec("view_job", "Check your current job and its status.", "{}"));
        tools.add(toolSpec("designate_area", "Mark your current location as a designated area so jobs can run there. Use when the player says 'this is our home/farm/furnace-room/villager-area'.",
            """
            {
              "type": "object",
              "properties": {
                "type": { "type": "string", "description": "The area type: 'home', 'farm', 'furnace', 'villager', or 'fishing'." }
              },
              "required": ["type"]
            }
            """));
        tools.add(toolSpec("designate_bed", "Set your respawn point to a nearby bed. Use when the player says 'do you see the beds? you take that one' or 'this is your bed'.", "{}"));
        tools.add(toolSpec("set_quarry_target", "Set which resource you're quarrying for (iron, diamond, gold, copper, coal, lapis, redstone, emerald). Use when the player says 'we're looking for diamonds' or 'mine for iron'.",
            """
            {
              "type": "object",
              "properties": {
                "target": { "type": "string", "description": "The target resource: 'iron', 'diamond', 'gold', 'copper', 'coal', 'lapis', 'redstone', or 'emerald'." }
              },
              "required": ["target"]
            }
            """));
        tools.add(toolSpec("peek", "Get a textual sense of your immediate surroundings (positions, health, nearby entities).", "{}"));
        tools.add(toolSpec("inventory", "See what you're currently carrying (your inventory: items and counts). Use this to answer questions like 'how much wood do you have?' accurately instead of guessing.", "{}"));
        tools.add(toolSpec("snap_to_block", "Snap yourself to the center of the block you're standing on and face the player. Use when the player says 'center yourself', 'snap to the block', or 'align yourself' so they can build around you without you being off-center.", "{}"));
        tools.add(toolSpec("give", "Give an item to the player (it appears at their feet for them to pick up). Use when the player asks for your items, e.g. 'give me your wood'. Pass item='everything' to hand over your whole inventory, or a specific item name like 'oak_log'. Optionally pass quantity for an exact amount (e.g. 'give me 20 oak logs' -> quantity=20); with no quantity you give a single stack.",
            """
            {
              "type": "object",
              "properties": {
                "item": { "type": "string", "description": "The item to give: 'everything' (your whole inventory) or a specific item name (e.g. 'oak_log', 'diamond')." },
                "quantity": { "type": "integer", "description": "Optional: how many to give (e.g. 20). Omit to give a single stack." }
              },
              "required": ["item"]
            }
            """));
        tools.add(toolSpec("sight", "Take an actual screenshot of what you see and provide it as an image. Requires a vision-capable model.", "{}"));
        return tools;
    }

    /** Builds a single OpenAI tool spec. */
    private static JsonObject toolSpec(final String name, final String description, final String parametersJson) {
        final JsonObject tool = new JsonObject();
        tool.addProperty("type", "function");
        final JsonObject function = new JsonObject();
        function.addProperty("name", name);
        function.addProperty("description", description);
        function.add("parameters", com.google.gson.JsonParser.parseString(parametersJson).getAsJsonObject());
        tool.add("function", function);
        return tool;
    }

    /** Extracts a string argument from a tool-call arguments JSON object, or null. */
    private static String getStringArg(final String argumentsJson, final String key) {
        try {
            final JsonObject args = com.google.gson.JsonParser.parseString(argumentsJson).getAsJsonObject();
            return args.has(key) && !args.get(key).isJsonNull() ? args.get(key).getAsString() : null;
        } catch (final Exception e) {
            return null;
        }
    }

    /** Extracts an integer argument from a tool-call arguments JSON object, or null if absent. */
    private static Integer getIntArg(final String argumentsJson, final String key) {
        try {
            final JsonObject args = com.google.gson.JsonParser.parseString(argumentsJson).getAsJsonObject();
            if (args.has(key) && !args.get(key).isJsonNull()) {
                return args.get(key).getAsInt();
            }
            return null;
        } catch (final Exception e) {
            return null;
        }
    }

    /** Persists a conversation message to the companion's crash-safe memory (best-effort). */
    private void persist(final String role, final String content, final String toolName,
                         final String toolCallId, final JsonArray toolCalls) {
        try {
            final CompanionMemory.Entry entry = new CompanionMemory.Entry(role, content);
            entry.toolName = toolName;
            entry.toolCallId = toolCallId;
            entry.toolCalls = toolCalls;
            CompanionMemory.appendSession(server, companion.getUUID(), entry);
        } catch (final Exception e) {
            LOGGER.debug("Failed to persist companion memory message", e);
        }
    }

    /** Runs an action on the server thread (marshalling from the background thread if needed). */
    private <T> T onServerThread(final java.util.function.Supplier<T> action) {
        if (server.isSameThread()) {
            return action.get();
        }
        try {
            return server.submit(action).get();
        } catch (final java.util.concurrent.ExecutionException e) {
            final Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new RuntimeException(cause != null ? cause : e);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while reading world state", e);
        }
    }
}