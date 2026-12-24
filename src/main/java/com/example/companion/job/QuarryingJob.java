package com.example.companion.job;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The quarrying job: an atomized, autonomous process that digs a staircase straight down from a
 * designated quarry spot. Once set ({@code set_job("quarry")}), it runs on its own each server
 * tick:
 *
 * <ol>
 *   <li><b>Go</b> — pathfind to the designated quarry spot (the top-center).</li>
 *   <li><b>Dig down</b> — at each layer, break the block below its feet (plus a little room to
 *       stand), then drop down one layer. Repeat — a staircase down, one layer at a time.</li>
 *   <li><b>Stop</b> — when it reaches bedrock level (or a depth limit), it's done.</li>
 * </ol>
 *
 * <p>The LLM never controls the mining — it just designates the spot and sets the job. The companion
 * mines with its pickaxe (drops collected); if it has no pickaxe it still breaks blocks (slower /
 * fewer drops in a full implementation, but functional here).</p>
 */
public final class QuarryingJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(QuarryingJob.class);

    /** How close (blocks) the companion must be to the quarry spot to start digging. */
    private static final double DIG_REACH = 4.0;
    /** The minimum Y (bedrock is around y=-60 in modern MC; stop at 0 to be safe/simple). */
    private static final int MIN_Y = 0;
    /** Ticks between dig steps (so it doesn't spam block breaks every tick). */
    private static final int DIG_INTERVAL_TICKS = 10;
    /** Maximum layers to dig per session (safety cap). */
    private static final int MAX_DEPTH = 64;

    /** The job's current phase. */
    public enum Phase { TRAVELING, DIGGING, DONE }

    private Phase phase = Phase.TRAVELING;
    private int ticksInPhase = 0;
    /** The designated quarry top-center. */
    private BlockPos quarryTop;
    /** Layers dug this session. */
    private int depth = 0;

    /**
     * Starts the job: resolves the designated quarry spot. Reuses a designated area as the quarry
     * marker (the player marks the spot and says "quarry here").
     */
    public String start(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                        final net.minecraft.server.MinecraftServer server) {
        final DesignatedArea.Area area = areas.getAreas().isEmpty() ? null : areas.getAreas().get(0);
        if (area == null) {
            phase = Phase.DONE;
            return "There's no designated quarry spot yet. Stand where you want the quarry and mark "
                + "it first (say 'this is the quarry spot').";
        }
        quarryTop = area.center();
        phase = Phase.TRAVELING;
        ticksInPhase = 0;
        depth = 0;
        LOGGER.info("Quarrying job: quarry top at {}", quarryTop.toShortString());
        return "Heading to the quarry spot.";
    }

    /**
     * Advances the job by one server tick.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        ticksInPhase++;
        switch (phase) {
            case TRAVELING -> travel(level, brain, face);
            case DIGGING -> dig(level, face);
            case DONE -> { /* nothing */ }
        }
        return status();
    }

    /** Phase 1: pathfind to the quarry spot; switch to digging when close. */
    private void travel(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (quarryTop == null) {
            phase = Phase.DONE;
            return;
        }
        // The companion should be at the top of the quarry. Pathfind to the spot (at its Y).
        final net.minecraft.world.phys.Vec3 target = net.minecraft.world.phys.Vec3.atCenterOf(quarryTop);
        if (brain.position().distanceToSqr(target) <= DIG_REACH * DIG_REACH) {
            phase = Phase.DIGGING;
            ticksInPhase = 0;
            return;
        }
        if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
            brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
        }
    }

    /** Phase 2: dig down one layer at a time (a staircase). */
    private void dig(final ServerLevel level, final Mannequin face) {
        if (ticksInPhase < DIG_INTERVAL_TICKS) {
            return;
        }
        ticksInPhase = 0;

        // Stop at bedrock level or the depth cap.
        final int currentY = face.blockPosition().getY();
        if (currentY <= MIN_Y || depth >= MAX_DEPTH) {
            phase = Phase.DONE;
            LOGGER.info("Quarrying job: reached depth {} (y={})", depth, currentY);
            return;
        }

        final BlockPos feet = face.blockPosition();
        // Break the block directly below the feet (and the one below that, to make room to step
        // down). This creates the staircase going down.
        final BlockPos below = feet.below();
        final BlockPos belowBelow = feet.below(2);

        boolean broke = false;
        if (isMineable(level, below)) {
            level.destroyBlock(below, true, face, 0);
            broke = true;
        }
        if (isMineable(level, belowBelow)) {
            level.destroyBlock(belowBelow, true, face, 0);
            broke = true;
        }

        if (broke) {
            depth++;
            // Let gravity/physics move the companion down next tick; nudge it down slightly.
            face.setDeltaMovement(face.getDeltaMovement().x, -0.1, face.getDeltaMovement().z);
        } else {
            // Nothing mineable below (bedrock?) — done.
            phase = Phase.DONE;
        }
    }

    /** Whether the block at the position can be mined (not bedrock/air/unbreakable). */
    private boolean isMineable(final ServerLevel level, final BlockPos pos) {
        final BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return false;
        }
        // Bedrock and barrier can't be mined.
        return !state.is(Blocks.BEDROCK) && !state.is(Blocks.BARRIER);
    }

    /** A short human-readable status for {@code view_job}. */
    public String status() {
        return switch (phase) {
            case TRAVELING -> "heading to the quarry spot";
            case DIGGING -> "quarrying down (depth " + depth + ")";
            case DONE -> "done (dug " + depth + " layers deep)";
        };
    }

    public boolean isDone() {
        return phase == Phase.DONE;
    }
}