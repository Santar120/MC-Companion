package com.example.companion;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The companion's persistent memory: its conversation history and personality, stored as JSONL
 * (one JSON object per line) at {@code companion/<uuid>/session.jsonl} next to the world save.
 *
 * <p>This is what lets the companion remember across restarts — the design's "keep memory intact"
 * principle. On spawn/reload the history is loaded back in; every conversation turn is appended as
 * it happens (crash-safe: each message is written immediately, so a crash only loses the in-flight
 * turn).</p>
 */
public final class CompanionMemory {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionMemory.class);
    private static final Gson GSON = new Gson();
    private static final LevelResource COMPANION_DIR = new LevelResource("companion");
    private static final String SESSION_FILE = "session.jsonl";
    private static final String MEMORY_FILE = "memory.json";

    private CompanionMemory() {}

    /** One persisted conversation message. */
    public static final class Entry {
        public String role = "user";
        public String content = "";
        public String toolName = "";
        public String toolCallId = "";
        public JsonArray toolCalls;

        public Entry() {}

        public Entry(final String role, final String content) {
            this.role = role;
            this.content = content;
        }

        public JsonObject toJson() {
            final JsonObject json = new JsonObject();
            json.addProperty("role", role);
            json.addProperty("content", content);
            if (toolName != null && !toolName.isEmpty()) {
                json.addProperty("toolName", toolName);
            }
            if (toolCallId != null && !toolCallId.isEmpty()) {
                json.addProperty("toolCallId", toolCallId);
            }
            if (toolCalls != null && !toolCalls.isEmpty()) {
                json.add("toolCalls", toolCalls);
            }
            return json;
        }

        public static Entry fromJson(final JsonObject json) {
            final Entry entry = new Entry();
            entry.role = json.has("role") ? json.get("role").getAsString() : "user";
            entry.content = json.has("content") && !json.get("content").isJsonNull()
                ? json.get("content").getAsString() : "";
            entry.toolName = json.has("toolName") ? json.get("toolName").getAsString() : "";
            entry.toolCallId = json.has("toolCallId") ? json.get("toolCallId").getAsString() : "";
            if (json.has("toolCalls") && json.get("toolCalls").isJsonArray()) {
                entry.toolCalls = json.getAsJsonArray("toolCalls");
            }
            return entry;
        }
    }

    /** Returns the companion's memory directory. */
    private static Path memoryDir(final MinecraftServer server, final UUID uuid) {
        return server.getWorldPath(COMPANION_DIR).resolve(uuid.toString());
    }

    /**
     * Lists the UUIDs of all companions that have memory in this world (each has a subdirectory under
     * the companion memory dir). Used on world start to force-load each companion's chunk so it can be
     * found/restored even when the player is far away.
     */
    public static List<UUID> listCompanionUuids(final MinecraftServer server) {
        final List<UUID> uuids = new ArrayList<>();
        if (server == null) {
            return uuids;
        }
        final Path dir = server.getWorldPath(COMPANION_DIR);
        if (!Files.isDirectory(dir)) {
            return uuids;
        }
        try (final var stream = Files.list(dir)) {
            stream.filter(Files::isDirectory).forEach(p -> {
                try {
                    uuids.add(UUID.fromString(p.getFileName().toString()));
                } catch (final IllegalArgumentException ignored) {
                    // Not a UUID directory — skip.
                }
            });
        } catch (final java.io.IOException e) {
            // Ignore — no companions found.
        }
        return uuids;
    }

    /** Loads the conversation history for a companion (empty if none saved). */
    public static List<Entry> loadSession(final MinecraftServer server, final UUID uuid) {
        final List<Entry> messages = new ArrayList<>();
        if (server == null) {
            return messages;
        }
        final Path path = memoryDir(server, uuid).resolve(SESSION_FILE);
        if (!Files.exists(path)) {
            return messages;
        }
        try {
            final String content = Files.readString(path, StandardCharsets.UTF_8);
            try (final JsonReader reader = new JsonReader(new StringReader(content))) {
                // JSONL is a stream of concatenated top-level JSON values; lenient mode reads them.
                reader.setLenient(true);
                while (reader.peek() != JsonToken.END_DOCUMENT) {
                    messages.add(Entry.fromJson(GSON.fromJson(reader, JsonObject.class)));
                }
            }
        } catch (final Exception e) {
            LOGGER.error("Failed to load companion session {} ({} messages recovered)", uuid, messages.size(), e);
        }
        return messages;
    }

    /** Appends one message to the companion's session log (crash-safe, immediate write). */
    public static void appendSession(final MinecraftServer server, final UUID uuid, final Entry entry) {
        if (server == null) {
            return;
        }
        try {
            final Path path = memoryDir(server, uuid).resolve(SESSION_FILE);
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(entry.toJson()) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (final Exception e) {
            LOGGER.error("Failed to append companion session message for {}", uuid, e);
        }
    }

    /** Loads the companion's persistent personality (or null if none). */
    public static String loadPersonality(final MinecraftServer server, final UUID uuid) {
        if (server == null) {
            return null;
        }
        final JsonObject root = loadMemoryRoot(server, uuid);
        return root != null && root.has("personality") && !root.get("personality").isJsonNull()
            ? root.get("personality").getAsString() : null;
    }

    /** Saves the companion's persistent personality. */
    public static void savePersonality(final MinecraftServer server, final UUID uuid, final String personality) {
        final JsonObject root = loadMemoryRoot(server, uuid);
        if (root == null) {
            return;
        }
        root.addProperty("personality", personality == null ? "" : personality);
        writeMemoryRoot(server, uuid, root);
    }

    /** Loads the companion's current job id (or null if none saved). */
    public static String loadJob(final MinecraftServer server, final UUID uuid) {
        final JsonObject root = loadMemoryRoot(server, uuid);
        return root != null && root.has("job") && !root.get("job").isJsonNull()
            ? root.get("job").getAsString() : null;
    }

    /** Saves the companion's current job id (so it survives rejoin). */
    public static void saveJob(final MinecraftServer server, final UUID uuid, final String jobId) {
        final JsonObject root = loadMemoryRoot(server, uuid);
        if (root == null) {
            return;
        }
        root.addProperty("job", jobId == null ? "" : jobId);
        writeMemoryRoot(server, uuid, root);
    }

    /**
     * Saves the companion's current position (so it can be found/force-loaded on world re-entry, even
     * if the player is far away and the companion's chunk would otherwise be unloaded).
     */
    public static void savePosition(final MinecraftServer server, final UUID uuid,
                                    final double x, final double y, final double z) {
        final JsonObject root = loadMemoryRoot(server, uuid);
        if (root == null) {
            return;
        }
        final JsonObject pos = new JsonObject();
        pos.addProperty("x", x);
        pos.addProperty("y", y);
        pos.addProperty("z", z);
        root.add("position", pos);
        writeMemoryRoot(server, uuid, root);
    }

    /** Loads the companion's last-saved position, or null if none saved. */
    public static double[] loadPosition(final MinecraftServer server, final UUID uuid) {
        final JsonObject root = loadMemoryRoot(server, uuid);
        if (root == null || !root.has("position") || !root.get("position").isJsonObject()) {
            return null;
        }
        final JsonObject pos = root.getAsJsonObject("position");
        return new double[]{
            pos.get("x").getAsDouble(), pos.get("y").getAsDouble(), pos.get("z").getAsDouble()
        };
    }

    /** Loads the companion's respawn/spawn point (bed), or null if none set. */
    public static int[] loadSpawnPoint(final MinecraftServer server, final UUID uuid) {
        final JsonObject root = loadMemoryRoot(server, uuid);
        if (root == null || !root.has("spawn") || !root.get("spawn").isJsonObject()) {
            return null;
        }
        final JsonObject spawn = root.getAsJsonObject("spawn");
        return new int[]{
            spawn.get("x").getAsInt(), spawn.get("y").getAsInt(), spawn.get("z").getAsInt()
        };
    }

    /** Saves the companion's respawn/spawn point (bed). */
    public static void saveSpawnPoint(final MinecraftServer server, final UUID uuid,
                                      final int x, final int y, final int z) {
        final JsonObject root = loadMemoryRoot(server, uuid);
        if (root == null) {
            return;
        }
        final JsonObject spawn = new JsonObject();
        spawn.addProperty("x", x);
        spawn.addProperty("y", y);
        spawn.addProperty("z", z);
        root.add("spawn", spawn);
        writeMemoryRoot(server, uuid, root);
    }

    /** Loads the memory.json root object (creating an empty one in memory if the file is absent). */
    private static JsonObject loadMemoryRoot(final MinecraftServer server, final UUID uuid) {
        if (server == null) {
            return null;
        }
        final Path path = memoryDir(server, uuid).resolve(MEMORY_FILE);
        if (Files.exists(path)) {
            try {
                final JsonObject root = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), JsonObject.class);
                if (root != null) {
                    return root;
                }
            } catch (final Exception e) {
                LOGGER.warn("Failed to load companion memory for {}", uuid, e);
            }
        }
        return new JsonObject();
    }

    /** Writes the memory.json root object to disk. */
    private static void writeMemoryRoot(final MinecraftServer server, final UUID uuid, final JsonObject root) {
        if (server == null) {
            return;
        }
        try {
            final Path path = memoryDir(server, uuid).resolve(MEMORY_FILE);
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (final Exception e) {
            LOGGER.error("Failed to save companion memory for {}", uuid, e);
        }
    }
}