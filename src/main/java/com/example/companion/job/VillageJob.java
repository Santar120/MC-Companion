package com.example.companion.job;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The village job: runs at a designated villager/village area. Once set ({@code set_job("trade")}),
 * it pathfinds the companion to the villager area and stays near the villagers, so the player can
 * trade with them. It also tags the village when it arrives.
 *
 * <p>Note: fully automated trading (opening the trade UI and completing trades) is player-driven in
 * Minecraft — the companion positions itself at the village so trading is convenient, but the
 * actual trade interaction happens through the player's UI. This job handles the "go to the village
 * and be present" part.</p>
 */
public final class VillageJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(VillageJob.class);

    /** How close (blocks) the companion must be to the villager area to start. */
    private static final double WORK_REACH = 6.0;
    /** Range (blocks) to scan for villagers around the companion. */
    private static final double VILLAGER_RANGE = 16.0;

    /** The job's current phase. */
    public enum Phase { TRAVELING, AT_VILLAGE, DONE }

    private Phase phase = Phase.TRAVELING;
    private BlockPos villagerCenter;
    /** Whether a villager has been found nearby. */
    private boolean villagerFound = false;

    /**
     * Starts the job: resolves the designated villager area.
     */
    public String start(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                        final net.minecraft.server.MinecraftServer server) {
        final DesignatedArea.Area area = areas.find(DesignatedArea.Type.VILLAGER);
        if (area == null) {
            phase = Phase.DONE;
            return "There's no villager area designated yet. Ask the player to mark the village "
                + "first (stand near it and say 'this is our village').";
        }
        villagerCenter = area.center();
        phase = Phase.TRAVELING;
        LOGGER.info("Village job: village at {}", villagerCenter.toShortString());
        return "Heading to the village.";
    }

    /**
     * Advances the job by one server tick.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        switch (phase) {
            case TRAVELING -> travel(level, brain, face);
            case AT_VILLAGE -> stayNearVillagers(level, brain, face);
            case DONE -> { /* nothing */ }
        }
        return status();
    }

    /** Phase 1: pathfind to the villager area; switch to at-village when close. */
    private void travel(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (villagerCenter == null) {
            phase = Phase.DONE;
            return;
        }
        final Vec3 target = Vec3.atCenterOf(villagerCenter);
        if (brain.position().distanceToSqr(target) <= WORK_REACH * WORK_REACH) {
            phase = Phase.AT_VILLAGE;
            LOGGER.info("Village job: arrived at the village");
            return;
        }
        if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
            brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
        }
    }

    /** Phase 2: stay near the villagers so the player can trade; confirm villagers are present. */
    private void stayNearVillagers(final ServerLevel level, final net.minecraft.world.entity.Mob brain,
                                   final Mannequin face) {
        final net.minecraft.world.phys.AABB area = face.getBoundingBox().inflate(VILLAGER_RANGE, VILLAGER_RANGE, VILLAGER_RANGE);
        villagerFound = !level.getEntitiesOfClass(Villager.class, area, e -> e.isAlive() && !e.isDeadOrDying()).isEmpty();
        // Stay put near the village (don't wander off).
        if (brain.getNavigation().isDone()) {
            // Occasionally re-center on the village if we drifted.
            if (villagerCenter != null && brain.position().distanceToSqr(Vec3.atCenterOf(villagerCenter)) > 100.0) {
                final Vec3 target = Vec3.atCenterOf(villagerCenter);
                brain.getNavigation().moveTo(target.x, target.y, target.z, 0.8);
            }
        }
    }

    /** A short human-readable status for {@code view_job}. */
    public String status() {
        return switch (phase) {
            case TRAVELING -> "heading to the village";
            case AT_VILLAGE -> villagerFound ? "at the village (villagers nearby — ready to trade)"
                : "at the village (no villagers spotted nearby)";
            case DONE -> "done";
        };
    }

    public boolean isDone() {
        return phase == Phase.DONE;
    }
}