package com.example.companion.job;

import com.example.companion.CompanionState;
import net.minecraft.world.entity.decoration.Mannequin;

/**
 * The minimal job orchestrator: holds the companion's current job and enforces the guard rails for
 * the {@code set_job} / {@code view_job} tools.
 *
 * <p>Guard rail: a job can only be set if its destination has been designated. For the MVP, only
 * {@link Job#FOLLOW} and {@link Job#IDLE} are always available (they need no designated area);
 * area-based jobs (farming, fishing, etc.) will check their designated area here once those jobs
 * land in step 3.</p>
 */
public final class JobOrchestrator {
    private JobOrchestrator() {}

    /**
     * Attempts to set the companion's job. Returns a result string for the LLM: either a success
     * confirmation or a guard-rail error explaining why the job can't be set.
     */
    public static String setJob(final CompanionState state, final Mannequin companion, final String jobId) {
        final Job job = Job.fromId(jobId);
        if (job == null) {
            return "Error: unknown job '" + jobId + "'. Available jobs: " + availableJobs();
        }

        // Guard rail: area-based jobs require a designated destination. MVP only has follow/idle.
        if (!isDesignated(job, companion)) {
            return "Error: the '" + job.id() + "' job hasn't been set up yet (its destination isn't "
                + "designated). Ask the player to designate it first.";
        }

        final Job previous = state.getCurrentJob();
        state.setCurrentJob(job);

        // Start the job's autonomous process. Each job that does something gets a fresh instance;
        // idle needs none.
        state.setFishingJob(job == Job.FISH ? new FishingJob() : null);
        state.setFollowJob(job == Job.FOLLOW ? new FollowJob() : null);
        state.setGuardJob(job == Job.GUARD ? new GuardJob() : null);

        // Farming needs the designated farm area + server to start, so it's initialized here.
        String farmNote = "";
        if (job == Job.FARM) {
            final FarmingJob farming = new FarmingJob();
            state.setFarmingJob(farming);
            if (companion.level() instanceof net.minecraft.server.level.ServerLevel level
                    && companion.level().getServer() != null) {
                farmNote = " " + farming.start(level, companion,
                    com.example.companion.CompanionManager.getDesignatedAreas(
                        companion.level().getServer()), companion.level().getServer());
            }
        } else {
            state.setFarmingJob(null);
        }

        return "Switched job from '" + previous.id() + "' to '" + job.id() + "' (" + job.description() + ")."
            + farmNote;
    }

    /** Returns a description of the current job for the {@code view_job} tool. */
    public static String viewJob(final CompanionState state) {
        final Job job = state.getCurrentJob();
        final FishingJob fishing = state.getFishingJob();
        if (job == Job.FISH && fishing != null) {
            return "Current job: 'fish' (" + job.description() + "). Status: " + fishing.status() + ".";
        }
        final FollowJob follow = state.getFollowJob();
        if (job == Job.FOLLOW && follow != null) {
            return "Current job: 'follow' (" + job.description() + "). Status: " + follow.status() + ".";
        }
        final GuardJob guard = state.getGuardJob();
        if (job == Job.GUARD && guard != null) {
            return "Current job: 'guard' (" + job.description() + "). Status: " + guard.status() + ".";
        }
        final FarmingJob farming = state.getFarmingJob();
        if (job == Job.FARM && farming != null) {
            return "Current job: 'farm' (" + job.description() + "). Status: " + farming.status() + ".";
        }
        return "Current job: '" + job.id() + "' (" + job.description() + ").";
    }

    /**
     * Whether a job's destination is designated and it can run. MVP: follow and idle need no area;
     * everything else requires a designated destination (none exist yet).
     */
    private static boolean isDesignated(final Job job, final Mannequin companion) {
        return switch (job) {
            case FOLLOW, IDLE, GUARD -> true;
            // Fishing finds its own water via its detector, so it's always settable; if there's no
            // water nearby the job simply reports that and stops.
            case FISH -> true;
            // Farming requires a designated farm area; the job reports if it's missing.
            case FARM -> true;
            // Other area-based jobs (smelting, ...) require a designated area, which doesn't exist
            // yet.
            default -> false;
        };
    }

    /** A comma-separated list of job ids the LLM can attempt to set. */
    public static String availableJobs() {
        final StringBuilder sb = new StringBuilder();
        for (final Job job : Job.values()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(job.id());
        }
        return sb.toString();
    }
}