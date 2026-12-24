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

    // ---- Importance / fullness (used by the auto-routing coordinator and dump logic) ----

    /** How full the inventory is considered (0.0-1.0). Full at >= 1.0. */
    public static double fullness(final net.minecraft.world.entity.decoration.Mannequin npc) {
        int used = 0;
        for (int slot = 0; slot < SIZE; slot++) {
            if (!getItem(npc, slot).isEmpty()) {
                used++;
            }
        }
        return (double) used / SIZE;
    }

    /** Whether the inventory is full (all 36 slots occupied). */
    public static boolean isFull(final net.minecraft.world.entity.decoration.Mannequin npc) {
        return fullness(npc) >= 1.0;
    }

    /**
     * Whether an item is "important" — something the companion should KEEP when dumping (never
     * discard): tools, armor, food, torches, and building material (dirt/cobble). Everything else
     * (excess ore, excess cobble, etc.) is dumpable.
     */
    public static boolean isImportant(final ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        final net.minecraft.world.item.Item item = stack.getItem();

        // Tools (any pickaxe/axe/shovel/hoe/sword/fishing rod) — keep all tools.
        if (item.toString().contains("_pickaxe") || item.toString().contains("_axe")
            || item.toString().contains("_shovel") || item.toString().contains("_hoe")
            || item.toString().contains("_sword") || item.toString().contains("fishing_rod")) {
            return true;
        }
        // Armor (helmets, chestplates, leggings, boots, elytra).
        if (item.toString().contains("_helmet") || item.toString().contains("_chestplate")
            || item.toString().contains("_leggings") || item.toString().contains("_boots")
            || item == Items.ELYTRA) {
            return true;
        }
        // Food (don't let go of your own food).
        if (isFood(item)) {
            return true;
        }
        // Torches (lighting for mining).
        if (item == Items.TORCH || item == Items.SOUL_TORCH || item == Items.REDSTONE_TORCH) {
            return true;
        }
        // Building material: one stack of dirt or cobblestone to fill holes / build.
        if (item == Items.DIRT || item == Items.COBBLESTONE || item == Items.COBBLED_DEEPSLATE) {
            return true;
        }
        return false;
    }

    /** Whether the item is food. */
    private static boolean isFood(final net.minecraft.world.item.Item item) {
        return item == Items.BREAD || item == Items.COOKED_BEEF || item == Items.COOKED_PORKCHOP
            || item == Items.COOKED_CHICKEN || item == Items.COOKED_MUTTON || item == Items.COOKED_COD
            || item == Items.COOKED_SALMON || item == Items.COOKED_RABBIT || item == Items.APPLE
            || item == Items.CARROT || item == Items.POTATO || item == Items.BAKED_POTATO
            || item == Items.BEETROOT || item == Items.BEETROOT_SOUP || item == Items.MUSHROOM_STEW
            || item == Items.PUMPKIN_PIE || item == Items.GOLDEN_CARROT || item == Items.COD
            || item == Items.SALMON || item == Items.TROPICAL_FISH || item == Items.PUFFERFISH;
    }

    /**
     * Counts how many of the inventory's slots hold "important" items (the ones to keep when
     * dumping).
     */
    public static int countImportant(final net.minecraft.world.entity.decoration.Mannequin npc) {
        int count = 0;
        for (int slot = 0; slot < SIZE; slot++) {
            if (isImportant(getItem(npc, slot))) {
                count++;
            }
        }
        return count;
    }
}