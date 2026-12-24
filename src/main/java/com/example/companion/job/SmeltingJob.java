package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The smelting job: an atomized, autonomous process that runs at a designated furnace area. Once
 * set ({@code set_job("smelt")}), it runs on its own each server tick:
 *
 * <ol>
 *   <li><b>Go</b> — pathfind the companion's brain to the designated furnace area.</li>
 *   <li><b>Load</b> — move smeltable items (raw ores, raw food) from a source chest into a
 *       furnace's input slot, with coal as fuel. The vanilla furnace does the smelting.</li>
 *   <li><b>Collect</b> — periodically pull smelted output from the furnace into an output chest.</li>
 * </ol>
 *
 * <p>Smelting uses a simple known-item mapping (raw iron/gold/copper → ingots, raw food → cooked)
 * rather than a full recipe lookup, which is reliable and avoids recipe-system complexity. The LLM
 * never controls the smelting — it just sets the job and observes.</p>
 */
public final class SmeltingJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(SmeltingJob.class);

    /** How close (blocks) the companion must be to the furnace area to start. */
    private static final double WORK_REACH = 6.0;
    /** How far (blocks) to scan for furnaces/chests around the area center. */
    private static final int SCAN_RADIUS = 10;
    /** Ticks between load/collect passes. */
    private static final int WORK_INTERVAL_TICKS = 40;

    /** Furnace slot indices. */
    private static final int SLOT_INPUT = 0;
    private static final int SLOT_FUEL = 1;
    private static final int SLOT_RESULT = 2;

    /** The job's current phase. */
    public enum Phase { TRAVELING, WORKING, DONE }

    private Phase phase = Phase.TRAVELING;
    private int ticksInPhase = 0;
    private BlockPos furnaceCenter;
    /** The furnace block we're loading/collecting from. */
    private BlockPos furnacePos;
    /** The source chest (input materials), or null. */
    private BlockPos sourceChest;
    /** The output chest (smelted goods), or null. */
    private BlockPos outputChest;
    /** Items smelted this session. */
    private int smelted = 0;

    /**
     * Starts the job: resolves the designated furnace area and nearby furnace/chests.
     */
    public String start(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                        final net.minecraft.server.MinecraftServer server) {
        final DesignatedArea.Area area = areas.find(DesignatedArea.Type.FURNACE);
        if (area == null) {
            phase = Phase.DONE;
            return "There's no furnace area designated yet. Ask the player to mark the furnace room "
                + "first (stand in it and say 'this is our furnace room').";
        }
        furnaceCenter = area.center();
        furnacePos = findFurnace(level, furnaceCenter);
        if (furnacePos == null) {
            phase = Phase.DONE;
            return "I don't see any furnaces near the designated furnace area.";
        }
        sourceChest = findChest(level, furnacePos);
        outputChest = sourceChest; // Use the same chest for input and output for simplicity.
        phase = Phase.TRAVELING;
        ticksInPhase = 0;
        LOGGER.info("Smelting job: furnace at {}, chest at {}",
            furnacePos.toShortString(), sourceChest == null ? "none" : sourceChest.toShortString());
        return "Heading to the furnace area.";
    }

    /**
     * Advances the job by one server tick.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        ticksInPhase++;
        switch (phase) {
            case TRAVELING -> travel(level, brain, face);
            case WORKING -> work(level, face);
            case DONE -> { /* nothing */ }
        }
        return status();
    }

    /** Phase 1: pathfind to the furnace area; switch to working when close. */
    private void travel(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (furnaceCenter == null) {
            phase = Phase.DONE;
            return;
        }
        final Vec3 target = Vec3.atCenterOf(furnaceCenter);
        if (brain.position().distanceToSqr(target) <= WORK_REACH * WORK_REACH) {
            phase = Phase.WORKING;
            ticksInPhase = 0;
            return;
        }
        if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
            brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
        }
    }

    /** Phase 2: load smeltables into the furnace and collect output. */
    private void work(final ServerLevel level, final Mannequin face) {
        if (ticksInPhase < WORK_INTERVAL_TICKS || furnacePos == null) {
            return;
        }
        ticksInPhase = 0;

        final var blockEntity = level.getBlockEntity(furnacePos);
        if (!(blockEntity instanceof AbstractFurnaceBlockEntity furnace)) {
            return; // Furnace gone.
        }

        // Collect smelted output first.
        collectOutput(level, furnace);

        // Load: move a smeltable item from the source chest into the input slot, and coal as fuel.
        loadFurnace(level, furnace, face);
    }

    /** Moves a smeltable item from the source chest into the furnace input, plus fuel. */
    private void loadFurnace(final ServerLevel level, final AbstractFurnaceBlockEntity furnace,
                             final Mannequin face) {
        if (sourceChest == null) {
            return;
        }
        // Only load if the input slot is empty (one at a time).
        if (!furnace.getItem(SLOT_INPUT).isEmpty()) {
            return;
        }
        final var chestEntity = level.getBlockEntity(sourceChest);
        if (!(chestEntity instanceof ChestBlockEntity chest)) {
            return;
        }

        // Find a smeltable item in the chest.
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            final ItemStack item = chest.getItem(slot);
            if (item.isEmpty() || !isSmeltable(item.getItem())) {
                continue;
            }
            // Move one into the furnace input.
            final ItemStack toSmelt = item.copy();
            toSmelt.setCount(1);
            item.shrink(1);
            chest.setItem(slot, item.isEmpty() ? ItemStack.EMPTY : item);
            chest.setChanged();
            furnace.setItem(SLOT_INPUT, toSmelt);

            // Add fuel if the fuel slot is empty.
            if (furnace.getItem(SLOT_FUEL).isEmpty()) {
                addFuel(furnace, face);
            }
            LOGGER.debug("Smelting job: loading {} into furnace", toSmelt.getDisplayName().getString());
            return;
        }
    }

    /** Adds fuel (coal/charcoal) to the furnace, sourced from the source chest or the inventory. */
    private void addFuel(final AbstractFurnaceBlockEntity furnace, final Mannequin face) {
        // Try the source chest first, then the companion's own inventory.
        if (sourceChest != null) {
            final var chestEntity = face.level().getBlockEntity(sourceChest);
            if (chestEntity instanceof ChestBlockEntity chest) {
                for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                    final ItemStack item = chest.getItem(slot);
                    if (isFuel(item.getItem())) {
                        final ItemStack fuel = item.copy();
                        fuel.setCount(1);
                        item.shrink(1);
                        chest.setItem(slot, item.isEmpty() ? ItemStack.EMPTY : item);
                        chest.setChanged();
                        furnace.setItem(SLOT_FUEL, fuel);
                        return;
                    }
                }
            }
        }
        // Fall back to the companion's inventory.
        for (final Item fuelItem : new Item[]{Items.COAL, Items.CHARCOAL}) {
            final int slot = CompanionInventory.findSlot(face, stack -> stack.is(fuelItem));
            if (slot >= 0) {
                final ItemStack fuel = CompanionInventory.getItem(face, slot).copy();
                fuel.setCount(1);
                CompanionInventory.removeItem(face, fuelItem, 1);
                furnace.setItem(SLOT_FUEL, fuel);
                return;
            }
        }
    }

    /** Whether the given item is a furnace fuel. */
    private boolean isFuel(final Item item) {
        return item == Items.COAL || item == Items.CHARCOAL || item == Items.COAL_BLOCK;
    }

    /** Pulls smelted output from the furnace into the output chest. */
    private void collectOutput(final ServerLevel level, final AbstractFurnaceBlockEntity furnace) {
        final ItemStack result = furnace.getItem(SLOT_RESULT);
        if (result.isEmpty()) {
            return;
        }
        if (outputChest != null) {
            final var chestEntity = level.getBlockEntity(outputChest);
            if (chestEntity instanceof ChestBlockEntity chest && addItemToContainer(chest, result)) {
                furnace.setItem(SLOT_RESULT, ItemStack.EMPTY);
                smelted++;
                return;
            }
        }
        // No output chest (or full): leave it in the furnace.
    }

    /** Whether the given item is smeltable (a simple known-item mapping). */
    private boolean isSmeltable(final Item item) {
        return item == Items.RAW_IRON || item == Items.RAW_GOLD || item == Items.RAW_COPPER
            || item == Items.BEEF || item == Items.PORKCHOP || item == Items.CHICKEN
            || item == Items.MUTTON || item == Items.RABBIT || item == Items.COD
            || item == Items.SALMON;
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
                existing.grow(item.getCount());
                chest.setItem(slot, existing);
                chest.setChanged();
                return true;
            }
        }
        return false;
    }

    /** Finds a furnace near the given position, or null. */
    private static BlockPos findFurnace(final ServerLevel level, final BlockPos near) {
        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dy = -SCAN_RADIUS; dy <= SCAN_RADIUS; dy++) {
                for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
                    final BlockPos pos = near.offset(dx, dy, dz);
                    final Block block = level.getBlockState(pos).getBlock();
                    if (block == Blocks.FURNACE || block == Blocks.BLAST_FURNACE || block == Blocks.SMOKER) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    /** Finds a chest near the given position, or null. */
    private static BlockPos findChest(final ServerLevel level, final BlockPos near) {
        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dy = -SCAN_RADIUS; dy <= SCAN_RADIUS; dy++) {
                for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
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
            case TRAVELING -> "heading to the furnace area";
            case WORKING -> "smelting" + (smelted > 0 ? " (" + smelted + " smelted)" : "");
            case DONE -> smelted > 0 ? "done (" + smelted + " smelted)" : "done";
        };
    }

    public boolean isDone() {
        return phase == Phase.DONE;
    }
}