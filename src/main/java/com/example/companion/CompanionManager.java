package com.example.companion;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Central manager for the companion: entity registration, attribute suppliers, spawning, the
 * per-companion state registry, chat wiring, and the server-tick autonomy loop.
 */
public final class CompanionManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionManager.class);

    /** Per-companion runtime state, keyed by the companion (Mannequin "face") UUID. */
    private static final Map<UUID, CompanionState> STATES = new ConcurrentHashMap<>();

    /**
     * Hearing range (blocks): how close a player must be for their public chat to reach the
     * companion. Set to effectively unlimited — the companion hears public chat from anywhere and
     * "open to everyone." The REPLY still respects proximity: nearby players get the overhead speech
     * bubble + 3D voice, while farther players get the reply in chat (so it's never lost). Set a
     * finite value here to re-limit hearing to a radius.
     */
    private static final double HEARING_RANGE = Double.MAX_VALUE;

    /** The designated areas for the current world (home, farm, furnace, villager, fishing). */
    private static com.example.companion.job.DesignatedArea designatedAreas;

    /** Counter for the periodic companion-restore scan (avoids scanning every tick). */
    private static int restoreScanCounter = 0;
    /** How often (ticks) to scan for companions to restore from memory. */
    private static final int RESTORE_SCAN_INTERVAL = 5;

    /** Counter for the periodic LoadSkin re-send after world start (covers resume). */
    private static int skinResendTicks = 0;
    /** How long (ticks) after world start to keep re-sending LoadSkin for world companions. */
    private static final int SKIN_RESEND_WINDOW_TICKS = 100;

    /** Counter for periodically persisting each companion's position (so it can be found on reload). */
    private static int positionSaveCounter = 0;
    /** How often (ticks) to save each companion's position to memory (~every 10 seconds). */
    private static final int POSITION_SAVE_INTERVAL = 200;

    /**
     * The registered entity type for the CompanionMob "brain" entity. Registered via
     * DeferredRegister so it happens at the RegisterEvent (when the entity_type registry is still
     * writable) instead of during mod construction, when the built-in registries are already frozen.
     */
    private static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
        DeferredRegister.create(Registries.ENTITY_TYPE, CompanionMod.MODID);

    private static final RegistryObject<EntityType<CompanionMob>> COMPANION_MOB_TYPE =
        ENTITY_TYPES.register("companion_mob", () -> EntityType.Builder.<CompanionMob>of(CompanionMob::new, MobCategory.MISC)
            .sized(0.6F, 1.8F)
            .build(ENTITY_TYPES.key("companion_mob")));

    private CompanionManager() {}

    /** Returns the CompanionMob entity type if it has been registered, otherwise null. */
    public static EntityType<CompanionMob> companionMobTypeOrNull() {
        try {
            return COMPANION_MOB_TYPE.get();
        } catch (final IllegalStateException e) {
            return null;
        }
    }

    /**
     * Registers entity types, attribute suppliers, and event listeners. Called once during mod
     * construction.
     */
    public static void register(final FMLJavaModLoadingContext context) {
        // Defer entity-type registration to the mod event bus (RegisterEvent), when the registry is
        // writable.
        ENTITY_TYPES.register(context.getModBusGroup());

        // Provide the CompanionMob attribute supplier so the LivingEntity constructor can read max
        // health.
        EntityAttributeCreationEvent.BUS.addListener(
            event -> event.put(COMPANION_MOB_TYPE.get(), CompanionMob.createAttributes().build()));

        // Server-tick hook: drives autonomous LLM turns (paced) for each companion.
        TickEvent.ServerTickEvent.Pre.BUS.addListener(CompanionManager::onServerTick);

        // Chat wiring: nearby player chat reaches the companion and triggers a reply.
        ServerChatEvent.BUS.addListener(CompanionManager::onServerChat);

        // Auto-spawn: when enabled in the config, spawn the companion near the player when they log
        // in (so it spawns right next to them, not at the world spawn which can be far away).
        net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent.BUS.addListener(
            CompanionManager::onPlayerLoggedIn);

        // Stop the local skin server on shutdown (so it doesn't linger).
        ServerStoppingEvent.BUS.addListener(CompanionManager::onServerStopping);

        // On world start, re-send LoadSkin for any companion Mannequin present (covers resume, where
        // the companion is restored/a leftover and needs its local skin applied).
        net.minecraftforge.event.server.ServerStartedEvent.BUS.addListener(CompanionManager::onServerStarted);

        // Death handling: respawn the companion at its bed/spawn point with memories intact.
        LivingDeathEvent.BUS.addListener(CompanionManager::onLivingDeath);

        // /companion command (spawn + personality customization; kept for debugging/creative).
        CompanionCommand.register(context);
        // /dm <name> <message> command (privately message a companion at any distance).
        CompanionCommand.registerDmCommand(context);

        LOGGER.info("Companion manager registered");
    }

    /** Returns the state for a companion UUID, or null if not tracked. */
    public static CompanionState getState(final UUID uuid) {
        return STATES.get(uuid);
    }

    /**
     * Returns the designated areas for the current world, loading them from disk on first access.
     * Jobs use this to find where their destination is.
     */
    public static synchronized com.example.companion.job.DesignatedArea getDesignatedAreas(
            final MinecraftServer server) {
        if (designatedAreas == null) {
            designatedAreas = com.example.companion.job.DesignatedArea.load(server);
        }
        return designatedAreas;
    }

    /**
     * Server tick: for each tracked companion that isn't busy and has waited long enough (paced by
     * {@code turnPacingTicks}), kick off an autonomous LLM turn off the main thread.
     */
    private static void onServerTick(final TickEvent.ServerTickEvent.Pre event) {
        final MinecraftServer server = event.server();
        if (server == null) {
            return;
        }
        // Only run on the server thread (the tick event already runs there, but guard against any
        // off-thread dispatch).
        if (!server.isSameThread()) {
            return;
        }

        // Restore companions whose memory exists but whose runtime state was lost (e.g. after a
        // world reload, when the in-memory state map is empty but the entities loaded back).
        restoreCompanionsFromMemory(server);

        // For a short window after world start, re-send LoadSkin for world companions (covers resume,
        // where the first attempt may run before entities/client are ready). Fire every tick for the
        // first ~10 ticks (to catch the client as soon as it's ready, shrinking the default-skin
        // flash), then every 20 ticks for the rest of the window.
        if (skinResendTicks < SKIN_RESEND_WINDOW_TICKS) {
            skinResendTicks++;
            final boolean sendNow = skinResendTicks <= 10 || skinResendTicks % 20 == 0;
            if (sendNow) {
                for (final ServerLevel level : server.getAllLevels()) {
                    for (final net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
                        if (entity instanceof Mannequin mannequin
                                && hasCompanionMemory(server, mannequin.getUUID())) {
                            com.example.companion.network.CompanionSpeechPacket.sendLoadSkin(mannequin);
                        }
                    }
                }
            }
        }

        if (STATES.isEmpty()) {
            return;
        }

        final Integer pacingCfg = CompanionConfig.TURN_PACING_TICKS.get();
        final int pacing = pacingCfg != null && pacingCfg > 0 ? pacingCfg : 40;

        positionSaveCounter++;

        for (final Map.Entry<UUID, CompanionState> entry : STATES.entrySet()) {
            final CompanionState state = entry.getValue();

            final Mannequin companion = findCompanion(server, entry.getKey());
            if (companion == null) {
                continue; // Face gone (despawned/removed); state will be cleaned up elsewhere.
            }

            // Personal chunk loader: the companion's own always-on chunk loader. Keeps a small area
            // force-loaded around him at all times (following him as he moves), so he's "his own
            // entity" — he can exist/work/travel without the player being nearby. Not job-based.
            PersonalChunkLoader.tick(companion, state);

            // Persist the companion's position periodically, so on world re-entry we know where to
            // force-load his chunk (even if the player is far away). Without this, a companion that
            // moved away from its spawn point wouldn't be found on reload -> a duplicate would spawn.
            if (positionSaveCounter % POSITION_SAVE_INTERVAL == 0) {
                CompanionMemory.savePosition(server, entry.getKey(),
                    companion.getX(), companion.getY(), companion.getZ());
            }

            // General item pickup: the companion picks up dropped items near it (tools, wood, drops,
            // food) into its inventory — like a player. This is how the player gives it items (e.g.
            // throwing it an axe). Runs before the hunger tick so picked-up food can be eaten.
            ItemPickup.pickupNearby(companion);

            // Hunger tick: deplete hunger from travel/working, auto-eat from the inventory, apply
            // the starving slowness penalty, and trigger a FOOD_RUN when hungry with no food. Runs
            // before the job tick so a freshly-triggered FOOD_RUN is picked up by the coordinator.
            final net.minecraft.world.entity.Mob hungerBrain =
                companion.level() instanceof ServerLevel hungerLevel
                    ? findLinkedBrain(hungerLevel, companion.getUUID()) : null;
            HungerSystem.tick(server, companion, state, hungerBrain);

            // Combat targeting: make nearby hostiles target the companion so it's a real combat
            // participant (guarding is meaningful — mobs come at it). Without this, vanilla mobs
            // ignore the companion (they target players only).
            CombatTargeting.tick(server, companion, hungerBrain);

            // Tick the active job's autonomous process (e.g. fishing) every server tick, independent
            // of LLM turns. Jobs are pure code — no LLM involved.
            tickActiveJob(server, companion, state);

            // Skip autonomous LLM turns when idle — an idle companion has nothing to do, so it
            // shouldn't burn LLM calls or pollute its conversation with check-in prompts every cycle.
            // (Autonomous turns matter for working jobs: the companion can report status, switch
            // jobs, or react to its environment.)
            if (state.getCurrentJob() == null || state.getCurrentJob() == com.example.companion.job.Job.IDLE) {
                continue;
            }

            if (state.agentBusy) {
                continue;
            }
            state.ticksSinceLastTurn++;
            if (state.ticksSinceLastTurn < pacing) {
                continue;
            }

            state.ticksSinceLastTurn = 0;
            state.agentBusy = true;

            // Debug aid: when debugTicks is on, announce each autonomous cycle in chat so the player
            // can see the loop actually running (name, current job, conversation size).
            if (Boolean.TRUE.equals(CompanionConfig.DEBUG_TICKS.get())) {
                final String name = companion.getCustomName() != null
                    ? companion.getCustomName().getString() : "Companion";
                final String job = state.getCurrentJob() != null ? state.getCurrentJob().id() : "idle";
                final int messages = state.getHistory().size();
                server.getPlayerList().broadcastSystemMessage(
                    net.minecraft.network.chat.Component.literal(
                        "[Companion cycle] " + name + " — job: " + job + ", conversation: " + messages + " msgs"),
                    false);
            }

            final MinecraftServer finalServer = server;
            net.minecraft.util.Util.backgroundExecutor().execute(() -> {
                try {
                    final CompanionAgent agent = new CompanionAgent(finalServer, companion, state,
                        new com.example.companion.llm.LlmClient());
                    // Autonomous turn: a light nudge prompt so the companion can act on its own
                    // (report status, switch jobs, etc.) without the player saying anything.
                    // Non-persistent: the autonomous check-in is an internal nudge and shouldn't
                    // bloat the conversation with prompt/response messages every cycle.
                    agent.runTurn("(autonomous check-in: briefly consider your current job and whether "
                        + "anything needs your attention; if nothing does, say nothing by returning an "
                        + "empty response.)", false);
                } catch (final Exception e) {
                    LOGGER.error("Autonomous turn failed for companion {}", entry.getKey(), e);
                } finally {
                    state.agentBusy = false;
                }
            });
        }
    }

    /**
     * Chat wiring: when a player speaks, if a companion is nearby, trigger an LLM turn so the
     * companion hears and replies (via speech bubble).
     */
    private static void onServerChat(final ServerChatEvent event) {
        final ServerPlayer player = event.getPlayer();
        final String message = event.getMessage().getString();
        if (message == null || message.isEmpty()) {
            return;
        }
        final MinecraftServer server = player.level().getServer();
        if (server == null) {
            return;
        }

        for (final Map.Entry<UUID, CompanionState> entry : STATES.entrySet()) {
            final Mannequin companion = findCompanion(server, entry.getKey());
            if (companion == null) {
                LOGGER.debug("Chat from {} skipped: companion {} not found in world",
                    player.getGameProfile().name(), entry.getKey());
                continue;
            }
            final double dist = player.distanceTo(companion);
            if (dist > HEARING_RANGE) {
                LOGGER.info("Chat from {} skipped: companion too far ({} blocks > {} hearing range)",
                    player.getGameProfile().name(), String.format("%.0f", dist), HEARING_RANGE);
                continue;
            }
            final CompanionState state = entry.getValue();
            if (state.agentBusy) {
                LOGGER.info("Chat from {} skipped: companion already busy", player.getGameProfile().name());
                continue; // Already thinking; skip to avoid overlapping turns.
            }
            LOGGER.info("Chat from {} heard by companion at {} blocks — starting turn",
                player.getGameProfile().name(), String.format("%.0f", dist));

            final String prompt = player.getGameProfile().name() + ": " + message;
            state.agentBusy = true;
            state.ticksSinceLastTurn = 0;
            // Show the animated "Thinking..." bubble while the LLM processes.
            com.example.companion.network.CompanionSpeechPacket.sendThinking(companion, true);
            final MinecraftServer finalServer = server;
            final java.util.UUID chattingPlayer = player.getUUID();
            net.minecraft.util.Util.backgroundExecutor().execute(() -> {
                try {
                    final CompanionAgent agent = new CompanionAgent(finalServer, companion, state,
                        new com.example.companion.llm.LlmClient());
                    // Tell the agent who it's talking to, so the 'whisper' tool can privately message
                    // them (the companion can choose public 'say' or private 'whisper' by context).
                    agent.setConversationPlayer(chattingPlayer);
                    agent.runTurn(prompt);
                } catch (final Exception e) {
                    LOGGER.error("Chat turn failed for companion {}", entry.getKey(), e);
                } finally {
                    state.agentBusy = false;
                    // Clear the thinking bubble once the turn is done (the response bubble takes over).
                    com.example.companion.network.CompanionSpeechPacket.sendThinking(companion, false);
                }
            });
            break; // One companion responds to a given chat message.
        }
    }

    /**
     * Triggers a <b>direct message</b> turn: the companion replies <b>privately to the given player</b>
     * (only they see it), regardless of distance. Used by the {@code /dm} command. Unlike {@link
     * #onServerChat}, there's no hearing-range check — a DM reaches the companion from anywhere.
     *
     * @return true if the DM turn was started, false if the companion is busy or not found.
     */
    public static boolean sendDirectMessage(final MinecraftServer server, final ServerPlayer sender,
                                            final Mannequin companion, final String message) {
        final CompanionState state = STATES.get(companion.getUUID());
        if (state == null) {
            LOGGER.warn("DM to {} failed: companion {} not tracked in state", companion.getName().getString(),
                companion.getUUID());
            return false; // Not tracked.
        }
        if (state.agentBusy) {
            LOGGER.info("DM to {} skipped: companion already busy", companion.getName().getString());
            return false; // Already thinking.
        }
        final String prompt = sender.getGameProfile().name() + ": " + message;
        state.agentBusy = true;
        state.ticksSinceLastTurn = 0;
        LOGGER.info("DM from {} to companion {} — starting turn", sender.getGameProfile().name(),
            companion.getName().getString());
        net.minecraft.util.Util.backgroundExecutor().execute(() -> {
            try {
                final CompanionAgent agent = new CompanionAgent(server, companion, state,
                    new com.example.companion.llm.LlmClient());
                // Mark this turn as a DM so the companion's reply goes privately to the sender.
                agent.setDmRecipient(sender.getUUID());
                // Also set the conversation player so the 'whisper' tool works in a DM turn too.
                agent.setConversationPlayer(sender.getUUID());
                final String response = agent.runTurn(prompt);
                LOGGER.info("DM turn completed for companion {} — response: {}",
                    companion.getUUID(), response == null ? "(null)" : response.substring(0, Math.min(80, response.length())));
            } catch (final Exception e) {
                LOGGER.error("DM turn failed for companion {}", companion.getUUID(), e);
            } finally {
                state.agentBusy = false;
            }
        });
        return true;
    }

    /** Finds a companion (Mannequin face) by UUID across all levels, or null. */
    private static Mannequin findCompanion(final MinecraftServer server, final UUID uuid) {
        for (final ServerLevel level : server.getAllLevels()) {
            final net.minecraft.world.entity.Entity entity = level.getEntity(uuid);
            if (entity instanceof Mannequin mannequin) {
                return mannequin;
            }
        }
        return null;
    }

    /**
     * Restores companions whose persistent memory exists but whose runtime state was lost (e.g.
     * after a world reload). Scans loaded Mannequins for ones with a companion memory directory
     * that aren't yet tracked, and rebuilds their state (conversation history + personality) from
     * disk. This is what makes the companion's memory survive restarts.
     */
    private static void restoreCompanionsFromMemory(final MinecraftServer server) {
        // Only scan periodically (every 100 ticks) to avoid scanning all entities every tick.
        restoreScanCounter++;
        if (restoreScanCounter < RESTORE_SCAN_INTERVAL) {
            return;
        }
        restoreScanCounter = 0;

        for (final ServerLevel level : server.getAllLevels()) {
            for (final net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
                if (!(entity instanceof Mannequin mannequin)) {
                    continue;
                }
                final UUID uuid = mannequin.getUUID();
                // Hide the default "NPC" description line on any companion Mannequin (fixes existing
                // companions spawned before the fix; the reflection sets it on the live entity).
                hideMannequinDescription(mannequin);
                if (STATES.containsKey(uuid)) {
                    continue; // Already tracked.
                }
                // Does this Mannequin have companion memory? Check for a memory directory.
                if (!hasCompanionMemory(server, uuid)) {
                    continue;
                }
                // Restore its state from disk.
                final CompanionState state = new CompanionState(uuid);
                final String personality = CompanionMemory.loadPersonality(server, uuid);
                if (personality != null) {
                    state.setPersonality(personality);
                }
                // Restore the current job (so it survives rejoin, e.g. keeps following).
                final String savedJob = CompanionMemory.loadJob(server, uuid);
                if (savedJob != null && !savedJob.isEmpty()) {
                    final com.example.companion.job.Job job =
                        com.example.companion.job.Job.fromId(savedJob);
                    if (job != null) {
                        state.setCurrentJob(job);
                        // Create the job instance so it actually runs. Simple jobs (follow/guard)
                        // are created directly; area jobs (farm/fish/etc.) need their designated
                        // area, which the orchestrator/coordinator sets up when the job runs.
                        switch (job) {
                            case FOLLOW -> state.setFollowJob(new com.example.companion.job.FollowJob());
                            case GUARD -> state.setGuardJob(new com.example.companion.job.GuardJob());
                            default -> { /* area jobs set up their instance via the orchestrator */ }
                        }
                        LOGGER.info("Restored companion {} job: {}", uuid, job.id());
                    }
                }
                // Load the conversation history into the state.
                for (final CompanionMemory.Entry entry : CompanionMemory.loadSession(server, uuid)) {
                    final CompanionState.Message msg = new CompanionState.Message(entry.role, entry.content);
                    msg.toolCallId = entry.toolCallId.isEmpty() ? null : entry.toolCallId;
                    msg.toolName = entry.toolName.isEmpty() ? null : entry.toolName;
                    msg.toolCalls = entry.toolCalls;
                    state.append(msg);
                }
                STATES.put(uuid, state);
                LOGGER.info("Restored companion {} from memory ({} messages)", uuid, state.getHistory().size());

                // Tell the client to load the local custom skin for this restored companion (so the
                // skin persists across rejoin, not just fresh spawn).
                com.example.companion.network.CompanionSpeechPacket.sendLoadSkin(mannequin);
            }
        }
    }

    /**
     * Whether the world already has a companion (a Mannequin with companion memory). Used to avoid
     * auto-spawning a duplicate on resume (the saved companion is restored by the periodic scan).
     */
    private static boolean worldHasCompanion(final MinecraftServer server) {
        // First: is a companion entity currently loaded in the world?
        for (final ServerLevel level : server.getAllLevels()) {
            for (final net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
                if (entity instanceof Mannequin mannequin && hasCompanionMemory(server, mannequin.getUUID())) {
                    return true;
                }
            }
        }
        // Also: does any companion MEMORY exist for this world? If so, a companion is expected (it's
        // being force-loaded/restored) — don't auto-spawn a duplicate even if its chunk hasn't loaded
        // yet. This prevents the duplicate-spawn bug when the player logs in far from the companion.
        return !CompanionMemory.listCompanionUuids(server).isEmpty();
    }

    /** Whether a companion memory directory exists for the given UUID. */
    private static boolean hasCompanionMemory(final MinecraftServer server, final UUID uuid) {
        final java.nio.file.Path dir = server.getWorldPath(
            new net.minecraft.world.level.storage.LevelResource("companion")).resolve(uuid.toString());
        return java.nio.file.Files.exists(dir);
    }

    /**
     * Ticks the companion's active job (if any) for this server tick. Jobs are pure code processes
     * (no LLM). Fishing, follow, and guard are implemented; more jobs plug in here.
     */
    private static void tickActiveJob(final MinecraftServer server, final Mannequin companion,
                                      final CompanionState state) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }

        // Note: chunk loading is now handled by the companion's personal, always-on chunk loader
        // (PersonalChunkLoader, ticked in onServerTick) — no job-based load/unload here.

        // Auto-coordinator: if the companion's inventory is full, it heads home and dumps before
        // doing anything else. While the coordinator is managing (heading home / dumping), skip the
        // normal job tick.
        final net.minecraft.world.entity.Mob brainForCoord = findLinkedBrain(level, companion.getUUID());
        if (brainForCoord != null
                && AutoCoordinator.tick(level, companion, state, brainForCoord,
                    getDesignatedAreas(server), server)) {
            return; // The coordinator is handling this tick.
        }

        final com.example.companion.job.FishingJob fishing = state.getFishingJob();
        if (fishing != null && !fishing.isDone()) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                fishing.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.FollowJob follow = state.getFollowJob();
        if (follow != null) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                follow.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.GuardJob guard = state.getGuardJob();
        if (guard != null) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                guard.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.FarmingJob farming = state.getFarmingJob();
        if (farming != null && !farming.isDone()) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                farming.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.SmeltingJob smelting = state.getSmeltingJob();
        if (smelting != null && !smelting.isDone()) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                smelting.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.AnimalFarmingJob animal = state.getAnimalJob();
        if (animal != null && !animal.isDone()) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                animal.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.VillageJob village = state.getVillageJob();
        if (village != null && !village.isDone()) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                village.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.OrganizingJob organizing = state.getOrganizingJob();
        if (organizing != null && !organizing.isDone()) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                organizing.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.CraftingJob crafting = state.getCraftingJob();
        if (crafting != null && !crafting.isDone()) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                crafting.tick(level, companion, brain);
            }
            return;
        }

        final com.example.companion.job.QuarryingJob quarrying = state.getQuarryingJob();
        if (quarrying != null && !quarrying.isDone()) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                quarrying.tick(level, companion, brain);
            }
            return;
        }

        // Woodcutting: chop nearby trees (continues until the job is switched away).
        final com.example.companion.job.WoodcutterJob woodcutter = state.getWoodcutterJob();
        if (woodcutter != null) {
            final net.minecraft.world.entity.Mob brain = findLinkedBrain(level, companion.getUUID());
            if (brain != null) {
                woodcutter.tick(level, companion, brain);
            }
            return;
        }
    }

    /** Finds the invisible "brain" Mob linked to a companion's Mannequin (public: the job
     *  orchestrator uses this to reset transient brain state, e.g. the sprint flag, on job switch). */
    public static net.minecraft.world.entity.Mob findLinkedBrain(final ServerLevel level, final UUID companionUuid) {
        for (final net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
            if (entity instanceof CompanionMob mob
                    && mob.getLinkedMannequinUuid() != null
                    && mob.getLinkedMannequinUuid().equals(companionUuid)) {
                return mob;
            }
        }
        return null;
    }

    /**
     * Auto-spawn: when {@code autoSpawn} is enabled in the config, spawn the companion near the
     * first online player when the world finishes loading. This is the config-page replacement for
     * the in-game {@code /companion spawn} command (which is kept for debugging/creative).
     */
    /**
     * On world start, re-send LoadSkin for any companion Mannequin present in the world (after a
     * short delay so the client is ready). This covers resume, where the companion is restored from
     * memory or is a leftover, and needs its local skin applied.
     */
    private static void onServerStarted(final net.minecraftforge.event.server.ServerStartedEvent event) {
        // Reset the skin re-send counter so the periodic re-send runs for a short window after start
        // (covers resume, where the first attempt may run before entities/client are ready).
        skinResendTicks = 0;
        // Force-load a chunk around each known companion's last-known position, so the companion is
        // loaded and restored even when the player is far away. Without this, a companion that moved
        // away from its spawn point wouldn't be in a loaded chunk on reload -> not found -> a
        // duplicate would auto-spawn. (The personal chunk loader then keeps its chunks loaded.)
        forceLoadCompanionChunks(event.getServer());
    }

    /**
     * Force-loads a small chunk area around each companion's last-saved position (or spawn point), so
     * the companion entity loads and gets restored by the periodic scan — even when the player logs in
     * far away. This prevents the duplicate-spawn bug where a far-away companion wasn't found.
     */
    private static void forceLoadCompanionChunks(final MinecraftServer server) {
        if (server == null) {
            return;
        }
        for (final UUID uuid : CompanionMemory.listCompanionUuids(server)) {
            // Prefer the last-saved position; fall back to the saved spawn point (bed).
            double x, y, z;
            final double[] pos = CompanionMemory.loadPosition(server, uuid);
            if (pos != null) {
                x = pos[0]; y = pos[1]; z = pos[2];
            } else {
                final int[] spawn = CompanionMemory.loadSpawnPoint(server, uuid);
                if (spawn == null) {
                    continue; // No position info — can't force-load; skip.
                }
                x = spawn[0]; y = spawn[1]; z = spawn[2];
            }
            // Force-load a 3x3-chunk area around the position (radius 1) so the companion loads.
            final net.minecraft.world.level.ChunkPos chunkPos =
                net.minecraft.world.level.ChunkPos.containing(net.minecraft.core.BlockPos.containing(x, y, z));
            for (final ServerLevel level : server.getAllLevels()) {
                level.getChunkSource().addTicketWithRadius(
                    net.minecraft.server.level.TicketType.FORCED, chunkPos, 1);
            }
            LOGGER.info("Force-loaded chunks around companion {} at {} to restore it on world start",
                uuid, chunkPos);
        }
    }

    /** Stops the local skin server when the server shuts down (so it doesn't linger). */
    private static void onServerStopping(final ServerStoppingEvent event) {
        // Clear per-world state so a new world starts fresh (otherwise the old companion's state
        // lingers in STATES and blocks auto-spawn in the new world).
        STATES.clear();
        designatedAreas = null;
    }

    /**
     * Auto-spawn: when the player logs in and auto-spawn is enabled, spawn the companion right
     * next to them. Triggering on player login (not server start) guarantees the companion spawns
     * near the player, not at the world spawn (which can be far away).
     */
    private static void onPlayerLoggedIn(final net.minecraftforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent event) {
        final Boolean autoSpawn = CompanionConfig.AUTO_SPAWN.get();
        if (autoSpawn == null || !autoSpawn) {
            return;
        }
        // Don't double-spawn if a companion already exists (e.g. from a previous session or command).
        if (!STATES.isEmpty()) {
            return;
        }
        if (!(event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player)) {
            return;
        }
        final MinecraftServer server = player.level().getServer();
        if (server == null) {
            return;
        }

        // Don't spawn a duplicate if the world already has a companion (e.g. on resume, the saved
        // companion is restored from memory by the periodic scan, which also sends its LoadSkin).
        // Only auto-spawn if no companion exists in the world yet.
        if (worldHasCompanion(server)) {
            return;
        }

        // Spawn in a 5x5 area around the player (random offset within +/-2 blocks) so it doesn't
        // spawn right on top of them.
        final java.util.Random random = new java.util.Random();
        final double offsetX = (random.nextInt(5) - 2); // -2..+2
        final double offsetZ = (random.nextInt(5) - 2); // -2..+2
        final Vec3 position = player.position().add(offsetX, 0, offsetZ);
        final float yaw = player.getYRot();
        final String name = CompanionConfig.SPAWN_NAME.get();
        final String personality = CompanionConfig.SPAWN_PERSONALITY.get();
        final Mannequin companion = spawnCompanion(server.overworld(),
            name != null && !name.isBlank() ? name : "Companion", position, yaw,
            personality != null ? personality : "");
        if (companion != null) {
            LOGGER.info("Auto-spawned companion '{}' next to the player on login", name);
        }
    }

    /**
     * Death handling: when a companion dies, respawn it at its bed/spawn point (or the world spawn)
     * with its memories intact. The companion keeps its UUID, so its persistent memory (conversation
     * + personality) is automatically preserved — the player can just walk back to it.
     */
    private static void onLivingDeath(final LivingDeathEvent event) {
        if (!(event.getEntity() instanceof Mannequin dead)) {
            return;
        }
        final UUID uuid = dead.getUUID();
        final CompanionState state = STATES.get(uuid);
        if (state == null) {
            return; // Not a tracked companion.
        }
        if (!(dead.level() instanceof ServerLevel level) || level.getServer() == null) {
            return;
        }
        final MinecraftServer server = level.getServer();

        LOGGER.info("Companion {} died — respawning at its bed/spawn point", uuid);

        // Determine the respawn position: the saved bed/spawn point, or the world spawn.
        int[] spawn = CompanionMemory.loadSpawnPoint(server, uuid);
        final net.minecraft.core.BlockPos respawnPos;
        if (spawn != null) {
            respawnPos = new net.minecraft.core.BlockPos(spawn[0], spawn[1], spawn[2]);
        } else {
            respawnPos = level.getRespawnData().globalPos().pos();
        }

        // Announce the death in chat (so it's not confusing — the companion vanishes and reappears
        // elsewhere). Tells the player the companion's name and where it's respawning.
        final String companionName = dead.getCustomName() != null
            ? dead.getCustomName().getString() : "Companion";
        server.getPlayerList().broadcastSystemMessage(
            net.minecraft.network.chat.Component.literal(
                "[Companion] " + companionName + " was defeated! It's respawning at "
                    + respawnPos.toShortString() + " — walk there to pick up where you left off "
                    + "(its memory is intact)."),
            false);
        // Snap to a safe Y (surface) so it doesn't respawn inside the ground.
        final int safeY = level.getHeight(
            net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
            respawnPos.getX(), respawnPos.getZ());
        final net.minecraft.core.BlockPos safePos = new net.minecraft.core.BlockPos(
            respawnPos.getX(), safeY, respawnPos.getZ());

        // Remove the dead face AND its old brain (a stale brain would linger at the death position).
        final net.minecraft.world.entity.Mob oldBrain = findLinkedBrain(level, uuid);
        if (oldBrain != null) {
            oldBrain.discard();
        }
        dead.discard();
        // Release the old personal chunk ticket (it was centered on the death position); the respawned
        // companion gets a fresh ticket at its new location via PersonalChunkLoader.
        if (state != null) {
            PersonalChunkLoader.release(dead, state);
        }
        STATES.remove(uuid);

        // Respawn a fresh face with the SAME UUID (so memory persists), at the respawn point.
        final Mannequin revived = new Mannequin(net.minecraft.world.entity.EntityTypes.MANNEQUIN, level);
        revived.setUUID(uuid);
        revived.setCustomName(dead.getCustomName());
        revived.setCustomNameVisible(true);
        hideMannequinDescription(revived); // hide the default "NPC" description line
        revived.absSnapTo(safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5, dead.getYRot(), 0.0F);
        revived.setHealth(revived.getMaxHealth());

        // Create a fresh brain and link it.
        final EntityType<CompanionMob> type = COMPANION_MOB_TYPE.get();
        final CompanionMob brain = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
        if (brain != null) {
            brain.absSnapTo(safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5, dead.getYRot(), 0.0F);
            brain.setLinkedMannequinUuid(revived.getUUID());
            level.addFreshEntity(brain);
        }

        if (level.addFreshEntity(revived)) {
            // Restore the runtime state (personality is reloaded from memory; the conversation lives
            // in memory.json keyed by UUID, so it's already intact).
            final CompanionState newState = new CompanionState(uuid);
            final String personality = CompanionMemory.loadPersonality(server, uuid);
            if (personality != null) {
                newState.setPersonality(personality);
            }
            // Reload the conversation history into the new state.
            for (final CompanionMemory.Entry entry : CompanionMemory.loadSession(server, uuid)) {
                final CompanionState.Message msg = new CompanionState.Message(entry.role, entry.content);
                msg.toolCallId = entry.toolCallId.isEmpty() ? null : entry.toolCallId;
                msg.toolName = entry.toolName.isEmpty() ? null : entry.toolName;
                msg.toolCalls = entry.toolCalls;
                newState.append(msg);
            }
            STATES.put(uuid, newState);
            // Save the respawn position immediately, so on world re-entry we know where to
            // force-load his chunk (even if the player quits before the periodic save runs).
            CompanionMemory.savePosition(server, uuid,
                safePos.getX() + 0.5, safePos.getY(), safePos.getZ() + 0.5);
            LOGGER.info("Companion {} respawned at {} with memories intact", uuid, safePos.toShortString());
        }
    }

    /**
     * Spawns a companion using the dual-entity architecture:
     * - CompanionMob (the "brain"): invisible entity that does all pathfinding, movement, and AI
     * - Mannequin (the "face"): visible entity that renders as a player and follows the brain
     *
     * @return the spawned Mannequin (the "face"), or {@code null} if the entities could not be
     *         added to the world (e.g. duplicate UUID or already-removed entity).
     */
    /**
     * Hides the Mannequin's default "NPC" description line (the second line vanilla renders below the
     * nametag). The {@code setHideDescription(boolean)} method is private in the Mannequin class, so we
     * invoke it reflectively. Best-effort: if reflection fails (e.g. mappings change), the description
     * just stays visible — not fatal.
     */
    private static void hideMannequinDescription(final Mannequin mannequin) {
        try {
            final java.lang.reflect.Method m = mannequin.getClass()
                .getDeclaredMethod("setHideDescription", boolean.class);
            m.setAccessible(true);
            m.invoke(mannequin, true);
        } catch (final Exception e) {
            LOGGER.debug("Companion: could not hide the mannequin's NPC description: {}", e.getMessage());
        }
    }

    public static Mannequin spawnCompanion(final Level level, final String name, final Vec3 position,
                                           final float yaw, final String personality) {
        // Create the CompanionMob "brain" entity (invisible, does all the navigation work).
        final EntityType<CompanionMob> type = COMPANION_MOB_TYPE.get();
        final CompanionMob brain = type.create(level, EntitySpawnReason.COMMAND);
        if (brain == null) {
            return null;
        }
        brain.absSnapTo(position.x, position.y, position.z, yaw, 0.0F);
        // The brain is invisible, but an invisible mob still shows a nametag — hide it so no stray
        // label (e.g. "NPC") appears under the Mannequin's name. The Mannequin is the visible face.
        brain.setCustomName(net.minecraft.network.chat.Component.empty());
        brain.setCustomNameVisible(false);
        brain.setSilent(true);

        // Create the Mannequin "face" entity (visible, renders as a player).
        final Mannequin mannequin = new Mannequin(EntityTypes.MANNEQUIN, level);
        mannequin.setCustomName(net.minecraft.network.chat.Component.literal(name));
        mannequin.setCustomNameVisible(true);
        // Vanilla shows a default "NPC" description line below the nametag for Mannequins; hide it so
        // only the companion's name shows (the description setter is private, so use reflection).
        hideMannequinDescription(mannequin);
        mannequin.absSnapTo(position.x, position.y, position.z, yaw, 0.0F);

        // Apply the skin profile (online username skin, or local/default). Online mode resolves the
        // username's real profile from Mojang so the companion wears that player's skin.
        final net.minecraft.world.item.component.ResolvableProfile skinProfile =
            SkinLoader.resolveProfile(level.getServer(), mannequin.getUUID(), name);
        if (skinProfile != null) {
            mannequin.setComponent(net.minecraft.core.component.DataComponents.PROFILE, skinProfile);
        }

        // Link the brain to the face.
        brain.setLinkedMannequinUuid(mannequin.getUUID());

        // Add both entities to the world.
        final boolean brainAdded = level.addFreshEntity(brain);
        final boolean mannequinAdded = level.addFreshEntity(mannequin);
        if (!brainAdded || !mannequinAdded) {
            // Rollback: remove whichever entity was added.
            if (brainAdded) {
                brain.discard();
            }
            if (mannequinAdded) {
                mannequin.discard();
            }
            return null;
        }

        // Register the companion's runtime state (conversation, job, personality).
        final CompanionState state = new CompanionState(mannequin.getUUID());
        state.setPersonality(personality);
        STATES.put(mannequin.getUUID(), state);

        // Persist the personality so it survives restarts.
        if (level.getServer() != null) {
            CompanionMemory.savePersonality(level.getServer(), mannequin.getUUID(), personality);
        }

        // Give it a starter kit (tools, fishing rod, food) so it isn't at ground zero.
        CompanionInventory.giveStarterKit(mannequin);

        LOGGER.info("Spawned companion '{}' (brain {} at {}, face {})",
            name, brain.getUUID(), position, mannequin.getUUID());

        // Tell the client(s) to load the local custom skin for this companion (offline skin mode).
        // Sent to ALL players (not just trackers) so it isn't dropped right after spawn.
        com.example.companion.network.CompanionSpeechPacket.sendLoadSkin(mannequin);

        return mannequin;
    }

    /**
     * Sets a companion's personality (identity guide for the system prompt) and persists it.
     * Returns true if the companion was found and updated.
     */
    public static boolean setPersonality(final UUID uuid, final String personality, final MinecraftServer server) {
        final CompanionState state = STATES.get(uuid);
        if (state == null) {
            return false;
        }
        state.setPersonality(personality);
        // Persist so it survives restarts.
        if (server != null) {
            CompanionMemory.savePersonality(server, uuid, personality);
        }
        return true;
    }
}