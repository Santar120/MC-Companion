package com.example.companion;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps a small area of chunks around the companion force-loaded so it can keep working
 * (fishing, farming, etc.) autonomously even when the player is away and those chunks would
 * otherwise unload.
 *
 * <p>Per the design, this is deliberately small (a 4x4-chunk area) to keep it manageable. Chunks
 * are loaded when the companion starts a job and released when the job ends, so an idle companion
 * doesn't force-load chunks forever.</p>
 */
public final class ChunkLoader {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChunkLoader.class);

    /**
     * The chunk radius to force-load around the companion. Radius 2 covers a 5x5-chunk area
     * (centered on the companion), which comfortably covers the design's 4x4-chunk requirement.
     */
    private static final int CHUNK_RADIUS = 2;

    private ChunkLoader() {}

    /** Force-loads the chunks around the companion (call when a job starts). */
    public static void load(final Mannequin companion) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        final ChunkPos chunkPos = ChunkPos.containing(companion.blockPosition());
        level.getChunkSource().addTicketWithRadius(TicketType.FORCED, chunkPos, CHUNK_RADIUS);
        LOGGER.debug("Chunk loader: loaded chunks around {} (radius {})",
            companion.blockPosition().toShortString(), CHUNK_RADIUS);
    }

    /** Releases the force-load tickets around the companion (call when a job ends). */
    public static void unload(final Mannequin companion) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        final ChunkPos chunkPos = ChunkPos.containing(companion.blockPosition());
        level.getChunkSource().removeTicketWithRadius(TicketType.FORCED, chunkPos, CHUNK_RADIUS);
        LOGGER.debug("Chunk loader: unloaded chunks around {}", companion.blockPosition().toShortString());
    }
}