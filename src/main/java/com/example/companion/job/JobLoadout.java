package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.List;

/**
 * Per-job equipment loadouts: when the companion switches to a job, it heads home, equips the gear
 * that job needs (grabbed from the home chests), and stashes the rest back at home. So the
 * companion doesn't haul everything around — it carries only what the current job uses.
 *
 * <p>Loadouts:</p>
 * <ul>
 *   <li><b>Mining/quarry</b> — a stack of torches, 2 stone pickaxes (cheap blocks), and the
 *       highest-tier pick available (iron preferred; diamond saved for diamond ore).</li>
 *   <li><b>Fishing</b> — a fishing rod (drop mining gear).</li>
 *   <li><b>Farming</b> — a hoe + seeds (drop mining gear).</li>
 * </ul>
 *
 * <p>Gear the job doesn't need is stashed back into the home chests (not kept in inventory).</p>
 */
public final class JobLoadout {
    private static final Logger LOGGER = LoggerFactory.getLogger(JobLoadout.class);

    /** How far (blocks) to scan the home area for chests when equipping/stashing. */
    private static final int SCAN_RADIUS = 12;
    /** Torches to grab for mining. */
    private static final int MINING_TORCHES = 16;
    /** Stone pickaxes to grab for cheap blocks. */
    private static final int MINING_STONE_PICKS = 2;

    private JobLoadout() {}

    /**
     * Equips the loadout for the given job: grabs the needed gear from the home chests and stashes
     * gear the job doesn't need back into them. Call this when the companion arrives home for a
     * job switch.
     *
     * @param job the job id ("quarry", "fish", "farm", etc.)
     */
    public static void equip(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                             final String job) {
        final DesignatedArea.Area home = areas.find(DesignatedArea.Type.HOME);
        if (home == null) {
            LOGGER.debug("Loadout: no home area designated; skipping equip");
            return;
        }

        // First, stash all current gear back into the home chests (so we start clean).
        stashAll(level, face, home.center());

        // Then grab the gear this job needs.
        switch (job) {
            case "quarry" -> equipMining(level, face, home.center());
            case "fish" -> grab(level, face, home.center(), Items.FISHING_ROD, 1);
            case "farm" -> {
                grab(level, face, home.center(), Items.IRON_HOE, 1);
                grabSeeds(level, face, home.center());
            }
            default -> { /* no specific loadout — carry nothing special */ }
        }
        LOGGER.info("Loadout: equipped gear for job '{}'", job);
    }

    /** Equips the mining loadout: torches + stone picks + highest-tier pick. */
    private static void equipMining(final ServerLevel level, final Mannequin face, final BlockPos home) {
        grab(level, face, home, Items.TORCH, MINING_TORCHES);
        // 2 stone pickaxes for cheap blocks.
        grabPickaxe(level, face, home, Items.STONE_PICKAXE, MINING_STONE_PICKS);
        // The highest-tier pick available (iron preferred; diamond saved — only grab if no iron).
        // Iron first; if no iron, the stone picks cover it. Diamond is saved for diamond ore.
        grabPickaxe(level, face, home, Items.IRON_PICKAXE, 1);
    }

    /** Grabs up to {@code count} of an item from the home chests into the inventory. */
    private static void grab(final ServerLevel level, final Mannequin face, final BlockPos home,
                             final Item item, final int count) {
        int grabbed = 0;
        for (final ChestBlockEntity chest : findChests(level, home)) {
            for (int slot = 0; slot < chest.getContainerSize() && grabbed < count; slot++) {
                final ItemStack stack = chest.getItem(slot);
                if (stack.is(item)) {
                    final int take = Math.min(stack.getCount(), count - grabbed);
                    final ItemStack got = stack.copy();
                    got.setCount(take);
                    stack.shrink(take);
                    chest.setItem(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
                    chest.setChanged();
                    CompanionInventory.addItem(face, got);
                    grabbed += take;
                }
            }
        }
    }

    /** Grabs up to {@code count} pickaxes of a specific type from the home chests. */
    private static void grabPickaxe(final ServerLevel level, final Mannequin face, final BlockPos home,
                                    final Item pickaxe, final int count) {
        grab(level, face, home, pickaxe, count);
    }

    /** Grabs some seeds (wheat/carrot/potato/beetroot) for farming. */
    private static void grabSeeds(final ServerLevel level, final Mannequin face, final BlockPos home) {
        grab(level, face, home, Items.WHEAT_SEEDS, 8);
        grab(level, face, home, Items.CARROT, 8);
        grab(level, face, home, Items.POTATO, 8);
    }

    /** Stashes all the companion's gear back into the home chests (so it carries only the loadout). */
    private static void stashAll(final ServerLevel level, final Mannequin face, final BlockPos home) {
        final List<ChestBlockEntity> chests = findChests(level, home);
        if (chests.isEmpty()) {
            return;
        }
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack item = CompanionInventory.getItem(face, slot);
            if (item.isEmpty()) {
                continue;
            }
            // Stash into the first chest with room.
            boolean stashed = false;
            for (final ChestBlockEntity chest : chests) {
                if (addItem(chest, item)) {
                    stashed = true;
                    break;
                }
            }
            if (!stashed) {
                // No room — drop at the companion's feet so nothing is lost.
                final net.minecraft.world.entity.item.ItemEntity dropped =
                    new net.minecraft.world.entity.item.ItemEntity(level, face.getX(), face.getY() + 0.5,
                        face.getZ(), item);
                dropped.setPickUpDelay(20);
                level.addFreshEntity(dropped);
            }
            CompanionInventory.setItem(face, slot, ItemStack.EMPTY);
        }
    }

    /** Finds the chests near the home center. */
    private static List<ChestBlockEntity> findChests(final ServerLevel level, final BlockPos home) {
        final List<ChestBlockEntity> result = new java.util.ArrayList<>();
        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dy = -SCAN_RADIUS; dy <= SCAN_RADIUS; dy++) {
                for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
                    final BlockPos pos = home.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.CHEST)) {
                        final var be = level.getBlockEntity(pos);
                        if (be instanceof ChestBlockEntity chest) {
                            result.add(chest);
                        }
                    }
                }
            }
        }
        return result;
    }

    /** Adds an item to a chest, filling the first available slot. Returns true on success. */
    private static boolean addItem(final ChestBlockEntity chest, final ItemStack item) {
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
}