package com.example.companion;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Central manager for the companion: entity registration, attribute suppliers, spawning, and the
 * server-tick hook where future job orchestration will live.
 */
public final class CompanionManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionManager.class);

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

        // Server-tick hook: the home for future job orchestration (step 2). For now, a no-op
        // placeholder so the wiring exists.
        TickEvent.ServerTickEvent.Pre.BUS.addListener(CompanionManager::onServerTick);

        LOGGER.info("Companion manager registered");
    }

    private static void onServerTick(final TickEvent.ServerTickEvent.Pre event) {
        // Step 2 (foundation) will add the job orchestrator and LLM agent turn loop here.
    }

    /**
     * Spawns a companion using the dual-entity architecture:
     * - CompanionMob (the "brain"): invisible entity that does all pathfinding, movement, and AI
     * - Mannequin (the "face"): visible entity that renders as a player and follows the brain
     *
     * @return the spawned Mannequin (the "face"), or {@code null} if the entities could not be
     *         added to the world (e.g. duplicate UUID or already-removed entity).
     */
    public static Mannequin spawnCompanion(final Level level, final String name, final Vec3 position, final float yaw) {
        // Create the CompanionMob "brain" entity (invisible, does all the navigation work).
        final EntityType<CompanionMob> type = COMPANION_MOB_TYPE.get();
        final CompanionMob brain = type.create(level, EntitySpawnReason.COMMAND);
        if (brain == null) {
            return null;
        }
        brain.absSnapTo(position.x, position.y, position.z, yaw, 0.0F);

        // Create the Mannequin "face" entity (visible, renders as a player).
        final Mannequin mannequin = new Mannequin(EntityTypes.MANNEQUIN, level);
        mannequin.setCustomName(net.minecraft.network.chat.Component.literal(name));
        mannequin.setCustomNameVisible(true);
        mannequin.absSnapTo(position.x, position.y, position.z, yaw, 0.0F);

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

        LOGGER.info("Spawned companion '{}' (brain {} at {}, face {})",
            name, brain.getUUID(), position, mannequin.getUUID());
        return mannequin;
    }
}