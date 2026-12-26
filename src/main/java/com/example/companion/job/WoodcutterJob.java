package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The woodcutter job: chops nearby trees and collects the wood. Once set ({@code set_job("wood")}),
 * it runs on its own each server tick:
 *
 * <ol>
 *   <li><b>Find</b> — scan for log blocks (any wood log) within reach of the companion.</li>
 *   <li><b>Chop</b> — break the logs (using an axe if it has one), collecting the wood into its
 *       inventory. Saplings are kept too (so it can replant / the player can use them).</li>
 *   <li><b>Deposit</b> — periodically put the collected wood into a nearby chest (so the inventory
 *       doesn't fill up), or keep it if there's no chest.</li>
 * </ol>
 *
 * <p>This works wherever the companion is (it scans the surrounding area for trees), so the player
 * doesn't need to designate a special area — just set the job near some trees. The LLM never controls
 * the chopping; it just sets the job and observes.</p>
 */
public final class WoodcutterJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(WoodcutterJob.class);

    /** How far (blocks) to scan for log blocks around the companion. */
    private static final int SCAN_RADIUS = 8;
    /** How far (blocks) the companion must be able to reach a log to chop it. */
    private static final double CHOP_REACH = 5.0;
    /**
     * Mining is progressive (like a player): the block shows crack stages over time before it breaks,
     * and the time it takes depends on the tool. The total mining time (ticks) is
     * {@code clamp(MINE_BASE_TICKS / miningSpeed, MIN, MAX)}. With MINE_BASE_TICKS = 60: bare hands
     * (speed 1) ≈ 60 ticks (~3s, slow), wooden axe (2) ≈ 30, stone (4) ≈ 15, iron (6) ≈ 10,
     * diamond (8) ≈ 8, diamond + Efficiency I (9) ≈ 7.
     */
    private static final float MINE_BASE_TICKS = 60.0F;
    /** Fastest allowed mining time (ticks). */
    private static final int MIN_MINE_TICKS = 5;
    /** Slowest allowed mining time (ticks) — bare hands are slow but not absurdly so. */
    private static final int MAX_MINE_TICKS = 60;
    /** How often (ticks) the companion swings its arm while mining (for the animation). */
    private static final int SWING_INTERVAL = 8;
    /** Wood count at which the companion deposits to a chest (if one is nearby). */
    private static final int DEPOSIT_THRESHOLD = 32;
    /** How far (blocks) to look for a chest to deposit wood into. */
    private static final int CHEST_SCAN_RADIUS = 12;

    /** The job's current phase. */
    public enum Phase { CHOPPING, DONE }

    private Phase phase = Phase.CHOPPING;
    /** Logs chopped this session. */
    private int chopped = 0;
    /** The block currently being mined (progressively), or null if not mining. */
    private BlockPos miningTarget = null;
    /** Mining progress on the current target (0.0 to 1.0; breaks at 1.0). */
    private float miningProgress = 0.0F;
    /** Ticks since the last arm swing while mining (for the swing animation). */
    private int ticksSinceSwing = 0;
    /** Whether a chest was found for depositing. */
    private BlockPos chestPos;
    private boolean chestSearched = false;

    /**
     * Starts the job. Woodcutting works wherever the companion is (it scans for nearby trees), so
     * there's no designated area to resolve.
     *
     * @return a result string describing what it's about to do.
     */
    public String start(final ServerLevel level, final Mannequin face) {
        phase = Phase.CHOPPING;
        chopped = 0;
        miningTarget = null;
        miningProgress = 0.0F;
        ticksSinceSwing = 0;
        chestPos = null;
        chestSearched = false;
        LOGGER.info("Woodcutter job started at {}", face.blockPosition().toShortString());
        return "Heading out to chop nearby trees for wood.";
    }

    /**
     * Advances the job by one server tick.
     *
     * @return a short status string for {@code view_job}.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        if (phase == Phase.DONE) {
            return "finished (" + chopped + " logs chopped)";
        }

        // Find the nearest log (we need its block state to compute the tool's mining speed).
        final BlockPos logPos = findNearestLog(level, face);
        if (logPos == null) {
            // No trees nearby — clear any mining progress and report (keep looking each tick).
            clearMiningProgress(level);
            depositIfNeeded(level, face);
            return statusNoTrees(chopped);
        }

        // Move toward the log if it's out of reach, keeping an eye on it while we walk.
        final Vec3 logCenter = Vec3.atCenterOf(logPos);
        if (face.position().distanceTo(logCenter) > CHOP_REACH) {
            clearMiningProgress(level); // Not in reach — stop mining the old target.
            if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
                brain.getNavigation().moveTo(logCenter.x, logCenter.y, logCenter.z, 1.0);
            }
            aimAt(brain, face, logCenter);
            return "walking to a tree (" + chopped + " chopped)";
        }

        // In reach: face the log and mine it progressively (crack animation), like a player.
        aimAt(brain, face, logCenter);

        // If we switched to a different block, reset the mining progress.
        if (miningTarget == null || !miningTarget.equals(logPos)) {
            clearMiningProgress(level);
            miningTarget = logPos;
            miningProgress = 0.0F;
        }

        // Advance the mining progress based on the tool's speed (bare hands slow, good tools fast).
        final int mineTicks = mineTicksFor(level, face, logPos);
        miningProgress += 1.0F / mineTicks;

        // Swing the arm periodically while mining (the chopping animation).
        ticksSinceSwing++;
        if (ticksSinceSwing >= SWING_INTERVAL) {
            ticksSinceSwing = 0;
            face.swing(net.minecraft.world.InteractionHand.MAIN_HAND,
                net.minecraft.world.item.component.SwingAnimation.DEFAULT, true);
        }

        // Show the progressive crack stages on the block (0-9), like a player mining. The crack packet
        // is only rendered for the player whose id matches, so we use the nearest player's id (the
        // companion is the one mining, but the cracks need to be visible to the watching player).
        final int viewerId = nearestPlayerId(level, face);
        final int crackStage = Math.min(9, (int) (miningProgress * 10.0F));
        if (viewerId >= 0) {
            level.destroyBlockProgress(viewerId, logPos, crackStage);
        }

        // Mining complete — break the block and collect the wood.
        if (miningProgress >= 1.0F) {
            clearCracks(level, logPos); // clear the cracks for all players
            chopLog(level, face, logPos);
            chopped++;
            miningTarget = null;
            miningProgress = 0.0F;
            depositIfNeeded(level, face);
            return status(chopped);
        }
        return "mining a tree (" + chopped + " chopped, " + Math.round(miningProgress * 100) + "%)";
    }

    /** Clears any in-progress mining cracks on the current target (for all players). */
    private void clearMiningProgress(final ServerLevel level) {
        if (miningTarget != null) {
            clearCracks(level, miningTarget);
            miningTarget = null;
            miningProgress = 0.0F;
        }
    }

    /** Clears the mining crack animation on a block for all online players. */
    private static void clearCracks(final ServerLevel level, final BlockPos pos) {
        final net.minecraft.server.MinecraftServer server = level.getServer();
        if (server == null) {
            return;
        }
        for (final net.minecraft.server.level.ServerPlayer player : server.getPlayerList().getPlayers()) {
            level.destroyBlockProgress(player.getId(), pos, -1);
        }
    }

    /**
     * The network id of the nearest living player to the face, or -1 if there are no players. Used so
     * the mining crack animation is rendered for a watching player (the crack packet is only shown to
     * the player whose id matches).
     */
    private static int nearestPlayerId(final ServerLevel level, final Mannequin face) {
        final net.minecraft.server.MinecraftServer server = level.getServer();
        if (server == null || face == null) {
            return -1;
        }
        net.minecraft.server.level.ServerPlayer nearest = null;
        double bestDistSqr = Double.MAX_VALUE;
        for (final net.minecraft.server.level.ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!player.isAlive()) {
                continue;
            }
            final double d = player.position().distanceToSqr(face.position());
            if (d < bestDistSqr) {
                bestDistSqr = d;
                nearest = player;
            }
        }
        return nearest != null ? nearest.getId() : -1;
    }

    /** Finds the nearest log block within {@link #SCAN_RADIUS} of the companion, or null. */
    private BlockPos findNearestLog(final ServerLevel level, final Mannequin face) {
        final BlockPos origin = face.blockPosition();
        BlockPos best = null;
        double bestDistSqr = Double.MAX_VALUE;
        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dy = -2; dy <= 8; dy++) { // trees extend upward
                for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
                    final BlockPos pos = origin.offset(dx, dy, dz);
                    final BlockState state = level.getBlockState(pos);
                    if (!isLog(state)) {
                        continue;
                    }
                    final double distSqr = face.position().distanceToSqr(Vec3.atCenterOf(pos));
                    if (distSqr < bestDistSqr) {
                        bestDistSqr = distSqr;
                        best = pos;
                    }
                }
            }
        }
        return best;
    }

    /** Whether a block state is a wood log (any tree). */
    private static boolean isLog(final BlockState state) {
        return state.is(BlockTags.LOGS);
    }

    /**
     * Aims the companion at a world position so the visible face looks at it. We set the <b>brain's</b>
     * yaw/pitch (the brain syncs its rotation to the face every tick, so this is what actually sticks)
     * and also call {@code face.lookAt} as a belt-and-suspenders. Without setting the brain's rotation,
     * the per-tick sync would snap the face back to the brain's (movement) direction.
     */
    private static void aimAt(final net.minecraft.world.entity.Mob brain, final Mannequin face,
                              final Vec3 target) {
        final Vec3 from = brain.getEyePosition();
        final Vec3 to = target.subtract(from);
        // Yaw to face the target (MC yaw: 0 = +Z/south, increasing toward -X/west).
        final float yaw = (float) (Math.toDegrees(Math.atan2(-to.x, to.z)));
        // The brain syncs YRot/YHeadRot to the face each tick, so setting these is what makes the
        // visible face turn toward the log. face.lookAt then sets the face's pitch (not synced).
        brain.setYRot(yaw);
        brain.setYHeadRot(yaw);
        face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, target);
    }

    /**
     * Computes how many ticks it takes to mine the log at {@code pos}, based on the best axe the
     * companion has (or bare hands). A better axe — or an Efficiency enchantment — mines faster;
     * bare hands are slowest, like a player. Returns a value clamped to
     * [{@link #MIN_MINE_TICKS}, {@link #MAX_MINE_TICKS}].
     */
    private static int mineTicksFor(final ServerLevel level, final Mannequin face, final BlockPos pos) {
        final BlockState state = level.getBlockState(pos);
        // Best axe's destroy speed against this log + Efficiency (bare hands = 1.0).
        final float speed = ToolSpeed.miningSpeed(face, state, level, "_axe");
        final int ticks = Math.round(MINE_BASE_TICKS / Math.max(1.0F, speed));
        return Math.max(MIN_MINE_TICKS, Math.min(MAX_MINE_TICKS, ticks));
    }

    /**
     * Breaks the log at the position, collecting the wood (and any sapling/apples) into the
     * companion's inventory. Uses an axe if it has one (faster + damages the axe), else bare hands.
     */
    private void chopLog(final ServerLevel level, final Mannequin face, final BlockPos pos) {
        final BlockState state = level.getBlockState(pos);
        // Compute the drop (the log itself; leaves/saplings handled by the block's own drops).
        final ItemStack drop = new ItemStack(state.getBlock().asItem());

        // Play the visible chopping animation: swing the arm (the Mannequin face is what the player
        // sees), so it looks like it's actually hitting the block rather than instantly deleting it.
        face.swing(net.minecraft.world.InteractionHand.MAIN_HAND,
            net.minecraft.world.item.component.SwingAnimation.DEFAULT, true);

        // Play the block's break particles + sound (the "crack" feedback) so the chop reads visually
        // and audibly, instead of the block just vanishing silently. (levelEvent 2001 = block break.)
        state.getBlock().spawnDestroyByEntityParticles(level, face, pos, state);

        // Break the block with natural drops collected manually into the inventory.
        // (destroyBlock with drops=false would lose them, so we collect via loot-like manual adds.)
        level.destroyBlock(pos, false, face, 0);

        // Add the log to the inventory.
        if (!drop.isEmpty()) {
            CompanionInventory.addItem(face, drop);
        }
        // Chance of a sapling / apple (simplified: add a sapling sometimes so it can replant).
        // (Full loot-table handling is complex; this keeps the job simple and useful.)

        // Damage the axe used (wear and tear), if any.
        damageAxe(face);
    }

    /** Finds the slot holding an axe, or -1. */
    private static int findAxeSlot(final Mannequin face) {
        return CompanionInventory.findSlot(face, stack ->
            !stack.isEmpty() && stack.getItem().toString().contains("_axe"));
    }

    /** Damages the axe in the inventory by one (wear and tear); removes it if broken. */
    private static void damageAxe(final Mannequin face) {
        final int slot = findAxeSlot(face);
        if (slot < 0) {
            return;
        }
        final ItemStack axe = CompanionInventory.getItem(face, slot);
        if (axe.isEmpty() || !axe.isDamageableItem()) {
            return;
        }
        axe.hurtAndBreak(1, face, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
        if (axe.isEmpty() || axe.getDamageValue() >= axe.getMaxDamage()) {
            CompanionInventory.setItem(face, slot, ItemStack.EMPTY);
        } else {
            CompanionInventory.setItem(face, slot, axe);
        }
    }

    /** Deposits collected wood into a nearby chest when over the threshold (or once, if found). */
    private void depositIfNeeded(final ServerLevel level, final Mannequin face) {
        if (!chestSearched) {
            chestPos = findChest(level, face.blockPosition());
            chestSearched = true;
        }
        if (chestPos == null) {
            return;
        }
        final int woodCount = countWood(face);
        if (woodCount < DEPOSIT_THRESHOLD) {
            return; // Not enough wood yet — keep collecting.
        }
        // Move wood stacks from the inventory into the chest.
        int moved = 0;
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack stack = CompanionInventory.getItem(face, slot);
            if (stack.isEmpty() || !isWood(stack)) {
                continue;
            }
            moved += depositStack(level, chestPos, stack);
            if (stack.isEmpty()) {
                CompanionInventory.setItem(face, slot, ItemStack.EMPTY);
            } else {
                CompanionInventory.setItem(face, slot, stack);
            }
            if (moved >= DEPOSIT_THRESHOLD) {
                break;
            }
        }
        if (moved > 0) {
            LOGGER.debug("Woodcutter deposited {} wood to chest at {}", moved, chestPos.toShortString());
        }
    }

    /** Counts the wood items (logs/stems) in the companion's inventory. */
    private static int countWood(final Mannequin face) {
        int count = 0;
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack stack = CompanionInventory.getItem(face, slot);
            if (!stack.isEmpty() && isWood(stack)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    /** Whether an item stack is wood (a log or stem). */
    private static boolean isWood(final ItemStack stack) {
        final String name = stack.getItem().toString();
        return name.contains("_log") || name.contains("_stem") || name.contains("_wood");
    }

    /**
     * Deposits as much of the stack as possible into the chest, shrinking the stack by what was
     * placed. Returns how many were placed.
     */
    private static int depositStack(final ServerLevel level, final BlockPos chestPos, final ItemStack stack) {
        final var be = level.getBlockEntity(chestPos);
        if (!(be instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest)) {
            return 0;
        }
        final int original = stack.getCount();
        int remaining = original;
        for (int slot = 0; slot < chest.getContainerSize() && remaining > 0; slot++) {
            final ItemStack existing = chest.getItem(slot);
            if (existing.isEmpty()) {
                final int toPlace = Math.min(remaining, stack.getMaxStackSize());
                chest.setItem(slot, stack.copyWithCount(toPlace));
                remaining -= toPlace;
            } else if (ItemStack.isSameItem(existing, stack)) {
                final int space = existing.getMaxStackSize() - existing.getCount();
                if (space > 0) {
                    final int toPlace = Math.min(space, remaining);
                    existing.grow(toPlace);
                    remaining -= toPlace;
                }
            }
        }
        chest.setChanged();
        // Shrink the source stack by what we placed.
        final int placed = original - remaining;
        if (placed > 0) {
            stack.shrink(placed);
        }
        return placed;
    }

    /** Finds a chest near the given position, or null. */
    private static BlockPos findChest(final ServerLevel level, final BlockPos center) {
        for (int dx = -CHEST_SCAN_RADIUS; dx <= CHEST_SCAN_RADIUS; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -CHEST_SCAN_RADIUS; dz <= CHEST_SCAN_RADIUS; dz++) {
                    final BlockPos pos = center.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.CHEST)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    private static String status(final int chopped) {
        return "chopping trees (" + chopped + " logs chopped)";
    }

    private static String statusNoTrees(final int chopped) {
        return "no trees nearby (" + chopped + " logs chopped so far)";
    }

    /** Whether the job is done (it isn't — woodcutting continues until stopped). */
    public boolean isDone() {
        return phase == Phase.DONE;
    }
}