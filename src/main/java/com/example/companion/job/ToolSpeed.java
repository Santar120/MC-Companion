package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shared tool-speed helpers used by the block-breaking jobs (woodcutter, quarry, farm): finding the
 * best tool of a kind in the companion's inventory and computing its effective mining speed
 * (tool destroy speed + Efficiency enchantment level), so a better tool mines faster — like a player.
 */
public final class ToolSpeed {

    private ToolSpeed() {}

    /** Cached Holder for the Efficiency enchantment (resolved once from the registry). */
    private static net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> efficiencyHolder;
    /** Whether we've tried (and failed) to resolve the Efficiency holder. */
    private static boolean efficiencyLookupFailed = false;

    /**
     * The effective mining speed the companion has against the given block using its best tool of
     * the given kind (matched by {@code itemToStringContains}), or 1.0 (bare hands) if it has none.
     * Adds the Efficiency enchantment level from the best tool.
     *
     * @param face             the companion (its inventory holds the tools)
     * @param state            the block being mined (for the tool's destroy speed against it)
     * @param level            the level (for resolving the Efficiency enchantment registry)
     * @param itemToStringContains  the substring identifying the tool kind (e.g. "_axe", "_pickaxe")
     */
    public static float miningSpeed(final Mannequin face, final BlockState state, final ServerLevel level,
                                    final String itemToStringContains) {
        float best = 1.0F;
        ItemStack bestStack = null;
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack stack = CompanionInventory.getItem(face, slot);
            if (stack.isEmpty() || !stack.getItem().toString().contains(itemToStringContains)) {
                continue;
            }
            final float speed = stack.getItem().getDestroySpeed(stack, state);
            if (speed > best) {
                best = speed;
                bestStack = stack;
            }
        }
        if (bestStack != null) {
            best += efficiencyLevel(level, bestStack);
        }
        return best;
    }

    /**
     * The Efficiency enchantment level on the stack (0 if none / unresolvable). Resolves the
     * Efficiency holder from the enchantment registry (cached after the first lookup).
     */
    public static int efficiencyLevel(final ServerLevel level, final ItemStack stack) {
        final net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> holder =
            efficiencyHolder(level);
        if (holder == null) {
            return 0;
        }
        try {
            return stack.getEnchantments().getLevel(holder);
        } catch (final Throwable t) {
            return 0;
        }
    }

    /** Resolves (and caches) the Efficiency enchantment holder from the registry, or null. */
    private static net.minecraft.core.Holder<net.minecraft.world.item.enchantment.Enchantment> efficiencyHolder(
            final ServerLevel level) {
        if (efficiencyHolder != null || efficiencyLookupFailed) {
            return efficiencyHolder;
        }
        try {
            efficiencyHolder = level.registryAccess()
                .lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .get(net.minecraft.world.item.enchantment.Enchantments.EFFICIENCY)
                .orElse(null);
            return efficiencyHolder;
        } catch (final Throwable t) {
            efficiencyLookupFailed = true;
            return null;
        }
    }
}