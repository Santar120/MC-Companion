package com.example.companion;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The companion's <b>personal</b>, always-on chunk loader. Unlike the old job-based loader (which
 * only force-loaded chunks while a working job ran), this keeps a small area of chunks force-loaded
 * around the companion <b>at all times</b> — it's "his own" loader, since the companion is his own
 * entity. As he moves, the loaded area follows him (the ticket is re-centered when he drifts far
 * enough from it), so he can keep existing/working and travel across unloaded terrain without the
 * player having to be nearby.
 *
 * <p>Runs from {@link CompanionManager}'s tick loop, once per companion per tick.</p>
 */
public final class PersonalChunkLoader {
    private static final Logger LOGGER = LoggerFactory.getLogger(PersonalChunkLoader.class);

    /**
     * The chunk radius to force-load around the companion. Radius 2 covers a 5x5-chunk area
     * (80x80 blocks) centered on the companion.
     */
    private static final int CHUNK_RADIUS = 2;
    /**
     * How far (blocks) the companion can drift from the current ticket's center before the ticket is
     * re-centered on him. Kept smaller than the loaded radius (CHUNK_RADIUS * 16 = 32 blocks) so he
     * always stays inside the loaded area when the ticket moves.
     */
    private static final double RECENTER_THRESHOLD = 20.0;

    private PersonalChunkLoader() {}

    /**
     * Ensures a force-load ticket exists around the companion's current position, re-centering it as
     * he moves. Call each server tick per companion.
     *
     * @param state the companion's runtime state (tracks the current ticket center)
     */
    public static void tick(final Mannequin companion, final CompanionState state) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        final ChunkPos current = ChunkPos.containing(companion.blockPosition());

        // First time (or after a death/respawn): add a ticket centered on the companion.
        if (state.chunkTicketCenter == null) {
            addTicket(level, current);
            state.chunkTicketCenter = current;
            state.chunkTicketActive = true;
            return;
        }

        // Re-center the ticket if the companion has drifted far enough from it. (ChunkPos stores its
        // coords as min-block positions; divide by 16 to get the chunk coords.)
        final ChunkPos center = state.chunkTicketCenter;
        final int currentChunkX = current.getMinBlockX() / 16;
        final int currentChunkZ = current.getMinBlockZ() / 16;
        final int centerChunkX = center.getMinBlockX() / 16;
        final int centerChunkZ = center.getMinBlockZ() / 16;
        final double driftBlocks = Math.sqrt(
            (double) (currentChunkX - centerChunkX) * (double) (currentChunkX - centerChunkX)
                + (double) (currentChunkZ - centerChunkZ) * (double) (currentChunkZ - centerChunkZ)) * 16.0;
        if (driftBlocks >= RECENTER_THRESHOLD) {
            removeTicket(level, center);
            addTicket(level, current);
            state.chunkTicketCenter = current;
            LOGGER.debug("Personal chunk loader: re-centered on {} (moved {} blocks)",
                current, String.format("%.0f", driftBlocks));
        }
    }

    /** Releases the companion's chunk ticket (e.g. on death/removal). */
    public static void release(final Mannequin companion, final CompanionState state) {
        if (state.chunkTicketActive && state.chunkTicketCenter != null
            && companion.level() instanceof ServerLevel level) {
            removeTicket(level, state.chunkTicketCenter);
        }
        state.chunkTicketActive = false;
        state.chunkTicketCenter = null;
    }

    private static void addTicket(final ServerLevel level, final ChunkPos pos) {
        level.getChunkSource().addTicketWithRadius(TicketType.FORCED, pos, CHUNK_RADIUS);
    }

    private static void removeTicket(final ServerLevel level, final ChunkPos pos) {
        level.getChunkSource().removeTicketWithRadius(TicketType.FORCED, pos, CHUNK_RADIUS);
    }
}