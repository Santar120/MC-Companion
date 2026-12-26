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
    /**
     * Items within this many blocks of a <b>player</b> are left for the player (the companion won't
     * pick them up). This prevents the companion from stealing items the player is standing on — and
     * crucially, from re-absorbing items it just {@code give}-dropped at the player's feet.
     */
    private static final double PLAYER_PRIORITY_RANGE = 1.25;

    private ItemPickup() {}

    /**
     * Picks up all dropped item entities within {@link #PICKUP_RANGE} of the companion and adds them
     * to its inventory. Items that don't fully fit are left on the ground. Items very close to a
     * player are skipped (the player gets first claim — see {@link #PLAYER_PRIORITY_RANGE}).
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
            // Leave items that are right at a player's feet for the player (don't steal them — and
            // don't re-absorb items the companion just gave the player).
            if (isNearPlayer(itemEntity)) {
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

    /** Whether the item entity is within {@link #PLAYER_PRIORITY_RANGE} of any player (left for them). */
    private static boolean isNearPlayer(final ItemEntity itemEntity) {
        final net.minecraft.server.MinecraftServer server = itemEntity.level().getServer();
        if (server == null) {
            return false;
        }
        final double rangeSq = PLAYER_PRIORITY_RANGE * PLAYER_PRIORITY_RANGE;
        for (final net.minecraft.server.level.ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.isAlive() && player.position().distanceToSqr(itemEntity.position()) <= rangeSq) {
                return true;
            }
        }
        return false;
    }
}