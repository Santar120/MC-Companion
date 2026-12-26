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

        // Clear any lingering sprint flag on the brain (set by the follow job while chasing). The
        // flag is transient, but without this a companion switched away from follow mid-sprint
        // would keep the sprint state (speed boost + dust particles) into the next job.
        if (companion.level() instanceof net.minecraft.server.level.ServerLevel serverLevel) {
            final net.minecraft.world.entity.Mob brain =
                com.example.companion.CompanionManager.findLinkedBrain(serverLevel, companion.getUUID());
            if (brain != null) {
                brain.setSprinting(false);
            }
        }

        // Persist the current job so it survives rejoin (saved to the companion's memory.json).
        if (companion.level().getServer() != null) {
            com.example.companion.CompanionMemory.saveJob(companion.level().getServer(),
                companion.getUUID(), job.id());
        }

        // Chunk loader: force-load chunks around the companion when it has a working job (so it can
        // keep working while the player is away); release them for idle/guard/follow.
        updateChunkLoading(state, companion, job);

        // Job-aware loadout: when switching to a job that needs specific gear (quarry/fish/farm),
        // head home to equip the right loadout (and stash the rest) before starting the job.
        if (job == Job.QUARRY || job == Job.FISH || job == Job.FARM) {
            state.setCoordinatorMode(com.example.companion.AutoCoordinatorMode.LOADOUT);
        }

        // Start the job's autonomous process. Each job that does something gets a fresh instance;
        // idle needs none.
        state.setFishingJob(job == Job.FISH ? new FishingJob() : null);
        state.setFollowJob(job == Job.FOLLOW ? new FollowJob() : null);
        state.setGuardJob(job == Job.GUARD ? new GuardJob() : null);

        // Woodcutting works wherever the companion is (it scans for nearby trees), so it needs no
        // designated area — just start it. Cleared when switching to any other job.
        String woodNote = "";
        if (job == Job.WOOD) {
            final WoodcutterJob woodcutter = new WoodcutterJob();
            state.setWoodcutterJob(woodcutter);
            if (companion.level() instanceof net.minecraft.server.level.ServerLevel level) {
                woodNote = " " + woodcutter.start(level, companion);
            }
        } else {
            state.setWoodcutterJob(null);
        }

        // Area-based jobs need a designated area + server to start.
        String areaNote = "";
        state.setFarmingJob(null);
        state.setSmeltingJob(null);
        state.setAnimalJob(null);
        state.setVillageJob(null);
        state.setOrganizingJob(null);
        state.setCraftingJob(null);
        state.setQuarryingJob(null);

        // Crafting works from the inventory anywhere (no designated area needed).
        if (job == Job.CRAFT) {
            final CraftingJob crafting = new CraftingJob();
            state.setCraftingJob(crafting);
            if (companion.level() instanceof net.minecraft.server.level.ServerLevel level
                    && companion.level().getServer() != null) {
                areaNote = " " + crafting.start(level, companion,
                    com.example.companion.CompanionManager.getDesignatedAreas(companion.level().getServer()),
                    companion.level().getServer());
            }
        }

        if (job == Job.FARM || job == Job.SMELT || job == Job.ANIMAL
                || job == Job.VILLAGE || job == Job.ORGANIZE || job == Job.QUARRY) {
            if (companion.level() instanceof net.minecraft.server.level.ServerLevel level
                    && companion.level().getServer() != null) {
                final var areas = com.example.companion.CompanionManager.getDesignatedAreas(
                    companion.level().getServer());
                final var server = companion.level().getServer();
                switch (job) {
                    case FARM -> {
                        final FarmingJob farming = new FarmingJob();
                        state.setFarmingJob(farming);
                        areaNote = " " + farming.start(level, companion, areas, server);
                    }
                    case SMELT -> {
                        final SmeltingJob smelting = new SmeltingJob();
                        state.setSmeltingJob(smelting);
                        areaNote = " " + smelting.start(level, companion, areas, server);
                    }
                    case ANIMAL -> {
                        final AnimalFarmingJob animal = new AnimalFarmingJob();
                        state.setAnimalJob(animal);
                        areaNote = " " + animal.start(level, companion, areas, server);
                    }
                    case VILLAGE -> {
                        final VillageJob village = new VillageJob();
                        state.setVillageJob(village);
                        areaNote = " " + village.start(level, companion, areas, server);
                    }
                    case ORGANIZE -> {
                        final OrganizingJob organizing = new OrganizingJob();
                        state.setOrganizingJob(organizing);
                        areaNote = " " + organizing.start(level, companion, areas, server);
                    }
                    case QUARRY -> {
                        final QuarryingJob quarrying = new QuarryingJob();
                        state.setQuarryingJob(quarrying);
                        areaNote = " " + quarrying.start(level, companion, areas, server, null);
                    }
                    default -> { /* not an area job */ }
                }
            }
        }

        return "Switched job from '" + previous.id() + "' to '" + job.id() + "' (" + job.description() + ")."
            + areaNote + woodNote;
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
        final SmeltingJob smelting = state.getSmeltingJob();
        if (job == Job.SMELT && smelting != null) {
            return "Current job: 'smelt' (" + job.description() + "). Status: " + smelting.status() + ".";
        }
        final AnimalFarmingJob animal = state.getAnimalJob();
        if (job == Job.ANIMAL && animal != null) {
            return "Current job: 'animal' (" + job.description() + "). Status: " + animal.status() + ".";
        }
        final VillageJob village = state.getVillageJob();
        if (job == Job.VILLAGE && village != null) {
            return "Current job: 'trade' (" + job.description() + "). Status: " + village.status() + ".";
        }
        final OrganizingJob organizing = state.getOrganizingJob();
        if (job == Job.ORGANIZE && organizing != null) {
            return "Current job: 'organize' (" + job.description() + "). Status: " + organizing.status() + ".";
        }
        final CraftingJob crafting = state.getCraftingJob();
        if (job == Job.CRAFT && crafting != null) {
            return "Current job: 'craft' (" + job.description() + "). Status: " + crafting.status() + ".";
        }
        final QuarryingJob quarrying = state.getQuarryingJob();
        if (job == Job.QUARRY && quarrying != null) {
            return "Current job: 'quarry' (" + job.description() + "). Status: " + quarrying.status() + ".";
        }
        final WoodcutterJob woodcutter = state.getWoodcutterJob();
        if (job == Job.WOOD && woodcutter != null) {
            return "Current job: 'wood' (" + job.description() + ").";
        }
        return "Current job: '" + job.id() + "' (" + job.description() + ").";
    }

    /**
     * Updates the companion's chunk loading based on its job: working jobs (fish/farm/smelt/animal/
     * trade/organize) force-load chunks so the companion can keep working while the player is away;
     * idle/guard/follow release them. Tracks state so we don't double-load or double-unload.
     */
    private static void updateChunkLoading(final CompanionState state, final Mannequin companion, final Job job) {
        final boolean isWorkingJob = job == Job.FISH || job == Job.FARM || job == Job.SMELT
            || job == Job.ANIMAL || job == Job.VILLAGE || job == Job.ORGANIZE || job == Job.QUARRY;
        if (isWorkingJob && !state.chunksLoaded) {
            com.example.companion.ChunkLoader.load(companion);
            state.chunksLoaded = true;
        } else if (!isWorkingJob && state.chunksLoaded) {
            com.example.companion.ChunkLoader.unload(companion);
            state.chunksLoaded = false;
        }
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
            // Area-based jobs require a designated area; the jobs report if it's missing.
            case FARM, SMELT, ANIMAL, VILLAGE, ORGANIZE, QUARRY -> true;
            // Crafting works from the inventory anywhere — always settable.
            case CRAFT -> true;
            // Woodcutting scans for nearby trees anywhere — always settable.
            case WOOD -> true;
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