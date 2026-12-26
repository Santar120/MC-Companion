package com.example.companion.job;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * The follow job: keeps the companion near the player. Each server tick it finds the player to
 * follow (the nearest one, or a designated one) and, if they're too far, pathfinds the companion's
 * brain toward them. When close enough, it stops and waits.
 *
 * <p>This is the "king" job in the design — when following, the companion is on an adventure with
 * the player and everything else is on pause. Movement uses the brain's built-in pathfinding
 * (handles water, obstacles, jumping) rather than raw velocity.</p>
 */
public final class FollowJob {

    /** Distance (blocks) at which the companion considers itself "close enough" and stops. */
    private static final double FOLLOW_DISTANCE = 4.0;
    /** Distance (blocks) beyond which the companion starts walking toward the player. */
    private static final double START_FOLLOW_DISTANCE = 5.0;
    /**
     * Distance (blocks) beyond which the companion breaks into a sprint to catch up, even if the
     * player is walking. The sprint flag applies the same 1.3x speed boost a player's sprint gives
     * (a MOVEMENT_SPEED attribute modifier), so the companion visibly runs instead of walks.
     */
    private static final double SPRINT_CATCHUP_DISTANCE = 8.0;
    /** The player UUID to follow, or null to follow the nearest player. */
    private java.util.UUID followTarget;

    /**
     * Ticks until the next "edge hop" is allowed. When the built-in pathfinder reports the companion
     * is stuck in water (at a water→land edge), we give it a single small hop to clear the ledge —
     * this cooldown prevents spamming hops every tick.
     */
    private int hopCooldown = 0;
    /** Ticks to wait between edge hops (so it's a single hop, not a continuous fight). */
    private static final int HOP_COOLDOWN_TICKS = 30;

    /** Sets the specific player to follow (null = nearest player). */
    public void setFollowTarget(final java.util.UUID uuid) {
        this.followTarget = uuid;
    }

    /**
     * Advances the follow behavior by one server tick.
     *
     * @return a short status string for {@code view_job}.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        final Player target = resolveTarget(level, face);
        if (target == null) {
            brain.setSprinting(false);
            return "waiting for a player to follow";
        }

        final double distance = face.distanceTo(target);
        if (distance <= FOLLOW_DISTANCE) {
            // Close enough — stop moving and wait.
            brain.getNavigation().stop();
            brain.setSprinting(false);
            face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
                target.getEyePosition());
            return "following (close by " + target.getGameProfile().name() + ")";
        }

        // Too far — pathfind toward the player. Sprint when the player is running or the gap is
        // wide enough that walking would visibly fall behind (catch-up sprint). Movement is handled
        // entirely by the brain's built-in pathfinder (AmphibiousPathNavigation), which handles water,
        // obstacles, and jumping on its own.
        final boolean shouldSprint = target.isSprinting() || distance >= SPRINT_CATCHUP_DISTANCE;
        brain.setSprinting(shouldSprint);

        // Water-edge hop FIRST (before re-pathing): the built-in pathfinder routes through water fine,
        // but at a same-level water→land edge the companion needs a small hop up onto the ledge (a
        // player does this by jumping; a mob's swim just stalls into the ledge). The pathfinder has its
        // own stuck detector (isStuck()); when it reports stuck AND the companion is in water, give it
        // a SINGLE small hop (upward + slightly toward the player) to clear the ledge. Checked before
        // the re-path below so isStuck() is still set; the cooldown makes it a one-off hop, not a
        // continuous fight (which caused a tug-of-war).
        final boolean hopped = tryEdgeHop(brain, target.position());

        if (distance >= START_FOLLOW_DISTANCE
            && (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null)) {
            final Vec3 targetPos = target.position();
            brain.getNavigation().moveTo(targetPos.x, targetPos.y, targetPos.z, 1.0);
        }

        // Face the player while moving.
        face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
            target.getEyePosition());
        return "following " + target.getGameProfile().name() + " (" + String.format("%.0f", distance)
            + " blocks away" + (shouldSprint ? ", sprinting" : "") + (hopped ? ", hopping out" : "") + ")";
    }

    /**
     * Attempts a single small "edge hop" when the built-in pathfinder reports the companion is stuck
     * in water (at a water→land edge). Returns true if a hop was applied this tick. Uses the
     * pathfinder's own {@code isStuck()} signal (not hand-rolled position tracking) and a cooldown so
     * it's a one-off hop rather than a continuous override.
     */
    private boolean tryEdgeHop(final net.minecraft.world.entity.Mob brain, final Vec3 targetPos) {
        if (hopCooldown > 0) {
            hopCooldown--;
            return false;
        }
        // Only hop when the pathfinder itself says it's stuck, and the companion is in water.
        if (!brain.getNavigation().isStuck() || !brain.isInWater()) {
            return false;
        }
        // A single small hop: lift up (enough to clear a same-level ledge) and nudge slightly toward
        // the player so it lands on the land side rather than back in the water.
        final Vec3 to = targetPos.subtract(brain.position());
        final double horizontal = Math.sqrt(to.x * to.x + to.z * to.z);
        double nx = 0.0;
        double nz = 0.0;
        if (horizontal > 0.01) {
            nx = to.x / horizontal * 0.12; // gentle horizontal nudge toward the player
            nz = to.z / horizontal * 0.12;
        }
        // Small upward hop (a player's ledge-hop is modest; this clears a same-level edge without
        // launching it). jumpFromGround applies the vertical impulse; we add the horizontal nudge.
        brain.setDeltaMovement(nx, Math.max(brain.getDeltaMovement().y, 0.0) + 0.42, nz);
        brain.jumpFromGround();
        hopCooldown = HOP_COOLDOWN_TICKS;
        return true;
    }

    /** A short status for {@code view_job} (the live detail comes from ticking). */
    public String status() {
        return followTarget != null ? "following a designated player" : "following the nearest player";
    }

    /** Resolves the player to follow: the designated one, or the nearest online player. */
    private Player resolveTarget(final ServerLevel level, final Mannequin face) {
        if (followTarget != null) {
            final var entity = level.getEntity(followTarget);
            if (entity instanceof Player player && player.isAlive()) {
                return player;
            }
            // Designated target gone — fall back to nearest.
            followTarget = null;
        }
        Player nearest = null;
        double nearestDist = Double.MAX_VALUE;
        for (final Player player : level.getServer().getPlayerList().getPlayers()) {
            if (!player.isAlive() || player.level() != level) {
                continue;
            }
            final double dist = face.distanceTo(player);
            if (dist < nearestDist) {
                nearestDist = dist;
                nearest = player;
            }
        }
        return nearest;
    }
}