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
        if (distance >= START_FOLLOW_DISTANCE
            && (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null)) {
            final Vec3 targetPos = target.position();
            brain.getNavigation().moveTo(targetPos.x, targetPos.y, targetPos.z, 1.0);
        }

        // Face the player while moving.
        face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
            target.getEyePosition());
        return "following " + target.getGameProfile().name() + " (" + String.format("%.0f", distance)
            + " blocks away" + (shouldSprint ? ", sprinting" : "") + ")";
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