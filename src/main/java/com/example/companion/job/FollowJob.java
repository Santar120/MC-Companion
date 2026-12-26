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

    // ---- Stuck detection (so the companion doesn't get stuck in a corner, e.g. on water) ----
    /** The brain's position at the last tick (for stuck detection). */
    private Vec3 lastPos = null;
    /** How many consecutive ticks the brain has been (nearly) stationary while it should be moving. */
    private int stuckTicks = 0;
    /** Ticks of being stationary before we consider it "stuck" and apply a fallback nudge. */
    private static final int STUCK_THRESHOLD_TICKS = 20;
    /** Horizontal movement (blocks) below which we count as "not moving" for stuck detection. */
    private static final double STUCK_MOVE_EPSILON = 0.05;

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
        // wide enough that walking would visibly fall behind (catch-up sprint).
        final boolean shouldSprint = target.isSprinting() || distance >= SPRINT_CATCHUP_DISTANCE;
        brain.setSprinting(shouldSprint);
        if (distance >= START_FOLLOW_DISTANCE
            && (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null)) {
            final Vec3 targetPos = target.position();
            brain.getNavigation().moveTo(targetPos.x, targetPos.y, targetPos.z, 1.0);
        }

        // Stuck detection: if the companion should be moving (it's far from the player) but hasn't
        // actually moved for a while, it's stuck (e.g. wedged in a water corner where the pathfinder
        // can't find a way out). Apply a direct nudge toward the player to break free.
        final boolean stuck = updateStuckDetection(brain, distance);
        if (stuck) {
            nudgeToward(brain, target.position());
        }

        // Face the player while moving.
        face.lookAt(net.minecraft.commands.arguments.EntityAnchorArgument.Anchor.EYES,
            target.getEyePosition());
        return "following " + target.getGameProfile().name() + " (" + String.format("%.0f", distance)
            + " blocks away" + (shouldSprint ? ", sprinting" : "") + (stuck ? ", unsticking" : "") + ")";
    }

    /**
     * Updates the stuck detector. Returns true if the companion is stuck (it should be moving because
     * it's far from the player, but it hasn't moved for {@link #STUCK_THRESHOLD_TICKS} ticks). Resets
     * the detector when it's moving or close to the player.
     */
    private boolean updateStuckDetection(final net.minecraft.world.entity.Mob brain, final double distance) {
        final Vec3 now = brain.position();
        if (lastPos != null
            && now.subtract(lastPos).horizontalDistanceSqr() < STUCK_MOVE_EPSILON * STUCK_MOVE_EPSILON) {
            stuckTicks++;
        } else {
            stuckTicks = 0;
        }
        lastPos = now;
        // Only consider it stuck when it's far enough that it SHOULD be moving.
        return distance > START_FOLLOW_DISTANCE && stuckTicks >= STUCK_THRESHOLD_TICKS;
    }

    /**
     * Applies a direct movement nudge toward the target, bypassing the (stuck) pathfinder. This is the
     * fallback that gets the companion out of tight spots like water corners or 90° block corners,
     * where A* pathfinding can't find a route. It moves the brain directly toward the player each tick
     * while stuck, and <b>jumps</b> when on the ground so it can hop over a corner obstacle it's
     * wedged against (instead of just pressing into it).
     */
    private void nudgeToward(final net.minecraft.world.entity.Mob brain, final Vec3 targetPos) {
        final Vec3 to = targetPos.subtract(brain.position());
        final double horizontal = Math.sqrt(to.x * to.x + to.z * to.z);
        if (horizontal < 0.01) {
            return; // Already on top of the target.
        }
        // Move directly toward the player at a modest speed. In water this swims; on land it walks.
        final double speed = 0.25;
        final double nx = to.x / horizontal * speed;
        final double nz = to.z / horizontal * speed;

        // Check "on the ground" FIRST, before "in water". This matters for SHALLOW water (water at the
        // same level as the land): the companion is standing on the bottom (onGround) but isInWater is
        // also true. In that case it should JUMP up onto the land (like a player holding space at the
        // water's edge), not just swim. Only DEEP water (not on the ground) should swim.
        if (brain.onGround()) {
            // On the ground (including shallow water) and stuck: JUMP toward the player so it can hop
            // up onto the land / over a corner obstacle it's wedged against, rather than pressing in.
            // jumpFromGround() applies the vertical jump impulse; we add the horizontal push toward the
            // player so it leaps in the right direction.
            brain.setDeltaMovement(nx, brain.getDeltaMovement().y, nz);
            brain.jumpFromGround();
        } else if (brain.isInWater()) {
            // Deep water (not on the ground): swim toward the player, holding roughly level (gentle
            // lift so it doesn't sink while making progress).
            double ny = brain.getDeltaMovement().y;
            if (ny < 0.0) {
                ny = 0.02;
            }
            brain.setDeltaMovement(nx, ny, nz);
        } else {
            // Airborne: keep pushing toward the player (gravity handles the rest).
            brain.setDeltaMovement(nx, brain.getDeltaMovement().y, nz);
        }
        // Also clear any stuck path so the pathfinder retries fresh next time.
        brain.getNavigation().stop();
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