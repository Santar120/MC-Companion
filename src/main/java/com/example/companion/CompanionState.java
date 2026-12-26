package com.example.companion;

import com.example.companion.job.Job;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Per-companion runtime state, held in {@link CompanionManager} and keyed by the companion's UUID.
 *
 * <p>Unlike the old project (which persisted sessions/memories to JSONL on disk), the companion is
 * a single entity with a full context window, so its conversation lives in memory for the session.
 * This keeps the foundation simple; persistent memory can be layered on later if needed.</p>
 */
public final class CompanionState {

    /** One conversation message on the wire (system/user/assistant/tool). */
    public static final class Message {
        public final String role;
        public String content;
        /** Set for assistant messages that requested tool calls. */
        public JsonArray toolCalls;
        /** Set for tool result messages. */
        public String toolCallId;
        public String toolName;

        public Message(final String role, final String content) {
            this.role = role;
            this.content = content;
        }

        /** Builds the OpenAI-wire JSON object for this message. */
        public JsonObject toJson() {
            final JsonObject obj = new JsonObject();
            obj.addProperty("role", role);
            if (content != null) {
                obj.addProperty("content", content);
            } else {
                obj.add("content", com.google.gson.JsonNull.INSTANCE);
            }
            if (toolCalls != null && !toolCalls.isEmpty()) {
                obj.add("tool_calls", toolCalls);
            }
            if (toolCallId != null) {
                obj.addProperty("tool_call_id", toolCallId);
            }
            return obj;
        }
    }

    private final java.util.UUID uuid;

    /** The conversation history (most recent last), capped to a window. */
    private final Deque<Message> history = new ArrayDeque<>();
    /** Maximum number of history messages kept (full context window; generous cap). */
    private static final int MAX_HISTORY = 200;

    /** True while an LLM turn is running off-thread (prevents overlapping turns). */
    public volatile boolean agentBusy = false;
    /** Ticks since the last autonomous turn (for pacing). */
    public int ticksSinceLastTurn = 0;
    /** True while this companion's chunks are force-loaded (so it can work while the player is away). */
    public boolean chunksLoaded = false;

    /**
     * The companion's personal, always-on chunk loader state: the chunk the current force-load ticket
     * is centered on, and whether a ticket is active. Managed by {@link PersonalChunkLoader} (the
     * ticket follows the companion as he moves). In-memory only — re-established on world load.
     */
    public net.minecraft.world.level.ChunkPos chunkTicketCenter = null;
    public boolean chunkTicketActive = false;

    /** The auto-coordinator's current mode (IDLE / heading home / dumping). */
    private AutoCoordinatorMode coordinatorMode = AutoCoordinatorMode.IDLE;

    /**
     * The companion's brain position at the last hunger tick, used to measure travel distance for
     * hunger depletion. In-memory only (resets on world reload, which is fine — we just skip the
     * first tick's travel). Null until the first hunger tick.
     */
    public net.minecraft.world.phys.Vec3 lastHungerPos = null;

    /**
     * True once the companion has asked the player for food during the current hunger episode, so
     * it doesn't spam the request every tick. Reset to false once the companion eats (gets fed).
     */
    public boolean foodAsked = false;

    /** The currently active job. */
    private Job currentJob = Job.IDLE;
    /** Free-text personality/identity guide for the system prompt. */
    private String personality = "";

    /** The active fishing job instance (null when not fishing). */
    private com.example.companion.job.FishingJob fishingJob;
    /** The active follow job instance (null when not following). */
    private com.example.companion.job.FollowJob followJob;
    /** The active guard job instance (null when not guarding). */
    private com.example.companion.job.GuardJob guardJob;
    /** The active farming job instance (null when not farming). */
    private com.example.companion.job.FarmingJob farmingJob;
    /** The active smelting job instance (null when not smelting). */
    private com.example.companion.job.SmeltingJob smeltingJob;
    /** The active animal-farming job instance (null when not tending animals). */
    private com.example.companion.job.AnimalFarmingJob animalJob;
    /** The active village job instance (null when not going to the village). */
    private com.example.companion.job.VillageJob villageJob;
    /** The active organizing job instance (null when not organizing). */
    private com.example.companion.job.OrganizingJob organizingJob;
    /** The active crafting job instance (null when not crafting). */
    private com.example.companion.job.CraftingJob craftingJob;
    /** The active quarrying job instance (null when not quarrying). */
    private com.example.companion.job.QuarryingJob quarryingJob;
    /** The active woodcutting job instance (null when not chopping wood). */
    private com.example.companion.job.WoodcutterJob woodcutterJob;

    public CompanionState(final java.util.UUID uuid) {
        this.uuid = uuid;
    }

    public java.util.UUID uuid() {
        return uuid;
    }

    public Job getCurrentJob() {
        return currentJob;
    }

