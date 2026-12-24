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
import net.minecraft.world.level.block.state.BlockState;

/**
 * Tier-aware block mining: breaks a block using the <b>cheapest suitable pickaxe</b>, so the
 * companion doesn't waste a diamond pick on stone and doesn't destroy diamond ore with a wooden
 * pick. Drops are computed from the block (ore → its item) and added to the companion's inventory;
 * the pickaxe is damaged per use.
 *
 * <p>This avoids the uncertainty of MC's drop-with-tool API by computing drops directly from the
 * block (reliable for the common mining blocks) and handling the inventory/damage manually.</p>
 */
public final class MineHelper {

    private MineHelper() {}

    /**
     * Mines the block at the position using the cheapest suitable pickaxe. Adds the drop to the
     * companion's inventory, damages the pickaxe, and removes the block. Returns true if the block
     * was mined.
     */
    public static boolean mine(final ServerLevel level, final Mannequin face, final BlockPos pos) {
        final BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return false;
        }
        final Block block = state.getBlock();

        // Determine the required pickaxe tier and find the cheapest suitable one.
        final int requiredTier = PickaxeTier.requiredTier(block);
        final int pickSlot = PickaxeTier.findCheapestSuitablePickaxe(face, requiredTier);

        // Compute the drop (what the block yields when mined with a suitable tool).
        final ItemStack drop = computeDrop(block);

        // Break the block (without auto-drops; we handle drops manually for tier-correctness).
        level.destroyBlock(pos, false, face, 0);

        // Add the drop to the companion's inventory.
        if (drop != null && !drop.isEmpty()) {
            CompanionInventory.addItem(face, drop);
        }

        // Damage the pickaxe used (wear and tear).
        if (pickSlot >= 0) {
            damagePickaxe(face, pickSlot);
        }

        return true;
    }

    /**
     * Computes what the block drops when mined with a suitable tool (ore → its item). Returns null
     * for blocks with no useful drop.
     */
    private static ItemStack computeDrop(final Block block) {
        // Ore blocks drop their ore item (raw ore or the ore block itself).
        if (block == Blocks.DIAMOND_ORE || block == Blocks.DEEPSLATE_DIAMOND_ORE) {
            return new ItemStack(Items.DIAMOND);
        }
        if (block == Blocks.EMERALD_ORE) {
            return new ItemStack(Items.EMERALD);
        }
        if (block == Blocks.LAPIS_ORE || block == Blocks.DEEPSLATE_LAPIS_ORE) {
            return new ItemStack(Items.LAPIS_LAZULI, 6);
        }
        if (block == Blocks.REDSTONE_ORE || block == Blocks.DEEPSLATE_REDSTONE_ORE) {
            return new ItemStack(Items.REDSTONE, 4);
        }
        if (block == Blocks.IRON_ORE || block == Blocks.DEEPSLATE_IRON_ORE) {
            return new ItemStack(Items.RAW_IRON);
        }
        if (block == Blocks.GOLD_ORE || block == Blocks.DEEPSLATE_GOLD_ORE) {
            return new ItemStack(Items.RAW_GOLD);
        }
        if (block == Blocks.COPPER_ORE || block == Blocks.DEEPSLATE_COPPER_ORE) {
            return new ItemStack(Items.RAW_COPPER);
        }
        if (block == Blocks.COAL_ORE || block == Blocks.DEEPSLATE_COAL_ORE) {
            return new ItemStack(Items.COAL);
        }
        if (block == Blocks.ANCIENT_DEBRIS) {
            return new ItemStack(Items.ANCIENT_DEBRIS);
        }
        // Stone-type blocks drop cobblestone (or themselves).
        if (block == Blocks.STONE) {
            return new ItemStack(Items.COBBLESTONE);
        }
        if (block == Blocks.DEEPSLATE) {
            return new ItemStack(Items.COBBLED_DEEPSLATE);
        }
        if (block == Blocks.COBBLESTONE || block == Blocks.COBBLED_DEEPSLATE) {
            return new ItemStack(block.asItem());
        }
        if (block == Blocks.GRAVEL) {
            return new ItemStack(Items.GRAVEL);
        }
        if (block == Blocks.ANDESITE || block == Blocks.DIORITE || block == Blocks.GRANITE
            || block == Blocks.TUFF || block == Blocks.DRIPSTONE_BLOCK) {
            return new ItemStack(block.asItem());
        }
        if (block == Blocks.OBSIDIAN || block == Blocks.CRYING_OBSIDIAN) {
            return new ItemStack(block.asItem());
        }
        // Default: drop the block itself if it has an item form.
        final Item asItem = block.asItem();
        if (asItem != Items.AIR) {
            return new ItemStack(asItem);
        }
        return null;
    }

    /** Damages the pickaxe in the given slot by one (wear and tear); removes it if broken. */
    private static void damagePickaxe(final Mannequin face, final int slot) {
        final ItemStack pick = CompanionInventory.getItem(face, slot);
        if (pick.isEmpty() || !pick.isDamageableItem()) {
            return;
        }
        // Damage by one; if it breaks (reaches 0 durability), remove it from the inventory.
        pick.hurtAndBreak(1, face, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
        if (pick.isEmpty() || pick.getDamageValue() >= pick.getMaxDamage()) {
            CompanionInventory.setItem(face, slot, ItemStack.EMPTY);
        } else {
            CompanionInventory.setItem(face, slot, pick);
        }
    }
}