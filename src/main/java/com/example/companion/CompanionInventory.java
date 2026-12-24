package com.example.companion;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

/**
 * The companion's inventory, persisted as NBT on the Mannequin's CUSTOM_DATA component (the same
 * proven approach the old project used). This gives the companion a real item inventory so jobs
 * like farming, fishing, and crafting can use and store items.
 *
 * <p>Inventory is a flat list of 36 slots (like a player). Items are stored by slot index; adding
 * merges into existing stacks where possible, then fills empty slots.</p>
 */
public final class CompanionInventory {
    /** The NBT tag holding the inventory list on the companion's CUSTOM_DATA. */
    private static final String TAG_INVENTORY = "CompanionInventory";
    /** Survival-style inventory size (36 slots, like a player). */
    public static final int SIZE = 36;

    private CompanionInventory() {}

    /** Returns the companion's inventory NBT tag (or an empty tag). */
    private static CompoundTag getTag(final net.minecraft.world.entity.decoration.Mannequin npc) {
        final CustomData customData = npc.get(DataComponents.CUSTOM_DATA);
        return customData != null ? customData.copyTag() : new CompoundTag();
    }

    /** Writes the tag back onto the companion's CUSTOM_DATA component. */
    private static void setTag(final net.minecraft.world.entity.decoration.Mannequin npc, final CompoundTag tag) {
        npc.setComponent(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    /** Returns the item in the given inventory slot, or ItemStack.EMPTY. */
    public static ItemStack getItem(final net.minecraft.world.entity.decoration.Mannequin npc, final int slot) {
        final ListTag items = getTag(npc).getListOrEmpty(TAG_INVENTORY);
        for (final Tag itemTag : items) {
            if (itemTag instanceof CompoundTag compound && compound.getIntOr("Slot", -1) == slot) {
                return compound.read("Item", ItemStack.CODEC).orElse(ItemStack.EMPTY);
            }
        }
        return ItemStack.EMPTY;
    }

    /** Sets the item in the given inventory slot. */
    public static void setItem(final net.minecraft.world.entity.decoration.Mannequin npc, final int slot,
                               final ItemStack stack) {
        final CompoundTag tag = getTag(npc);
        final ListTag items = tag.getListOrEmpty(TAG_INVENTORY);

        // Remove any existing entry for this slot.
        for (int i = items.size() - 1; i >= 0; i--) {
            if (items.get(i) instanceof CompoundTag compound && compound.getIntOr("Slot", -1) == slot) {
                items.remove(i);
            }
        }

        if (!stack.isEmpty()) {
            final CompoundTag itemTag = new CompoundTag();
            itemTag.putInt("Slot", slot);
            itemTag.store("Item", ItemStack.CODEC, stack);
            items.add(itemTag);
        }

        tag.put(TAG_INVENTORY, items);
        setTag(npc, tag);
    }

    /**
     * Adds an item stack to the inventory, merging into existing stacks where possible and filling
     * empty slots. Returns the number of items that did NOT fit (0 = everything fit).
     */
    public static int addItem(final net.minecraft.world.entity.decoration.Mannequin npc, final ItemStack stack) {
        ItemStack remaining = stack.copy();
        if (remaining.isEmpty()) {
            return 0;
        }

        // First pass: merge into existing stacks of the same item.
        for (int slot = 0; slot < SIZE && !remaining.isEmpty(); slot++) {
            final ItemStack existing = getItem(npc, slot);
            if (existing.isEmpty() || !ItemStack.isSameItem(existing, remaining)) {
                continue;
            }
            final int space = existing.getMaxStackSize() - existing.getCount();
            if (space <= 0) {
                continue;
            }
            final int toAdd = Math.min(space, remaining.getCount());
            existing.setCount(existing.getCount() + toAdd);
            remaining.shrink(toAdd);
            setItem(npc, slot, existing);
        }

        // Second pass: fill empty slots.
        for (int slot = 0; slot < SIZE && !remaining.isEmpty(); slot++) {
            if (getItem(npc, slot).isEmpty()) {
                final int toAdd = Math.min(remaining.getMaxStackSize(), remaining.getCount());
                final ItemStack placed = remaining.copyWithCount(toAdd);
                setItem(npc, slot, placed);
                remaining.shrink(toAdd);
            }
        }

        return remaining.getCount();
    }

    /**
     * Removes up to {@code count} of the given item from the inventory. Returns how many were
     * actually removed.
     */
    public static int removeItem(final net.minecraft.world.entity.decoration.Mannequin npc,
                                 final net.minecraft.world.item.Item item, final int count) {
        int toRemove = count;
        for (int slot = 0; slot < SIZE && toRemove > 0; slot++) {
            final ItemStack existing = getItem(npc, slot);
            if (existing.isEmpty() || !existing.is(item)) {
                continue;
            }
            final int take = Math.min(toRemove, existing.getCount());
            existing.shrink(take);
            toRemove -= take;
            setItem(npc, slot, existing);
        }
        return count - toRemove;
    }

    /** Counts how many of the given item are in the inventory. */
    public static int countItem(final net.minecraft.world.entity.decoration.Mannequin npc,
                                final net.minecraft.world.item.Item item) {
        int total = 0;
        for (int slot = 0; slot < SIZE; slot++) {
            final ItemStack existing = getItem(npc, slot);
            if (!existing.isEmpty() && existing.is(item)) {
                total += existing.getCount();
            }
        }
        return total;
    }

    /**
     * Finds the slot holding the first item matching the predicate, or -1 if none. Used to equip
     * tools (e.g. find a fishing rod, a hoe, a sword).
     */
    public static int findSlot(final net.minecraft.world.entity.decoration.Mannequin npc,
                               final java.util.function.Predicate<ItemStack> matcher) {
        for (int slot = 0; slot < SIZE; slot++) {
            final ItemStack existing = getItem(npc, slot);
            if (!existing.isEmpty() && matcher.test(existing)) {
                return slot;
            }
        }
        return -1;
    }

    /**
     * Gives the companion a basic starter kit so it isn't at ground zero: tools, a fishing rod, and
     * some food. Called on spawn.
     */
    public static void giveStarterKit(final net.minecraft.world.entity.decoration.Mannequin npc) {
        final net.minecraft.world.item.Item[] tools = {
            Items.WOODEN_SWORD, Items.WOODEN_PICKAXE, Items.WOODEN_AXE, Items.WOODEN_SHOVEL,
            Items.WOODEN_HOE, Items.FISHING_ROD
        };
        for (final net.minecraft.world.item.Item item : tools) {
            addItem(npc, new ItemStack(item));
        }
        addItem(npc, new ItemStack(Items.APPLE, 5));
    }
}