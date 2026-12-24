package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Pickaxe-tier-aware mining: the companion picks the <b>cheapest</b> pickaxe that can harvest a
 * block, so it doesn't waste a diamond pick on stone (and doesn't destroy diamond ore with a
 * wooden pick). This saves resources — cheap pickaxes for cheap blocks, the diamond pick reserved
 * for diamond-level ore.
 *
 * <p>Mining tiers (from MC's tool system): 0=hand, 1=wood, 2=stone, 3=iron, 4=diamond,
 * 5=netherite. A block requires a pickaxe of at least its tier to drop anything; using a lower
 * tier destroys the block with no drop.</p>
 */
public final class PickaxeTier {

    private PickaxeTier() {}

    /** Pickaxe tiers, cheapest first. */
    public static final int TIER_HAND = 0;
    public static final int TIER_WOOD = 1;
    public static final int TIER_STONE = 2;
    public static final int TIER_IRON = 3;
    public static final int TIER_DIAMOND = 4;
    public static final int TIER_NETHERITE = 5;

    /**
     * The minimum pickaxe tier required to harvest the given block (so it drops). Returns
     * {@link #TIER_HAND} if no pickaxe is needed (e.g. dirt, wood).
     */
    public static int requiredTier(final Block block) {
        // Diamond-level: diamond ore, emerald ore, obsidian.
        if (block == Blocks.DIAMOND_ORE || block == Blocks.DEEPSLATE_DIAMOND_ORE
            || block == Blocks.EMERALD_ORE || block == Blocks.OBSIDIAN
            || block == Blocks.CRYING_OBSIDIAN) {
            return TIER_IRON; // Diamond ore drops with iron+; obsidian needs diamond.
        }
        // Iron-level: iron ore, gold ore, lapis, redstone, copper.
        if (block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE
            || block == Blocks.GOLD_ORE || block == Blocks.DEEPSLATE_GOLD_ORE
            || block == Blocks.LAPIS_ORE || block == Blocks.DEEPSLATE_LAPIS_ORE
            || block == Blocks.REDSTONE_ORE || block == Blocks.DEEPSLATE_REDSTONE_ORE
            || block == Blocks.COPPER_ORE || block == Blocks.DEEPSLATE_COPPER_ORE
            || block == Blocks.ANCIENT_DEBRIS) {
            return TIER_STONE; // Iron/gold/lapis/redstone/copper drop with stone+; ancient debris needs diamond.
        }
        // Stone-level: stone, coal, and most stone-type blocks.
        if (block == Blocks.STONE || block == Blocks.COBBLESTONE || block == Blocks.COAL_ORE
            || block == Blocks.DEEPSLATE_COAL_ORE || block == Blocks.DEEPSLATE
            || block == Blocks.COBBLED_DEEPSLATE || block == Blocks.GRAVEL
            || block == Blocks.ANDESITE || block == Blocks.DIORITE || block == Blocks.GRANITE
            || block == Blocks.TUFF || block == Blocks.DRIPSTONE_BLOCK) {
            return TIER_WOOD; // Stone/coal drop with wood+; some need stone.
        }
        // No pickaxe needed (dirt, wood, sand, etc.).
        return TIER_HAND;
    }

    /**
     * Finds the inventory slot of the <b>cheapest</b> pickaxe that meets the required tier, or -1
     * if the companion has no suitable pickaxe. Cheapest = lowest tier (wood before diamond), so
     * expensive pickaxes are saved for blocks that need them.
     */
    public static int findCheapestSuitablePickaxe(final Mannequin face, final int requiredTier) {
        int bestSlot = -1;
        int bestTier = Integer.MAX_VALUE;
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack stack = CompanionInventory.getItem(face, slot);
            if (stack.isEmpty() || !stack.is(toolPickaxeType(stack.getItem()))) {
                continue;
            }
            final int tier = pickaxeTier(stack.getItem());
            if (tier >= requiredTier && tier < bestTier) {
                bestTier = tier;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    /** Whether the item is a pickaxe. */
    private static Item toolPickaxeType(final Item item) {
        // All pickaxes end with "_pickaxe".
        return item;
    }

    /** The mining tier of a pickaxe item (wood=1, stone=2, iron=3, diamond=4, netherite=5). */
    public static int pickaxeTier(final Item item) {
        final String name = item.toString();
        if (name.contains("netherite_pickaxe")) {
            return TIER_NETHERITE;
        }
        if (name.contains("diamond_pickaxe")) {
            return TIER_DIAMOND;
        }
        if (name.contains("iron_pickaxe")) {
            return TIER_IRON;
        }
        if (name.contains("stone_pickaxe")) {
            return TIER_STONE;
        }
        if (name.contains("wooden_pickaxe")) {
            return TIER_WOOD;
        }
        return TIER_HAND;
    }

    /** Whether the item is any pickaxe. */
    public static boolean isPickaxe(final Item item) {
        return item.toString().contains("_pickaxe");
    }
}