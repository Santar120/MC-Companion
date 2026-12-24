package com.example.companion;

import com.example.companion.job.DesignatedArea;
import net.minecraft.core.BlockPos;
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

    /** How close (blocks) the companion must be to home to dump/restock. */
    private static final double HOME_REACH = 6.0;
    /** Inventory fullness (0-1) at which the companion decides to head home. */
    private static final double FULL_THRESHOLD = 0.9;
    /** Torch count at/below which the companion restocks (while mining). */
    private static final int LOW_TORCHES = 4;
    /** Pickaxe count at/below which the companion restocks (while mining). */
    private static final int LOW_PICKAXES = 1;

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
                } else if (needsSupplies(face, state)) {
                    // Torches/pickaxes low while mining — head home to restock.
                    state.setCoordinatorMode(AutoCoordinatorMode.SUPPLY_RUN);
                    LOGGER.info("Coordinator: supplies low — heading home to restock");
                }
                return state.getCoordinatorMode() != AutoCoordinatorMode.IDLE;
            }
            case SUPPLY_RUN -> {
                final DesignatedArea.Area home = areas.find(DesignatedArea.Type.HOME);
                if (home == null) {
                    state.setCoordinatorMode(AutoCoordinatorMode.IDLE);
                    return false;
                }
                final Vec3 target = Vec3.atCenterOf(home.center());
                if (face.position().distanceToSqr(target) <= HOME_REACH * HOME_REACH) {
                    state.setCoordinatorMode(AutoCoordinatorMode.RESTOCKING);
                    LOGGER.info("Coordinator: arrived home — restocking");
                    return true;
                }
                if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
                    brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
                }
                return true;
            }
            case RESTOCKING -> {
                // Grab torches/pickaxes from the home chests, then resume.
                restock(level, face, areas, server);
                // While at home, repair any nearly-broken diamond/iron tools (at the anvil).
                final String repaired = com.example.companion.job.ToolRepair.repairIfNeeded(face);
                if (repaired != null) {
                    LOGGER.info("Coordinator: repaired a {} at the anvil", repaired);
                }
                state.setCoordinatorMode(AutoCoordinatorMode.IDLE);
                return true;
            }
            case LOADOUT -> {
                // Head home to equip the job loadout, then resume the job.
                final DesignatedArea.Area home = areas.find(DesignatedArea.Type.HOME);
                if (home == null) {
                    // No home designated — can't equip; just resume the job.
                    state.setCoordinatorMode(AutoCoordinatorMode.IDLE);
                    return false;
                }
                final Vec3 target = Vec3.atCenterOf(home.center());
                if (face.position().distanceToSqr(target) <= HOME_REACH * HOME_REACH) {
                    // Arrived home — equip the loadout for the current job.
                    final String jobId = state.getCurrentJob() != null
                        ? state.getCurrentJob().id() : "idle";
                    com.example.companion.job.JobLoadout.equip(level, face, areas, jobId);
                    state.setCoordinatorMode(AutoCoordinatorMode.IDLE);
                    LOGGER.info("Coordinator: equipped loadout for job '{}'", jobId);
                    return true;
                }
                // Navigate toward home.
                if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
                    brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
                }
                return true;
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
                // While at home, repair any nearly-broken diamond/iron tools (at the anvil).
                final String repaired = com.example.companion.job.ToolRepair.repairIfNeeded(face);
                if (repaired != null) {
                    LOGGER.info("Coordinator: repaired a {} at the anvil", repaired);
                }
                state.setCoordinatorMode(AutoCoordinatorMode.IDLE);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /**
     * Whether the companion needs supplies: it's doing a mining job (quarry) and is low on torches
     * or pickaxes. Returns false if not mining (no need to restock for non-mining jobs).
     */
    private static boolean needsSupplies(final Mannequin face, final CompanionState state) {
        // Only restock while doing a mining-type job (quarry). Other jobs don't need torches/pickaxes.
        final boolean mining = state.getQuarryingJob() != null;
        if (!mining) {
            return false;
        }
        final int torches = com.example.companion.CompanionInventory.countItem(face, net.minecraft.world.item.Items.TORCH);
        final int pickaxes = countPickaxes(face);
        return torches <= LOW_TORCHES || pickaxes <= LOW_PICKAXES;
    }

    /** Counts the companion's pickaxes (any tier). */
    private static int countPickaxes(final Mannequin face) {
        int count = 0;
        for (int slot = 0; slot < com.example.companion.CompanionInventory.SIZE; slot++) {
            final net.minecraft.world.item.ItemStack stack =
                com.example.companion.CompanionInventory.getItem(face, slot);
            if (!stack.isEmpty() && stack.getItem().toString().contains("_pickaxe")) {
                count++;
            }
        }
        return count;
    }

    /**
     * Restocks torches and pickaxes from the home area's chests into the companion's inventory.
     * Grabs what it's low on (up to a reasonable amount).
     */
    private static void restock(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                                final net.minecraft.server.MinecraftServer server) {
        final DesignatedArea.Area home = areas.find(DesignatedArea.Type.HOME);
        if (home == null) {
            return;
        }
        // Scan the home area's chests for torches and pickaxes, and grab some.
        int torchesTaken = 0;
        int pickaxesTaken = 0;
        final int desiredTorches = 16;
        final int desiredPickaxes = 2;

        for (int dx = -12; dx <= 12; dx++) {
            for (int dy = -12; dy <= 12; dy++) {
                for (int dz = -12; dz <= 12; dz++) {
                    final BlockPos pos = home.center().offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.CHEST)) {
                        final var be = level.getBlockEntity(pos);
                        if (be instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                                final net.minecraft.world.item.ItemStack item = chest.getItem(slot);
                                if (item.isEmpty()) {
                                    continue;
                                }
                                // Grab torches.
                                if (item.is(net.minecraft.world.item.Items.TORCH) && torchesTaken < desiredTorches) {
                                    final int take = Math.min(item.getCount(), desiredTorches - torchesTaken);
                                    final net.minecraft.world.item.ItemStack grabbed = item.copy();
                                    grabbed.setCount(take);
                                    item.shrink(take);
                                    chest.setItem(slot, item.isEmpty() ? net.minecraft.world.item.ItemStack.EMPTY : item);
                                    chest.setChanged();
                                    com.example.companion.CompanionInventory.addItem(face, grabbed);
                                    torchesTaken += take;
                                }
                                // Grab a pickaxe.
                                else if (item.getItem().toString().contains("_pickaxe") && pickaxesTaken < desiredPickaxes) {
                                    final net.minecraft.world.item.ItemStack grabbed = item.copy();
                                    grabbed.setCount(1);
                                    item.shrink(1);
                                    chest.setItem(slot, item.isEmpty() ? net.minecraft.world.item.ItemStack.EMPTY : item);
                                    chest.setChanged();
                                    com.example.companion.CompanionInventory.addItem(face, grabbed);
                                    pickaxesTaken++;
                                }
                            }
                        }
                    }
                }
            }
        }
        LOGGER.info("Coordinator: restocked {} torches, {} pickaxes", torchesTaken, pickaxesTaken);
    }
}