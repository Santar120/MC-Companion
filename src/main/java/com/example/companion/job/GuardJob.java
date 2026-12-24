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
    /** Damage dealt per hit. */
    private static final float ATTACK_DAMAGE = 4.0F;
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
        nearestHostile.hurt(face.damageSources().mobAttack(face), ATTACK_DAMAGE);
        nearestHostile.knockback(0.4, face.getX() - nearestHostile.getX(),
            face.getZ() - nearestHostile.getZ(), face.damageSources().mobAttack(face), ATTACK_DAMAGE, false);
        return "guarding (fighting a " + nearestHostile.getName().getString() + ")";
    }
}