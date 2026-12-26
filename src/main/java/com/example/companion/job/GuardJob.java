package com.example.companion.job;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The guard job: proactive defense of the home area. Each server tick it looks for nearby hostile
 * monsters and, if one is close, moves toward it and attacks it. This is the companion's
 * "protect the home" behavior — it won't be attacked by default (hostiles target players only in
 * this setup), so it defends proactively.
 *
 * <p>Per the design: it kills hostiles like zombies and skeletons, but <b>not creepers</b> —
 * creepers explode, so engaging one at melee range would hurt the companion and the home. It
 * keeps its distance from creepers instead.</p>
 */
public final class GuardJob {

    /** Range (blocks) within which the companion engages hostiles. */
    private static final double ENGAGE_RANGE = 12.0;
    /** Range (blocks) within which the companion strikes a hostile it has closed on. */
    private static final double ATTACK_RANGE = 2.5;
    /**
     * Base damage dealt per hit with bare hands (no sword). When the companion is holding a sword,
     * the damage scales with the sword's attack-damage attribute instead — a diamond sword hits much
     * harder than a wooden one, like a player. See {@link #attackDamage}.
     */
    private static final float BASE_HAND_DAMAGE = 2.0F;
    /** Creepers are never engaged at melee range (they explode); the companion avoids them. */
    private static final double CREEPER_AVOID_RANGE = 8.0;

    /** A short status for {@code view_job} (the live detail comes from ticking). */
    public String status() {
        return "watching for hostiles";
    }

    /**
     * Advances the guard behavior by one server tick.
     *
     * @return a short status string for {@code view_job}.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        // Don't fight when very low health (flee rather than die).
        if (face.getHealth() <= 6.0F) {
            return "guarding (low health — holding back)";
        }

        final AABB area = face.getBoundingBox().inflate(ENGAGE_RANGE, ENGAGE_RANGE, ENGAGE_RANGE);
        Monster nearestHostile = null;
        double nearestDistSqr = ENGAGE_RANGE * ENGAGE_RANGE;
        Creeper nearestCreeper = null;
        double nearestCreeperDistSqr = CREEPER_AVOID_RANGE * CREEPER_AVOID_RANGE;

        for (final LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, area,
                e -> !e.isDeadOrDying() && e.isAlive())) {
            if (entity instanceof Creeper creeper) {
                final double d = face.distanceToSqr(creeper);
                if (d < nearestCreeperDistSqr) {
                    nearestCreeperDistSqr = d;
                    nearestCreeper = creeper;
                }
            } else if (entity instanceof Monster monster) {
                final double d = face.distanceToSqr(monster);
                if (d < nearestDistSqr) {
                    nearestDistSqr = d;
                    nearestHostile = monster;
                }
            }
        }

        // If a creeper is very close, back away from it (don't melee an exploding enemy).
        if (nearestCreeper != null && face.distanceTo(nearestCreeper) < CREEPER_AVOID_RANGE
            && (nearestHostile == null || face.distanceToSqr(nearestCreeper) < nearestDistSqr)) {
            final Vec3 away = face.position().subtract(nearestCreeper.position()).normalize();
            brain.getNavigation().moveTo(
                face.getX() + away.x * 6.0, face.getY(), face.getZ() + away.z * 6.0, 1.2);
            return "guarding (keeping away from a creeper)";
        }

        if (nearestHostile == null) {
            brain.getNavigation().stop();
            return "guarding (no hostiles nearby)";
        }

        // Close on the hostile and strike when in range.
        final double dist = face.distanceTo(nearestHostile);
        if (dist > ATTACK_RANGE) {
            final Vec3 target = nearestHostile.position();
            if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
                brain.getNavigation().moveTo(target.x, target.y, target.z, 1.1);
            }
            face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
                nearestHostile.getEyePosition());
            return "guarding (closing on a " + nearestHostile.getName().getString() + ")";
        }

        // In range: face it and attack.
        face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
            nearestHostile.getEyePosition());
        face.swing(net.minecraft.world.InteractionHand.MAIN_HAND,
            net.minecraft.world.item.component.SwingAnimation.DEFAULT, true);
        // Damage scales with the sword the companion is carrying (diamond > iron > ... > wooden);
        // bare hands deal the small base damage. Like a player's weapon damage.
        final float damage = attackDamage(face);
        nearestHostile.hurt(face.damageSources().mobAttack(face), damage);
        nearestHostile.knockback(0.4, face.getX() - nearestHostile.getX(),
            face.getZ() - nearestHostile.getZ(), face.damageSources().mobAttack(face), damage, false);
        // Wear and tear on the sword used (like the axe/pickaxe); bare hands don't wear.
        damageSword(face);
        return "guarding (fighting a " + nearestHostile.getName().getString() + ")";
    }

    /** Damages the best sword in the inventory by one (wear and tear); removes it if broken. */
    private static void damageSword(final net.minecraft.world.entity.decoration.Mannequin face) {
        int bestSlot = -1;
        float bestDmg = 0.0F;
        for (int slot = 0; slot < com.example.companion.CompanionInventory.SIZE; slot++) {
            final net.minecraft.world.item.ItemStack stack =
                com.example.companion.CompanionInventory.getItem(face, slot);
            if (stack.isEmpty() || !isSword(stack)) {
                continue;
            }
            final float dmg = swordAttackDamage(stack);
            if (dmg > bestDmg) {
                bestDmg = dmg;
                bestSlot = slot;
            }
        }
        if (bestSlot < 0) {
            return; // bare hands — no wear
        }
        final net.minecraft.world.item.ItemStack sword =
            com.example.companion.CompanionInventory.getItem(face, bestSlot);
        if (sword.isEmpty() || !sword.isDamageableItem()) {
            return;
        }
        sword.hurtAndBreak(1, face, net.minecraft.world.entity.EquipmentSlot.MAINHAND);
        if (sword.isEmpty() || sword.getDamageValue() >= sword.getMaxDamage()) {
            com.example.companion.CompanionInventory.setItem(face, bestSlot,
                net.minecraft.world.item.ItemStack.EMPTY);
        } else {
            com.example.companion.CompanionInventory.setItem(face, bestSlot, sword);
        }
    }

