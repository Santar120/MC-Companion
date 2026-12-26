package com.example.companion;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * General item pickup: the companion picks up dropped items near it (tools, wood, mob drops, food,
 * etc.) into its inventory — like a player walking over items. This is how the player "gives" the
 * companion items (e.g. throwing it an axe): drop the item near the companion and it's absorbed.
 *
 * <p>Runs once per server tick per companion, from {@link CompanionManager}'s tick loop.</p>
 */
public final class ItemPickup {
    private static final Logger LOGGER = LoggerFactory.getLogger(ItemPickup.class);

    /**
     * Range (blocks) within which dropped items are picked up. Roughly "a block or so" around the
     * companion, so it grabs items at its feet and immediately adjacent.
     */
    private static final double PICKUP_RANGE = 2.0;

    private ItemPickup() {}

    /**
     * Picks up all dropped item entities within {@link #PICKUP_RANGE} of the companion and adds them
     * to its inventory. Items that don't fully fit are left on the ground.
     */
    public static void pickupNearby(final Mannequin face) {
        final net.minecraft.world.level.Level level = face.level();
        if (level.isClientSide()) {
            return;
        }
        final AABB area = face.getBoundingBox().inflate(PICKUP_RANGE, PICKUP_RANGE, PICKUP_RANGE);
        for (final Entity entity : level.getEntities(face, area, e -> e instanceof ItemEntity)) {
            final ItemEntity itemEntity = (ItemEntity) entity;
            final ItemStack dropped = itemEntity.getItem();
            if (dropped.isEmpty()) {
                continue;
            }
            // Try to absorb the whole stack; keep whatever doesn't fit on the ground.
            final ItemStack copy = dropped.copy();
            final int leftover = CompanionInventory.addItem(face, copy);
            if (leftover <= 0) {
                // Fully absorbed — remove the item entity.
                itemEntity.remove(Entity.RemovalReason.DISCARDED);
                LOGGER.debug("Companion picked up {} x{}", dropped.getItem().toString(),
                    dropped.getCount() - leftover);
            } else {
                // Partially absorbed — shrink the dropped stack to the leftover.
                dropped.shrink(dropped.getCount() - leftover);
                itemEntity.setItem(dropped);
            }
        }
    }
}