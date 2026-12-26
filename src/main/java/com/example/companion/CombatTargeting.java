package com.example.companion;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Makes nearby hostiles target the companion, so it's a real combat participant (guarding is
 * meaningful — mobs come at it and it must defend or flee). Without this, vanilla mobs ignore the
 * companion entirely (they target players only), so "guarding" had nothing to guard against.
 *
 * <p>Each tick, for the companion's brain, nearby hostiles that don't already have a valid target
 * are set to target the brain. This is a lightweight "taunt": we don't fight the mobs' own targeting
 * AI (if a player is a better target, they'll still pick the player); we just make the companion a
 * valid target when it's the closest/only option. Runs from {@link CompanionManager}'s tick loop.</p>
 */
public final class CombatTargeting {
    private static final Logger LOGGER = LoggerFactory.getLogger(CombatTargeting.class);

    /** Range (blocks) within which hostiles will target the companion. */
    private static final double TAUNT_RANGE = 16.0;
    /** Ticks between taunt passes (so we don't spam setTarget every tick for every mob). */
    private static final int TAUNT_INTERVAL_TICKS = 10;

    private CombatTargeting() {}

    /**
     * Taunts nearby hostiles to target the companion's brain (if it has one). Call each server tick
     * per companion.
     */
    public static void tick(final MinecraftServer server, final Mannequin face, final Mob brain) {
        if (brain == null || !(face.level() instanceof ServerLevel level)) {
            return;
        }
        // Pace the taunt so we don't call setTarget every tick for every nearby mob.
        if (brain.tickCount % TAUNT_INTERVAL_TICKS != 0) {
            return;
        }

        final AABB area = brain.getBoundingBox().inflate(TAUNT_RANGE, TAUNT_RANGE, TAUNT_RANGE);
        for (final LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, area,
                e -> e.isAlive() && !e.isDeadOrDying())) {
            if (!(entity instanceof Monster monster)) {
                continue; // Only hostile monsters taunt (not villagers, animals, etc.).
            }
            // Don't steal a target that's already valid and closer/more relevant (e.g. a player).
            // Only set the target if the mob has no target, or is already targeting us.
            final LivingEntity current = monster.getTarget();
            if (current != null && current != brain && current.isAlive()) {
                continue; // Already has a valid target (likely the player) — leave it.
            }
            monster.setTarget(brain);
        }
    }
}