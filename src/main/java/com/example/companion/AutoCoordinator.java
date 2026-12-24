package com.example.companion;

import com.example.companion.job.DesignatedArea;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The autonomy brain: watches the companion's state and chains jobs automatically, so the companion
 * is self-coordinating without the player telling it each step.
 *
 * <p>The core loop (inventory state is the trigger):</p>
 * <ol>
 *   <li><b>Inventory full</b> → head home (navigate to the designated HOME area).</li>
 *   <li><b>At home + full</b> → dump the inventory into the home's labeled chests (keeping
 *       tools/armor/food/torches/building material).</li>
 *   <li><b>Cleared</b> → free to pick the next job (quarry/mine again, or idle).</li>
 * </ol>
 *
 * <p>This turns the individual jobs into a coherent autonomous cycle: quarry → full → home →
 * dump → cleared → quarry again. The companion manages its own inventory state and routes itself
 * between jobs.</p>
 *
 * <p>Mode is tracked per-companion in {@link CompanionState} (there's one companion by design, but
 * per-state is cleaner than a global).</p>
 */
public final class AutoCoordinator {
    private static final Logger LOGGER = LoggerFactory.getLogger(AutoCoordinator.class);

    /** How close (blocks) the companion must be to home to dump. */
    private static final double HOME_REACH = 6.0;
    /** Inventory fullness (0-1) at which the companion decides to head home. */
    private static final double FULL_THRESHOLD = 0.9;

    private AutoCoordinator() {}

    /**
     * Runs one coordinator tick for the given companion. Returns true if the coordinator took over
     * (it's managing the companion's movement/job this tick), false if the companion should just
     * run its current job normally.
     *
     * <p>Call this from the server tick BEFORE the normal job tick. If it returns true, skip the
     * normal job tick (the coordinator is handling things).</p>
     */
    public static boolean tick(final ServerLevel level, final Mannequin face, final CompanionState state,
                               final net.minecraft.world.entity.Mob brain, final DesignatedArea areas,
                               final net.minecraft.server.MinecraftServer server) {
        final boolean full = CompanionInventory.fullness(face) >= FULL_THRESHOLD;

        switch (state.getCoordinatorMode()) {
            case IDLE -> {
                if (full) {
                    // Inventory full — start heading home.
                    state.setCoordinatorMode(AutoCoordinatorMode.HEADING_HOME);
                    LOGGER.info("Coordinator: inventory full — heading home");
                }
                return state.getCoordinatorMode() != AutoCoordinatorMode.IDLE;
            }
            case HEADING_HOME -> {
                final DesignatedArea.Area home = areas.find(DesignatedArea.Type.HOME);
                if (home == null) {
                    // No home designated — can't dump; clear the mode and let jobs run.
                    state.setCoordinatorMode(AutoCoordinatorMode.IDLE);
                    return false;
                }
                final Vec3 target = Vec3.atCenterOf(home.center());
                if (face.position().distanceToSqr(target) <= HOME_REACH * HOME_REACH) {
                    // Arrived home — dump next tick.
                    state.setCoordinatorMode(AutoCoordinatorMode.DUMPING);
                    LOGGER.info("Coordinator: arrived home — dumping inventory");
                    return true;
                }
                // Navigate toward home.
                if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
                    brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
                }
                return true;
            }
            case DUMPING -> {
                // Dump the inventory into the home chests, then clear (free to pick the next job).
                final int dumped = DumpInventory.dump(level, face, areas, server);
                LOGGER.info("Coordinator: dumped {} item(s)", dumped);
                state.setCoordinatorMode(AutoCoordinatorMode.IDLE);
                return true;
            }
            default -> {
                return false;
            }
        }
    }
}