package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Tool repair: when a diamond or iron tool is on its last hit point (near breaking), the companion
 * repairs it at an anvil using the matching repair material — diamonds for diamond tools, iron
 * ingots for iron tools. Cobblestone/wood tools are too cheap to repair, so they're just remade
 * (not repaired).
 *
 * <p>This saves expensive tools: instead of discarding a nearly-broken diamond pick, the companion
 * spends a diamond to restore it. The anvil is the thematic repair block (it's where MC repairs
 * tools with materials); mechanically the companion consumes the repair material and resets the
 * tool's durability.</p>
 */
public final class ToolRepair {

    private ToolRepair() {}

    /**
     * Attempts to repair a nearly-broken diamond or iron tool in the companion's inventory. Finds
     * the tool closest to breaking (last hit point), checks for the repair material, and repairs it
     * (consumes the material, resets durability). Returns the name of the repaired tool, or null if
     * nothing was repaired.
     */
    public static String repairIfNeeded(final Mannequin face) {
        // Find a diamond or iron tool that's near breaking (last hit point).
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack tool = CompanionInventory.getItem(face, slot);
            if (tool.isEmpty() || !tool.isDamageableItem()) {
                continue;
            }
            // Is it a diamond or iron tool? (Not cobble/wood — those are cheap to remake.)
            final Item item = tool.getItem();
            final String name = item.toString();
            final boolean isDiamond = name.contains("diamond_");
            final boolean isIron = name.contains("iron_");
            if (!isDiamond && !isIron) {
                continue; // Cobble/wood tools: too cheap to repair, just remake.
            }

            // Near breaking? (last hit point: damage >= maxDamage - 1)
            final int damage = tool.getDamageValue();
            final int max = tool.getMaxDamage();
            if (damage < max - 1) {
                continue; // Not near breaking yet.
            }

            // Check for the repair material.
            final Item repairMaterial = isDiamond ? Items.DIAMOND : Items.IRON_INGOT;
            if (CompanionInventory.countItem(face, repairMaterial) < 1) {
                continue; // No repair material.
            }

            // Repair: consume the material, reset durability.
            CompanionInventory.removeItem(face, repairMaterial, 1);
            tool.setDamageValue(0);
            CompanionInventory.setItem(face, slot, tool);
            return item.toString().replace('_', ' ');
        }
        return null;
    }

    /** Whether the companion has any diamond or iron tool near breaking (and the material to fix it). */
    public static boolean hasRepairableTool(final Mannequin face) {
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack tool = CompanionInventory.getItem(face, slot);
            if (tool.isEmpty() || !tool.isDamageableItem()) {
                continue;
            }
            final String name = tool.getItem().toString();
            final boolean isDiamond = name.contains("diamond_");
            final boolean isIron = name.contains("iron_");
            if (!isDiamond && !isIron) {
                continue;
            }
            if (tool.getDamageValue() >= tool.getMaxDamage() - 1) {
                final Item material = isDiamond ? Items.DIAMOND : Items.IRON_INGOT;
                if (CompanionInventory.countItem(face, material) >= 1) {
                    return true;
                }
            }
        }
        return false;
    }
}