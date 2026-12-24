package com.example.companion.job;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The fishing job: an atomized, autonomous process that proves the job pattern. Once set
 * ({@code set_job("fish")}), it runs on its own each server tick:
 *
 * <ol>
 *   <li><b>Detect</b> — scan for water within range and a nearby chest (the catch chest).</li>
 *   <li><b>Walk</b> — pathfind the companion's brain to the water.</li>
 *   <li><b>Cast</b> — face the water and spawn a fishing bobber (visual + the cast).</li>
 *   <li><b>Reel</b> — after a random bite delay, generate a catch.</li>
 *   <li><b>Deposit</b> — put the catch into the chest (or drop it if there's no chest).</li>
 * </ol>
 *
 * <p>The LLM never controls any of this — it just sets the job and observes. This is the
 * "mechanics = code, decisions = LLM" principle in action.</p>
 */
public final class FishingJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(FishingJob.class);

    /** How far (blocks) to scan for water when detecting the fishing area. */
    private static final int WATER_SCAN_RADIUS = 16;
    /** How far (blocks) the companion must be from the water edge to cast. */
    private static final double CAST_REACH = 4.0;
    /** How far (blocks) to look for a catch chest near the water. */
    private static final int CHEST_SCAN_RADIUS = 8;
    /** Ticks the bobber stays in the water before a bite is checked. */
    private static final int CAST_DURATION_TICKS = 40;
    /** Range of bite delays (ticks) after the cast duration, for variety. */
    private static final int BITE_DELAY_MIN = 20;
    private static final int BITE_DELAY_MAX = 100;
    /** How many casts to make in one fishing session before stopping (chest full / done). */
    private static final int CASTS_PER_SESSION = 6;

    /** The job's current phase. */
    public enum Phase { DETECTING, WALKING, CASTING, REELING, DONE }

    private Phase phase = Phase.DETECTING;
    /** The water block the companion is fishing at. */
    private BlockPos waterTarget;
    /** The catch chest (next to the water), or null if none found. */
    private BlockPos chestPos;
    /** Ticks spent in the current phase. */
    private int ticksInPhase = 0;
    /** Casts completed this session. */
    private int castsDone = 0;
    /** The bite delay for the current cast (set when casting). */
    private int biteDelayTicks = 0;
    /** The bobber entity spawned for the current cast (client-side visual). */
    private net.minecraft.world.entity.Entity bobber;

    /**
     * Advances the job by one server tick. Called from the orchestrator while this job is active.
     *
     * @return a short status string for {@code view_job} (e.g. "walking to water", "casting").
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        ticksInPhase++;
        switch (phase) {
            case DETECTING -> detect(level, face);
            case WALKING -> walk(level, brain, face);
            case CASTING -> cast(level, brain, face);
            case REELING -> reel(level, face);
            case DONE -> { /* nothing */ }
        }
        return status();
    }

    /** Phase 1: find water to fish at and a chest to deposit into. */
    private void detect(final ServerLevel level, final Mannequin face) {
        waterTarget = findWater(level, face.blockPosition());
        if (waterTarget == null) {
            // No water anywhere near — the job can't run. Report and stop.
            phase = Phase.DONE;
            LOGGER.info("Fishing job: no water found near {}", face.blockPosition().toShortString());
            return;
        }
        chestPos = findChest(level, waterTarget);
        phase = Phase.WALKING;
        ticksInPhase = 0;
        LOGGER.info("Fishing job: detected water at {}, chest at {}",
            waterTarget.toShortString(), chestPos == null ? "none" : chestPos.toShortString());
    }

    /** Phase 2: pathfind the brain toward the water; switch to casting when close enough. */
    private void walk(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (waterTarget == null) {
            phase = Phase.DETECTING;
            return;
        }
        final Vec3 target = Vec3.atCenterOf(waterTarget);
        final double distSqr = brain.position().distanceToSqr(target);
        if (distSqr <= CAST_REACH * CAST_REACH) {
            // Close enough to cast.
            face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, target);
            phase = Phase.CASTING;
            ticksInPhase = 0;
            return;
        }
        // Keep the path active toward the water.
        if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
            brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
        }
    }

    /** Phase 3: cast — spawn a bobber in the water and wait for a bite. */
    private void cast(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (waterTarget == null) {
            phase = Phase.DETECTING;
            return;
        }
        if (ticksInPhase == 1) {
            // Just started casting: face the water and spawn the bobber just above it.
            face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(waterTarget));
            spawnBobber(level, waterTarget);
            biteDelayTicks = CAST_DURATION_TICKS
                + BITE_DELAY_MIN + (int) (Math.random() * (BITE_DELAY_MAX - BITE_DELAY_MIN));
        }
        if (ticksInPhase >= biteDelayTicks) {
            // Bite! Reel it in.
            removeBobber();
            phase = Phase.REELING;
            ticksInPhase = 0;
        }
    }

    /** Phase 4: reel in — generate a catch and deposit it. Then cast again or finish. */
    private void reel(final ServerLevel level, final Mannequin face) {
        final ItemStack catchItem = pickCatch();
        deposit(level, face, catchItem);
        castsDone++;

        if (castsDone >= CASTS_PER_SESSION) {
            phase = Phase.DONE;
            LOGGER.info("Fishing job: session complete ({} casts)", castsDone);
        } else {
            // Cast again.
            phase = Phase.CASTING;
            ticksInPhase = 0;
        }
    }

    /** Picks a fish type to catch (mostly cod/salmon, occasionally something nicer). */
    private ItemStack pickCatch() {
        final int roll = (int) (Math.random() * 10);
        final net.minecraft.world.item.Item item;
        if (roll == 0) {
            item = Items.PUFFERFISH;
        } else if (roll <= 2) {
            item = Items.SALMON;
        } else if (roll <= 4) {
            item = Items.TROPICAL_FISH;
        } else {
            item = Items.COD;
        }
        return new ItemStack(item);
    }

    /** Deposits the catch into the chest if there is one, otherwise drops it at the face's feet. */
    private void deposit(final ServerLevel level, final Mannequin face, final ItemStack item) {
        if (chestPos != null) {
            final var blockEntity = level.getBlockEntity(chestPos);
            if (blockEntity instanceof ChestBlockEntity chest) {
                if (addItemToContainer(chest, item)) {
                    LOGGER.debug("Fishing job: deposited {} into chest at {}",
                        item.getDisplayName().getString(), chestPos.toShortString());
                    return;
                }
            }
            // Chest gone or full — fall through to drop.
        }
        // No chest (or full): drop the item at the companion's feet.
        net.minecraft.world.entity.item.ItemEntity dropped = new net.minecraft.world.entity.item.ItemEntity(
            level, face.getX(), face.getY() + 0.5, face.getZ(), item);
        dropped.setPickUpDelay(20);
        level.addFreshEntity(dropped);
    }

    /** Adds an item to a chest container, filling the first available slot. Returns true on success. */
    private boolean addItemToContainer(final ChestBlockEntity chest, final ItemStack item) {
        final int size = chest.getContainerSize();
        for (int slot = 0; slot < size; slot++) {
            final ItemStack existing = chest.getItem(slot);
            if (existing.isEmpty()) {
                chest.setItem(slot, item.copy());
                chest.setChanged();
                return true;
            }
            if (ItemStack.isSameItemSameComponents(existing, item)
                && existing.getCount() < existing.getMaxStackSize()) {
                existing.grow(1);
                chest.setItem(slot, existing);
                chest.setChanged();
                return true;
            }
        }
        return false; // Full.
    }

    /** Spawns a fishing bobber entity just above the water target (client-side visual). */
    private void spawnBobber(final ServerLevel level, final BlockPos water) {
        removeBobber();
        // Visual stand-in for the bobber: a floating item entity above the water.
        final net.minecraft.world.entity.item.ItemEntity bobberEntity =
            new net.minecraft.world.entity.item.ItemEntity(level,
                water.getX() + 0.5, water.getY() + 1.0, water.getZ() + 0.5,
                new ItemStack(Items.FISHING_ROD));
        bobberEntity.setPickUpDelay(200);
        bobberEntity.setNoGravity(true);
        bobberEntity.setDeltaMovement(Vec3.ZERO);
        level.addFreshEntity(bobberEntity);
        bobber = bobberEntity;
    }

    /** Removes the current bobber, if any. */
    private void removeBobber() {
        if (bobber != null && !bobber.isRemoved()) {
            bobber.discard();
        }
        bobber = null;
    }

    /** Finds a water block within scan radius of the origin, or null. */
    private static BlockPos findWater(final ServerLevel level, final BlockPos origin) {
        for (int dx = -WATER_SCAN_RADIUS; dx <= WATER_SCAN_RADIUS; dx++) {
            for (int dy = -WATER_SCAN_RADIUS; dy <= WATER_SCAN_RADIUS; dy++) {
                for (int dz = -WATER_SCAN_RADIUS; dz <= WATER_SCAN_RADIUS; dz++) {
                    final BlockPos pos = origin.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.WATER)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    /** Finds a chest near the given position (the catch chest), or null. */
    private static BlockPos findChest(final ServerLevel level, final BlockPos near) {
        for (int dx = -CHEST_SCAN_RADIUS; dx <= CHEST_SCAN_RADIUS; dx++) {
            for (int dy = -CHEST_SCAN_RADIUS; dy <= CHEST_SCAN_RADIUS; dy++) {
                for (int dz = -CHEST_SCAN_RADIUS; dz <= CHEST_SCAN_RADIUS; dz++) {
                    final BlockPos pos = near.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.CHEST)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    /** A short human-readable status for {@code view_job}. */
    public String status() {
        return switch (phase) {
            case DETECTING -> "looking for water";
            case WALKING -> "walking to the water";
            case CASTING -> "casting / waiting for a bite";
            case REELING -> "reeling in a catch";
            case DONE -> castsDone > 0
                ? "done (" + castsDone + " catch/catches this session)"
                : "done (no catch)";
        };
    }

    public boolean isDone() {
        return phase == Phase.DONE;
    }
}