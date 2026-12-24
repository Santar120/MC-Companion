package com.example.companion;

import com.example.companion.job.ChestSorter;
import com.example.companion.job.DesignatedArea;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * Dumps the companion's non-important inventory items into the home area's labeled chests, keeping
 * only what it needs (tools, armor, food, torches, building material). This is the "dump your junk"
 * behavior: when the companion's inventory is full, it heads home and unloads into the sign-labeled
 * chests (using the same category matching as the organize job), retaining its keep-items.
 *
 * <p>Items that don't match any labeled chest are dropped at the companion's feet (so nothing is
 * lost). Important items are never dumped.</p>
 */
public final class DumpInventory {
    private static final Logger LOGGER = LoggerFactory.getLogger(DumpInventory.class);

    /** How far (blocks) to scan for the home area's chests. */
    private static final int SCAN_RADIUS = 12;

    private DumpInventory() {}

    /**
     * Dumps the companion's non-important items into the home area's labeled chests. Returns the
     * number of items dumped.
     */
    public static int dump(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                           final net.minecraft.server.MinecraftServer server) {
        final DesignatedArea.Area home = areas.find(DesignatedArea.Type.HOME);
        if (home == null) {
            LOGGER.debug("Dump: no home area designated; can't dump");
            return 0;
        }

        // Collect the home area's labeled chests.
        final List<LabeledChest> labeledChests = collectLabeledChests(level, home.center());
        if (labeledChests.isEmpty()) {
            LOGGER.debug("Dump: no labeled chests near home");
            return 0;
        }

        int dumped = 0;
        // Iterate the inventory; dump non-important items into matching chests.
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack item = CompanionInventory.getItem(face, slot);
            if (item.isEmpty() || CompanionInventory.isImportant(item)) {
                continue; // Keep important items; skip empty.
            }

            // Find a labeled chest that accepts this item (category match).
            boolean placed = false;
            for (final LabeledChest labeled : labeledChests) {
                if (ChestSorter.belongs(labeled.label, item.getItem())) {
                    if (addItem(labeled.chest, item)) {
                        dumped++;
                        placed = true;
                        break;
                    }
                }
            }

            if (placed) {
                // Clear the slot (the item went into a chest).
                CompanionInventory.setItem(face, slot, ItemStack.EMPTY);
            } else {
                // No matching chest — drop it at the companion's feet so nothing is lost.
                dropAt(level, face, item);
                CompanionInventory.setItem(face, slot, ItemStack.EMPTY);
                dumped++;
            }
        }

        LOGGER.info("Dump: dumped {} item(s) into home chests", dumped);
        return dumped;
    }

    /** Collects the labeled chests (chest + sign label) near the given center. */
    private static List<LabeledChest> collectLabeledChests(final ServerLevel level, final BlockPos center) {
        final List<LabeledChest> result = new ArrayList<>();
        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dy = -SCAN_RADIUS; dy <= SCAN_RADIUS; dy++) {
                for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
                    final BlockPos pos = center.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.CHEST)) {
                        final var be = level.getBlockEntity(pos);
                        if (be instanceof ChestBlockEntity chest) {
                            final String label = findSignLabel(level, pos);
                            if (label != null && !label.isEmpty()) {
                                result.add(new LabeledChest(chest, label));
                            }
                        }
                    }
                }
            }
        }
        return result;
    }

    /** Reads the first-line label from a sign next to the given chest, or null. */
    private static String findSignLabel(final ServerLevel level, final BlockPos chestPos) {
        final BlockPos[] candidates = {
            chestPos.above(), chestPos.above(2),
            chestPos.offset(1, 0, 0), chestPos.offset(-1, 0, 0),
            chestPos.offset(0, 0, 1), chestPos.offset(0, 0, -1)
        };
        for (final BlockPos pos : candidates) {
            final var be = level.getBlockEntity(pos);
            if (be instanceof SignBlockEntity sign) {
                final SignText text = sign.getText(net.minecraft.world.level.block.entity.SignTextSlot.FRONT);
                if (text != null) {
                    final List<net.minecraft.network.chat.Component> messages = text.getMessages(false);
                    if (messages != null && !messages.isEmpty()) {
                        final String first = messages.get(0).getString();
                        if (first != null && !first.isBlank()) {
                            return first.trim();
                        }
                    }
                }
            }
        }
        return null;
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

    /** Drops an item at the companion's feet. */
    private static void dropAt(final ServerLevel level, final Mannequin face, final ItemStack item) {
        final net.minecraft.world.entity.item.ItemEntity dropped = new net.minecraft.world.entity.item.ItemEntity(
            level, face.getX(), face.getY() + 0.5, face.getZ(), item);
        dropped.setPickUpDelay(20);
        level.addFreshEntity(dropped);
    }

    /** A chest with its sign label. */
    private static final class LabeledChest {
        final ChestBlockEntity chest;
        final String label;

        LabeledChest(final ChestBlockEntity chest, final String label) {
            this.chest = chest;
            this.label = label;
        }
    }
}