package com.example.companion.job;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * The organizing job: sorts items in a sign-labeled chest room. Once set ({@code set_job("organize")}),
 * it runs on its own each server tick:
 *
 * <ol>
 *   <li><b>Go</b> — pathfind the companion's brain to the designated chest-room area.</li>
 *   <li><b>Sort</b> — for each labeled chest (a chest with a sign), move matching items from a
 *       source chest into the labeled chest. The label is the sign's first line; items are matched
 *       by name.</li>
 * </ol>
 *
 * <p>The job is done when there's nothing left to sort (the source chest is empty or no labeled
 * chests match). The LLM never controls the sorting — it just sets the job and observes.</p>
 */
public final class OrganizingJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(OrganizingJob.class);

    /** How close (blocks) the companion must be to the chest room to start. */
    private static final double WORK_REACH = 6.0;
    /** Range (blocks) to scan for chests/signs around the area center. */
    private static final int SCAN_RADIUS = 12;
    /** Ticks between sort passes. */
    private static final int SORT_INTERVAL_TICKS = 30;

    /** The job's current phase. */
    public enum Phase { TRAVELING, SORTING, DONE }

    private Phase phase = Phase.TRAVELING;
    private int ticksInPhase = 0;
    private BlockPos roomCenter;
    /** Items sorted this session. */
    private int sorted = 0;

    /**
     * Starts the job: resolves the designated chest-room area (reuses a designated FARM area as a
     * generic "room" marker, or any designated area).
     */
    public String start(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                        final net.minecraft.server.MinecraftServer server) {
        // Use the first designated area available as the chest room (the player marks the room).
        final DesignatedArea.Area area = areas.getAreas().isEmpty() ? null : areas.getAreas().get(0);
        if (area == null) {
            phase = Phase.DONE;
            return "There's no designated chest room yet. Ask the player to mark the chest room first.";
        }
        roomCenter = area.center();
        phase = Phase.TRAVELING;
        ticksInPhase = 0;
        LOGGER.info("Organizing job: chest room at {}", roomCenter.toShortString());
        return "Heading to the chest room.";
    }

    /**
     * Advances the job by one server tick.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        ticksInPhase++;
        switch (phase) {
            case TRAVELING -> travel(level, brain, face);
            case SORTING -> sort(level, face);
            case DONE -> { /* nothing */ }
        }
        return status();
    }

    /** Phase 1: pathfind to the chest room; switch to sorting when close. */
    private void travel(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (roomCenter == null) {
            phase = Phase.DONE;
            return;
        }
        final Vec3 target = Vec3.atCenterOf(roomCenter);
        if (brain.position().distanceToSqr(target) <= WORK_REACH * WORK_REACH) {
            phase = Phase.SORTING;
            ticksInPhase = 0;
            return;
        }
        if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
            brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
        }
    }

    /** Phase 2: sort items from chests into labeled chests. */
    private void sort(final ServerLevel level, final Mannequin face) {
        if (ticksInPhase < SORT_INTERVAL_TICKS) {
            return;
        }
        ticksInPhase = 0;

        // Collect all chests in the room and their sign labels.
        final List<LabeledChest> labeledChests = new ArrayList<>();
        ChestBlockEntity sourceChest = null;

        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dy = -SCAN_RADIUS; dy <= SCAN_RADIUS; dy++) {
                for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
                    final BlockPos pos = roomCenter.offset(dx, dy, dz);
                    if (level.getBlockState(pos).is(Blocks.CHEST)) {
                        final var be = level.getBlockEntity(pos);
                        if (be instanceof ChestBlockEntity chest) {
                            final String label = findSignLabel(level, pos);
                            if (label != null && !label.isEmpty()) {
                                labeledChests.add(new LabeledChest(pos, chest, label));
                            } else if (sourceChest == null) {
                                // An unlabeled chest is the source to sort from.
                                sourceChest = chest;
                            }
                        }
                    }
                }
            }
        }

        if (labeledChests.isEmpty()) {
            phase = Phase.DONE; // No labeled chests to sort into.
            return;
        }

        // Sort from the companion's own inventory first, then the source chest. One item per pass.
        if (sortFromInventory(face, labeledChests)) {
            return;
        }
        if (sourceChest != null && sortFromChest(level, sourceChest, labeledChests)) {
            return;
        }

        // Nothing left to sort.
        phase = Phase.DONE;
    }

    /**
     * Sorts one matching item from the companion's inventory into a labeled chest. Returns true if
     * an item was moved.
     */
    private boolean sortFromInventory(final Mannequin face, final List<LabeledChest> labeledChests) {
        for (int slot = 0; slot < com.example.companion.CompanionInventory.SIZE; slot++) {
            final ItemStack item = com.example.companion.CompanionInventory.getItem(face, slot);
            if (item.isEmpty()) {
                continue;
            }
            for (final LabeledChest labeled : labeledChests) {
                if (ChestSorter.belongs(labeled.label, item.getItem())) {
                    final ItemStack toMove = item.copy();
                    toMove.setCount(1);
                    item.shrink(1);
                    com.example.companion.CompanionInventory.setItem(face, slot,
                        item.isEmpty() ? ItemStack.EMPTY : item);
                    if (addItem(labeled.chest, toMove)) {
                        sorted++;
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Sorts one matching item from the source chest into a labeled chest. Returns true if an item
     * was moved.
     */
    private boolean sortFromChest(final ServerLevel level, final ChestBlockEntity sourceChest,
                                  final List<LabeledChest> labeledChests) {
        final int size = sourceChest.getContainerSize();
        for (int slot = 0; slot < size; slot++) {
            final ItemStack item = sourceChest.getItem(slot);
            if (item.isEmpty()) {
                continue;
            }
            for (final LabeledChest labeled : labeledChests) {
                if (ChestSorter.belongs(labeled.label, item.getItem())) {
                    final ItemStack toMove = item.copy();
                    toMove.setCount(1);
                    item.shrink(1);
                    sourceChest.setItem(slot, item.isEmpty() ? ItemStack.EMPTY : item);
                    sourceChest.setChanged();
                    if (addItem(labeled.chest, toMove)) {
                        sorted++;
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Reads the first-line label from a sign next to the given chest, or null. */
    private String findSignLabel(final ServerLevel level, final BlockPos chestPos) {
        // Check the block above and adjacent for a sign.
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
                    final List<Component> messages = text.getMessages(false);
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
    private boolean addItem(final ChestBlockEntity chest, final ItemStack item) {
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

    /** A chest with its sign label. */
    private static final class LabeledChest {
        final BlockPos pos;
        final ChestBlockEntity chest;
        final String label;

        LabeledChest(final BlockPos pos, final ChestBlockEntity chest, final String label) {
            this.pos = pos;
            this.chest = chest;
            this.label = label;
        }
    }

    /** A short human-readable status for {@code view_job}. */
    public String status() {
        return switch (phase) {
            case TRAVELING -> "heading to the chest room";
            case SORTING -> "organizing" + (sorted > 0 ? " (" + sorted + " sorted)" : "");
            case DONE -> sorted > 0 ? "done (" + sorted + " sorted)" : "done";
        };
    }

    public boolean isDone() {
        return phase == Phase.DONE;
    }
}