    public void setCurrentJob(final Job job) {
        this.currentJob = job == null ? Job.IDLE : job;
    }

    public String getPersonality() {
        return personality;
    }

    public void setPersonality(final String personality) {
        this.personality = personality == null ? "" : personality;
    }

    /** Returns the active fishing job, or null if not fishing. */
    public com.example.companion.job.FishingJob getFishingJob() {
        return fishingJob;
    }

    /** Sets (or clears, with null) the active fishing job. */
    public void setFishingJob(final com.example.companion.job.FishingJob job) {
        this.fishingJob = job;
    }

    /** Returns the active follow job, or null if not following. */
    public com.example.companion.job.FollowJob getFollowJob() {
        return followJob;
    }

    /** Sets (or clears, with null) the active follow job. */
    public void setFollowJob(final com.example.companion.job.FollowJob job) {
        this.followJob = job;
    }

    /** Returns the active guard job, or null if not guarding. */
    public com.example.companion.job.GuardJob getGuardJob() {
        return guardJob;
    }

    /** Sets (or clears, with null) the active guard job. */
    public void setGuardJob(final com.example.companion.job.GuardJob job) {
        this.guardJob = job;
    }

    /** Returns the active farming job, or null if not farming. */
    public com.example.companion.job.FarmingJob getFarmingJob() {
        return farmingJob;
    }

    /** Sets (or clears, with null) the active farming job. */
    public void setFarmingJob(final com.example.companion.job.FarmingJob job) {
        this.farmingJob = job;
    }

    /** Returns the active smelting job, or null if not smelting. */
    public com.example.companion.job.SmeltingJob getSmeltingJob() {
        return smeltingJob;
    }

    /** Sets (or clears, with null) the active smelting job. */
    public void setSmeltingJob(final com.example.companion.job.SmeltingJob job) {
        this.smeltingJob = job;
    }

    /** Returns the active animal-farming job, or null if not tending animals. */
    public com.example.companion.job.AnimalFarmingJob getAnimalJob() {
        return animalJob;
    }

    /** Sets (or clears, with null) the active animal-farming job. */
    public void setAnimalJob(final com.example.companion.job.AnimalFarmingJob job) {
        this.animalJob = job;
    }

    /** Returns the active village job, or null if not going to the village. */
    public com.example.companion.job.VillageJob getVillageJob() {
        return villageJob;
    }

    /** Sets (or clears, with null) the active village job. */
    public void setVillageJob(final com.example.companion.job.VillageJob job) {
        this.villageJob = job;
    }

    /** Returns the active organizing job, or null if not organizing. */
    public com.example.companion.job.OrganizingJob getOrganizingJob() {
        return organizingJob;
    }

    /** Sets (or clears, with null) the active organizing job. */
    public void setOrganizingJob(final com.example.companion.job.OrganizingJob job) {
        this.organizingJob = job;
    }

    /** Returns the active crafting job, or null if not crafting. */
    public com.example.companion.job.CraftingJob getCraftingJob() {
        return craftingJob;
    }

    /** Sets (or clears, with null) the active crafting job. */
    public void setCraftingJob(final com.example.companion.job.CraftingJob job) {
        this.craftingJob = job;
    }

    /** Returns the active quarrying job, or null if not quarrying. */
    public com.example.companion.job.QuarryingJob getQuarryingJob() {
        return quarryingJob;
    }

    /** Sets (or clears, with null) the active quarrying job. */
    public void setQuarryingJob(final com.example.companion.job.QuarryingJob job) {
        this.quarryingJob = job;
    }

    /** Returns the active woodcutting job, or null if not chopping wood. */
    public com.example.companion.job.WoodcutterJob getWoodcutterJob() {
        return woodcutterJob;
    }

    /** Sets (or clears, with null) the active woodcutting job. */
    public void setWoodcutterJob(final com.example.companion.job.WoodcutterJob job) {
        this.woodcutterJob = job;
    }

    /** Returns the auto-coordinator's current mode. */
    public AutoCoordinatorMode getCoordinatorMode() {
        return coordinatorMode;
    }

    /** Sets the auto-coordinator's mode. */
    public void setCoordinatorMode(final AutoCoordinatorMode mode) {
        this.coordinatorMode = mode == null ? AutoCoordinatorMode.IDLE : mode;
    }

    /** Appends a message to the history, enforcing the cap. */
    public void append(final Message message) {
        history.addLast(message);
        while (history.size() > MAX_HISTORY) {
            history.removeFirst();
        }
    }

    /** Returns a snapshot of the conversation history (most recent last). */
    public List<Message> getHistory() {
        synchronized (history) {
            return new ArrayList<>(history);
        }
    }

    /** Clears the conversation history (e.g. on a fresh start). */
    public void clearHistory() {
        synchronized (history) {
            history.clear();
        }
    }
}