    /**
     * The damage this companion deals per hit: the attack-damage attribute of the best sword in its
     * inventory, or {@link #BASE_HAND_DAMAGE} if it has no sword. Reads the sword's
     * {@code minecraft:attack_damage} attribute modifier (the same value a player's hit uses).
     */
    private static float attackDamage(final net.minecraft.world.entity.decoration.Mannequin face) {
        float best = BASE_HAND_DAMAGE;
        for (int slot = 0; slot < com.example.companion.CompanionInventory.SIZE; slot++) {
            final net.minecraft.world.item.ItemStack stack =
                com.example.companion.CompanionInventory.getItem(face, slot);
            if (stack.isEmpty() || !isSword(stack)) {
                continue;
            }
            final float dmg = swordAttackDamage(stack);
            if (dmg > best) {
                best = dmg;
            }
        }
        return best;
    }

    /** Whether an item stack is a sword. */
    private static boolean isSword(final net.minecraft.world.item.ItemStack stack) {
        return stack.getItem().toString().contains("_sword");
    }

    /**
     * Reads a sword's attack-damage value from its {@code minecraft:attack_damage} attribute
     * modifier. Returns 0 if the sword has no attack-damage modifier (shouldn't happen for real
     * swords).
     */
    private static float swordAttackDamage(final net.minecraft.world.item.ItemStack stack) {
        final net.minecraft.world.item.component.ItemAttributeModifiers mods =
            stack.get(net.minecraft.core.component.DataComponents.ATTRIBUTE_MODIFIERS);
        if (mods == null) {
            return 0.0F;
        }
        for (final net.minecraft.world.item.component.ItemAttributeModifiers.Entry entry : mods.modifiers()) {
            if (entry.attribute().is(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)) {
                return (float) entry.modifier().amount();
            }
        }
        return 0.0F;
    }
}