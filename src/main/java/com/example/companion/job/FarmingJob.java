package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The farming job: an atomized, autonomous process that runs at a designated farm area. Once set
 * ({@code set_job("farm")}), it runs on its own each server tick:
 *
 * <ol>
 *   <li><b>Go</b> — pathfind the companion's brain to the designated farm area.</li>
 *   <li><b>Tend</b> — for each farmland spot: plant seeds if empty, or harvest a grown crop and
 *       replant.</li>
 *   <li><b>Deposit</b> — put the harvest into a nearby chest (the farm chest), or drop it.</li>
 * </ol>
 *
 * <p>The companion needs seeds in its inventory to plant (from its starter kit or gathered). The
 * LLM never controls the farming — it just sets the job and observes.</p>
 */
public final class FarmingJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(FarmingJob.class);

    /** How close (blocks) the companion must be to the farm area to start tending. */
    private static final double TEND_REACH = 6.0;
    /** How far (blocks) to scan for farmland/crops around the companion while tending. */
    private static final int TEND_SCAN_RADIUS = 6;
    /** How far (blocks) to look for the farm chest. */
    private static final int CHEST_SCAN_RADIUS = 10;
    /**
     * Base tending interval (ticks) — the denominator for the tool-scaled rate. A better hoe tends
     * faster: {@code interval = clamp(TEND_SPEED_K / hoeSpeed, MIN, MAX)}. With TEND_SPEED_K = 40:
     * bare hands (speed 1) ≈ 40 ticks, wooden hoe (2) ≈ 20, stone (4) ≈ 10, iron (6) ≈ 7,
     * diamond (8) ≈ 5, diamond + Efficiency I (9) ≈ 4.
     */
    private static final float TEND_SPEED_K = 40.0F;
    /** Fastest allowed tend interval (ticks). */
    private static final int MIN_TEND_INTERVAL = 4;
    /** Slowest allowed tend interval (ticks) — bare hands are slow but not absurdly so. */
    private static final int MAX_TEND_INTERVAL = 40;

    /** The job's current phase. */
    public enum Phase { TRAVELING, TENDING, DONE }

    private Phase phase = Phase.TRAVELING;
    private int ticksInPhase = 0;
    /** The designated farm area center (resolved on start). */
    private BlockPos farmCenter;
    /** The farm chest (next to the farm), or null. */
    private BlockPos chestPos;
    /** Crops harvested this session. */
    private int harvested = 0;

    /**
     * Starts the job: resolves the designated farm area and chest.
     *
     * @return a result string, or an error if no farm area is designated.
     */
    public String start(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                        final net.minecraft.server.MinecraftServer server) {
        final DesignatedArea.Area farm = areas.find(DesignatedArea.Type.FARM);
        if (farm == null) {
            phase = Phase.DONE;
            return "There's no farm area designated yet. Ask the player to mark the farm first "
                + "(stand in it and say 'this is our farm').";
        }
        farmCenter = farm.center();
        chestPos = findChest(level, farmCenter);
        phase = Phase.TRAVELING;
        ticksInPhase = 0;
        LOGGER.info("Farming job: farm at {}, chest at {}",
            farmCenter.toShortString(), chestPos == null ? "none" : chestPos.toShortString());
        return "Heading to the farm area" + (chestPos != null ? " (farm chest found)" : "") + ".";
    }

    /**
     * Advances the job by one server tick.
     *
     * @return a short status string for {@code view_job}.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        ticksInPhase++;
        switch (phase) {
            case TRAVELING -> travel(level, brain, face);
            case TENDING -> tend(level, face);
            case DONE -> { /* nothing */ }
        }
        return status();
    }

    /** Phase 1: pathfind to the farm area; switch to tending when close. */
    private void travel(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (farmCenter == null) {
            phase = Phase.DONE;
            return;
        }
        final Vec3 target = Vec3.atCenterOf(farmCenter);
        final double distSqr = brain.position().distanceToSqr(target);
        if (distSqr <= TEND_REACH * TEND_REACH) {
            phase = Phase.TENDING;
            ticksInPhase = 0;
            return;
        }
        if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
            brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
        }
    }

    /**
     * The tending interval (ticks between tend passes), scaled by the best hoe the companion has —
     * a better hoe (or Efficiency) tends faster, bare hands are slowest, like a player. Uses the
     * hoe's destroy speed against farmland (the block it actually works on) as the reference.
     */
    private static int tendInterval(final ServerLevel level, final Mannequin face) {
        final float speed = ToolSpeed.miningSpeed(face, level.getBlockState(face.blockPosition()),
            level, "_hoe");
        final int interval = Math.round(TEND_SPEED_K / Math.max(1.0F, speed));
        return Math.max(MIN_TEND_INTERVAL, Math.min(MAX_TEND_INTERVAL, interval));
    }

    /** Phase 2: tend the farm — plant empty farmland, harvest+replant grown crops. */
    private void tend(final ServerLevel level, final Mannequin face) {
        if (ticksInPhase < tendInterval(level, face)) {
            return; // Pace the tending so we don't spam block updates.
        }
        ticksInPhase = 0;

        final BlockPos origin = face.blockPosition();
        for (int dx = -TEND_SCAN_RADIUS; dx <= TEND_SCAN_RADIUS; dx++) {
            for (int dy = -2; dy <= 1; dy++) {
                for (int dz = -TEND_SCAN_RADIUS; dz <= TEND_SCAN_RADIUS; dz++) {
                    final BlockPos pos = origin.offset(dx, dy, dz);
                    tendBlock(level, face, pos);
                }
            }
        }
    }

    /** Tends a single block: plant if empty farmland, or harvest+replant if a grown crop. */
    private void tendBlock(final ServerLevel level, final Mannequin face, final BlockPos pos) {
        final BlockState state = level.getBlockState(pos);
        final Block block = state.getBlock();

        if (block == Blocks.FARMLAND) {
            // Empty farmland: plant seeds if we have them.
            final BlockState above = level.getBlockState(pos.above());
            if (above.isAir()) {
                final ItemStack seeds = findSeeds(face);
                if (!seeds.isEmpty()) {
                    final Block cropBlock = getCropBlock(seeds.getItem());
                    if (cropBlock != null) {
                        level.setBlock(pos.above(), cropBlock.defaultBlockState(), 3);
                        seeds.shrink(1);
                        CompanionInventory.setItem(face, findSeedSlot(face),
                            seeds.isEmpty() ? ItemStack.EMPTY : seeds);
                    }
                }
            }
        } else if (block instanceof CropBlock crop && crop.isMaxAge(state)) {
            // Grown crop: harvest it, deposit, and replant.
            final net.minecraft.world.item.Item produce = getProduceItem(block);
            if (produce != null) {
                deposit(level, face, new ItemStack(produce));
                harvested++;
            }
            // Replant: reset the crop to age 0.
            level.setBlock(pos, crop.getStateForAge(0), 3);
            LOGGER.debug("Farming job: harvested a crop at {}", pos.toShortString());
        }
    }

    /** Finds a seed item in the companion's inventory, or ItemStack.EMPTY. */
    private ItemStack findSeeds(final Mannequin face) {
        for (final net.minecraft.world.item.Item seed : new net.minecraft.world.item.Item[]{
                Items.WHEAT_SEEDS, Items.CARROT, Items.POTATO, Items.BEETROOT_SEEDS}) {
            final int slot = CompanionInventory.findSlot(face, stack -> stack.is(seed));
            if (slot >= 0) {
                return CompanionInventory.getItem(face, slot);
            }
        }
        return ItemStack.EMPTY;
    }

    /** Finds the inventory slot holding a seed item, or -1. */
    private int findSeedSlot(final Mannequin face) {
        for (final net.minecraft.world.item.Item seed : new net.minecraft.world.item.Item[]{
                Items.WHEAT_SEEDS, Items.CARROT, Items.POTATO, Items.BEETROOT_SEEDS}) {
            final int slot = CompanionInventory.findSlot(face, stack -> stack.is(seed));
            if (slot >= 0) {
                return slot;
            }
        }
        return -1;
    }

    /** Maps a seed item to its crop block, or null if not a seed. */
    private Block getCropBlock(final net.minecraft.world.item.Item item) {
        if (item == Items.WHEAT_SEEDS) {
            return Blocks.WHEAT;
        }
        if (item == Items.CARROT) {
            return Blocks.CARROTS;
        }
        if (item == Items.POTATO) {
            return Blocks.POTATOES;
        }
        if (item == Items.BEETROOT_SEEDS) {
            return Blocks.BEETROOTS;
        }
        return null;
    }

    /** Maps a crop block to its produce item, or null if not a known crop. */
    private net.minecraft.world.item.Item getProduceItem(final Block block) {
        if (block == Blocks.WHEAT) {
            return Items.WHEAT;
        }
        if (block == Blocks.CARROTS) {
            return Items.CARROT;
        }
        if (block == Blocks.POTATOES) {
            return Items.POTATO;
        }
        if (block == Blocks.BEETROOTS) {
            return Items.BEETROOT;
        }
        return null;
    }

    /** Deposits produce into the farm chest if there is one, otherwise drops it. */
    private void deposit(final ServerLevel level, final Mannequin face, final ItemStack item) {
        if (chestPos != null) {
            final var blockEntity = level.getBlockEntity(chestPos);
            if (blockEntity instanceof ChestBlockEntity chest && addItemToContainer(chest, item)) {
                return;
            }
        }
        final net.minecraft.world.entity.item.ItemEntity dropped = new net.minecraft.world.entity.item.ItemEntity(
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
        return false;
    }

    /** Finds a chest near the given position (the farm chest), or null. */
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
            case TRAVELING -> "heading to the farm";
            case TENDING -> "tending the farm" + (harvested > 0 ? " (" + harvested + " harvested)" : "");
            case DONE -> harvested > 0 ? "done (" + harvested + " harvested)" : "done";
        };
    }

    public boolean isDone() {
        return phase == Phase.DONE;
    }
}