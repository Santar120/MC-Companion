package com.example.companion.job;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A designated area of the world that a job runs at — e.g. the home, the farm, the furnace room,
 * or the villager area. Designation is conversation-driven ("this is our farm"): the companion
 * scans for the area's signature blocks around its current position, records the center + radius,
 * and persists it so jobs can navigate back to it even when it's far away.
 *
 * <p>Stored as readable JSON at {@code companion/areas.json} (next to the world save).</p>
 */
public final class DesignatedArea {
    private static final Logger LOGGER = LoggerFactory.getLogger(DesignatedArea.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final LevelResource COMPANION_DIR = new LevelResource("companion");
    private static final String AREAS_FILE = "areas.json";

    /** The kind of area (what job runs there). */
    public enum Type {
        HOME("home"),
        FARM("farm"),
        FURNACE("furnace"),
        VILLAGER("villager"),
        FISHING("fishing");

        private final String id;

        Type(final String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        /** Returns the type with the given id, or null if unknown. */
        public static Type fromId(final String id) {
            if (id == null) {
                return null;
            }
            for (final Type type : values()) {
                if (type.id.equalsIgnoreCase(id)) {
                    return type;
                }
            }
            return null;
        }
    }

    /** One designated area: a type, a center, and a radius. */
    public static final class Area {
        public String type = "";
        public int centerX;
        public int centerY;
        public int centerZ;
        public int radius = 8;

        public Area() {}

        public Area(final String type, final BlockPos center, final int radius) {
            this.type = type;
            this.centerX = center.getX();
            this.centerY = center.getY();
            this.centerZ = center.getZ();
            this.radius = radius;
        }

        public BlockPos center() {
            return new BlockPos(centerX, centerY, centerZ);
        }
    }

    /** All designated areas in this world. */
    private final List<Area> areas = new ArrayList<>();

    private DesignatedArea() {}

    /** Loads the designated areas for a world (or an empty set if none saved). */
    public static DesignatedArea load(final MinecraftServer server) {
        final DesignatedArea result = new DesignatedArea();
        if (server == null) {
            return result;
        }
        final Path path = server.getWorldPath(COMPANION_DIR).resolve(AREAS_FILE);
        if (!Files.exists(path)) {
            return result;
        }
        try {
            final String json = Files.readString(path, StandardCharsets.UTF_8);
            final JsonObject root = JsonParser.parseString(json).getAsJsonObject();
            if (root.has("areas") && root.get("areas").isJsonArray()) {
                for (final var element : root.getAsJsonArray("areas")) {
                    result.areas.add(GSON.fromJson(element, Area.class));
                }
            }
        } catch (final Exception e) {
            LOGGER.warn("Failed to load designated areas", e);
        }
        return result;
    }

    /** Saves the designated areas to disk. */
    public void save(final MinecraftServer server) {
        if (server == null) {
            return;
        }
        final Path dir = server.getWorldPath(COMPANION_DIR);
        final Path path = dir.resolve(AREAS_FILE);
        try {
            Files.createDirectories(dir);
            final JsonObject root = new JsonObject();
            final JsonArray array = new JsonArray();
            for (final Area area : areas) {
                array.add(GSON.toJsonTree(area));
            }
            root.add("areas", array);
            Files.writeString(path, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            LOGGER.warn("Failed to save designated areas", e);
        }
    }

    /** Returns all designated areas. */
    public List<Area> getAreas() {
        return areas;
    }

    /** Finds the designated area of a given type, or null if none. */
    public Area find(final Type type) {
        for (final Area area : areas) {
            if (type != null && type.id().equalsIgnoreCase(area.type)) {
                return area;
            }
        }
        return null;
    }

    /** Adds or replaces the designated area of a given type, then saves. */
    public void set(final Type type, final BlockPos center, final int radius, final MinecraftServer server) {
        areas.removeIf(a -> type.id().equalsIgnoreCase(a.type));
        areas.add(new Area(type.id(), center, radius));
        save(server);
        LOGGER.info("Designated {} area at {} (radius {})", type.id(), center.toShortString(), radius);
    }

    /** Removes the designated area of a given type, then saves. */
    public void remove(final Type type, final MinecraftServer server) {
        areas.removeIf(a -> type.id().equalsIgnoreCase(a.type));
        save(server);
    }
}