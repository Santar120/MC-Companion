package com.example.companion.job;

/**
 * The companion's job catalog. Each job is a pre-defined, reliable process (mechanics = code);
 * the LLM only chooses WHICH job to run via the {@code set_job} tool. A job can only be set if its
 * destination has been designated (guard rails live in {@link JobOrchestrator}).
 *
 * <p>MVP ships with a minimal set to prove the pattern; more jobs (farming, fishing, smelting,
 * etc.) are added in later steps.</p>
 */
public enum Job {
    /** Stay put and guard the home area — the default / last-resort job. */
    GUARD("guard", "Guard the area"),
    /** Follow the player (adventure, cave-diving, gathering). */
    FOLLOW("follow", "Follow the player"),
    /** Fish in nearby water: walk to water, cast, reel, deposit the catch to a chest. */
    FISH("fish", "Fish in nearby water"),
    /** Farm at the designated farm area: plant, harvest, replant, deposit to the farm chest. */
    FARM("farm", "Farm the designated area"),
    /** Smelt at the designated furnace area: load smeltables, fuel, collect output. */
    SMELT("smelt", "Smelt at the furnace area"),
    /** Tend animals at the designated pen: breed and collect products. */
    ANIMAL("animal", "Tend the animals"),
    /** Go to the designated village and be present (the player trades manually). */
    VILLAGE("village", "Go to the village"),
    /** Sort items in a sign-labeled chest room. */
    ORGANIZE("organize", "Organize the chest room"),
    /** Craft missing/broken tools from inventory materials (self-sufficiency). */
    CRAFT("craft", "Craft tools from materials"),
    /** Quarry: dig a staircase straight down from a designated spot. */
    QUARRY("quarry", "Quarry straight down"),
    /** Woodcut: chop nearby trees and collect the wood. */
    WOOD("wood", "Chop nearby trees for wood"),
    /** Idle — no active job. */
    IDLE("idle", "Do nothing");

    private final String id;
    private final String description;

    Job(final String id, final String description) {
        this.id = id;
        this.description = description;
    }

    public String id() {
        return id;
    }

    public String description() {
        return description;
    }

    /** Returns the job with the given id, or null if unknown. */
    public static Job fromId(final String id) {
        if (id == null) {
            return null;
        }
        for (final Job job : values()) {
            if (job.id.equalsIgnoreCase(id)) {
                return job;
            }
        }
        return null;
    }
}