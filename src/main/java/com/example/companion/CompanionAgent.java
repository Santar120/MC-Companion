package com.example.companion;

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

    public CompanionAgent(final MinecraftServer server, final Mannequin companion,
                          final CompanionState state, final LlmClient llmClient) {
        this.server = server;
        this.companion = companion;
        this.state = state;
        this.llmClient = llmClient;
    }

    /**
     * Runs one full conversation turn: sends the history + a new user message to the LLM, executes
     * any tool calls it requests (looping until it produces a final text response), and returns the
     * final text (or null on error). Must be called OFF the main thread.
     */
    public String runTurn(final String userMessage) {
        // Add the user message to the history.
        final CompanionState.Message userMsg = new CompanionState.Message("user", userMessage);
        state.append(userMsg);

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
                if (!text.isEmpty()) {
                    state.append(new CompanionState.Message("assistant", text));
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

            final CompanionState.Message assistantToolCall = new CompanionState.Message(
                "assistant", completion.text() == null ? "" : completion.text());
            assistantToolCall.toolCalls = toolCallsArray;
            state.append(assistantToolCall);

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

                final CompanionState.Message toolMsg = new CompanionState.Message("tool", result);
                toolMsg.toolCallId = call.id();
                toolMsg.toolName = call.name();
                state.append(toolMsg);
                executed++;
            }
            steps += executed;
        }
        return null;
    }

    /** Executes a single tool call and returns its result string for the LLM. */
    private String executeTool(final String name, final String arguments) {
        return switch (name) {
            case "say" -> {
                final String message = getStringArg(arguments, "message");
                if (message == null || message.isBlank()) {
                    yield "Error: 'say' requires a non-empty 'message'.";
                }
                // Speech is shown overhead via the speech-bubble network packet.
                final String finalMessage = message;
                server.execute(() -> CompanionSpeechPacket.sendToTrackers(companion, finalMessage));
                yield "Said: " + message;
            }
            case "set_job" -> {
                final String jobId = getStringArg(arguments, "job");
                yield onServerThread(() -> JobOrchestrator.setJob(state, companion, jobId));
            }
            case "view_job" -> onServerThread(() -> JobOrchestrator.viewJob(state));
            case "peek" -> {
                // Image "peek": the companion takes a screenshot of what's around it. For the MVP
                // this returns a textual description of the immediate surroundings (the real image
                // peek lands with the perception layer); it gives the LLM concrete spatial facts.
                yield onServerThread(() -> describeNearby());
            }
            default -> "Error: unknown tool '" + name + "'.";
        };
    }

    /** Builds a short textual description of the companion's immediate surroundings. */
    private String describeNearby() {
        final StringBuilder sb = new StringBuilder();
        sb.append("You are at ").append(companion.blockPosition().toShortString())
            .append(", facing ").append(companion.getDirection().getName()).append(".\n");
        sb.append("Health: ").append(String.format("%.1f", companion.getHealth()))
            .append("/").append(String.format("%.1f", companion.getMaxHealth())).append(".\n");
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
            .append(", a companion NPC living in a Minecraft world with the player.\n");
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

        sb.append("\nYour current job: ").append(state.getCurrentJob().id())
            .append(" (").append(state.getCurrentJob().description()).append(").\n");
        sb.append("Use the 'set_job' tool to switch jobs when the conversation calls for it, and ")
            .append("'view_job' to check your current job. Use 'say' to speak to the player (it shows ")
            .append("as a speech bubble). Use 'peek' to get a sense of your surroundings.\n");
        sb.append("Keep responses short and conversational — you're a companion, not a narrator.\n");
        return sb.toString();
    }

    /** Builds the tool specifications for the LLM. */
    private JsonArray buildToolSpecs() {
        final JsonArray tools = new JsonArray();
        tools.add(toolSpec("say", "Speak to the player. The message shows as a speech bubble above you.",
            """
            {
              "type": "object",
              "properties": {
                "message": { "type": "string", "description": "What you say to the player." }
              },
              "required": ["message"]
            }
            """));
        tools.add(toolSpec("set_job", "Switch to a different job. Only jobs whose destination is designated can be set.",
            """
            {
              "type": "object",
              "properties": {
                "job": { "type": "string", "description": "The job id to switch to (e.g. 'follow', 'idle', 'guard')." }
              },
              "required": ["job"]
            }
            """));
        tools.add(toolSpec("view_job", "Check your current job and its status.", "{}"));
        tools.add(toolSpec("peek", "Get a sense of your immediate surroundings (positions, health, nearby entities).", "{}"));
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