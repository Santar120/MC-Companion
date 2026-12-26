package com.example.companion;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The per-tick hunger system: depletes the companion's hunger as it travels/works, eats food from
 * its inventory when hungry, applies a slowness penalty when starving (never fatal), and triggers
 * the coordinator's FOOD_RUN when hunger gets very low and there's no food in the inventory.
 *
 * <p>Runs once per server tick per companion, from {@link CompanionManager}'s tick loop. Travel
 * distance is measured by comparing the companion's brain position to the last tick's position
 * (stored in {@link CompanionState#lastHungerPos}).</p>
 */
public final class HungerSystem {
    private static final Logger LOGGER = LoggerFactory.getLogger(HungerSystem.class);

    /**
     * Extra exhaustion added per tick while the companion is actively working a job (mining,
     * farming, etc.) — working burns more than standing around. Tuned (with the vanilla travel
     * rate) so a full working day (~20-30 min of activity) drains a player-like hunger bar.
     */
    private static final float WORK_EXHAUSTION_PER_TICK = 0.004F;
    /** Extra exhaustion per tick while sprinting (running burns more than walking). */
    private static final float SPRINT_EXHAUSTION_PER_TICK = 0.008F;
    /** Slowness amplifier applied while starving (0 = level I). */
    private static final int STARVING_SLOWNESS_AMPLIFIER = 0;
    /** Duration (ticks) of the slowness effect while starving (~30s, re-applied every tick). */
    private static final int STARVING_SLOWNESS_DURATION = 600;
    /** Travel distance above which a position change is treated as a teleport (ignored). */
    private static final double TELEPORT_DISTANCE = 64.0;
    /**
     * Range (blocks) within which dropped food is absorbed into the companion's inventory. The
     * player just drops food at the companion's feet (or nearby) and it goes straight into its
     * inventory — the way to feed it when it asks for food.
     */
    private static final double FOOD_PICKUP_RANGE = 3.0;

    private HungerSystem() {}

    /**
     * Runs one hunger tick for the given companion. The face (Mannequin) holds the hunger state;
     * the brain (Mob) does the moving and receives the slowness effect.
     */
    public static void tick(final MinecraftServer server, final Mannequin face,
                            final CompanionState state, final Mob brain) {
        absorbNearbyFood(face);
        depleteFromActivity(face, state, brain);
        eatWhenHungry(face, state);
        applyStarvingPenalty(face, brain);
        maybeStartFoodRun(face, state);
    }

    /**
     * Absorbs dropped food items near the companion into its inventory (the player feeds it by
     * dropping food at its feet). Removes the item entities that were fully absorbed.
     */
    private static void absorbNearbyFood(final Mannequin face) {
        final net.minecraft.world.level.Level level = face.level();
        if (level.isClientSide()) {
            return;
        }
        final net.minecraft.world.phys.AABB area = face.getBoundingBox().inflate(
            FOOD_PICKUP_RANGE, FOOD_PICKUP_RANGE, FOOD_PICKUP_RANGE);
        for (final net.minecraft.world.entity.Entity entity : level.getEntities(face, area,
                e -> e instanceof net.minecraft.world.entity.item.ItemEntity)) {
            final net.minecraft.world.entity.item.ItemEntity itemEntity =
                (net.minecraft.world.entity.item.ItemEntity) entity;
            final ItemStack dropped = itemEntity.getItem();
            if (dropped.isEmpty() || !CompanionHunger.isFood(dropped)) {
                continue;
            }
            // Try to absorb the whole stack; keep whatever doesn't fit on the ground.
            final ItemStack copy = dropped.copy();
            final int leftover = CompanionInventory.addItem(face, copy);
            if (leftover <= 0) {
                // Fully absorbed — remove the item entity.
                itemEntity.remove(net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            } else {
                // Partially absorbed — shrink the dropped stack to the leftover.
                dropped.shrink(dropped.getCount() - leftover);
                itemEntity.setItem(dropped);
            }
            LOGGER.debug("Companion absorbed food ({} left on ground)", leftover);
        }
    }

    /** Depletes hunger based on distance traveled + working/sprinting this tick. */
    private static void depleteFromActivity(final Mannequin face, final CompanionState state,
                                            final Mob brain) {
        final Vec3 now = brain != null ? brain.position() : face.position();
        final Vec3 last = state.lastHungerPos;
        double distance = 0.0;
        if (last != null) {
            distance = last.distanceTo(now);
            // Ignore teleport-scale jumps (world load, chunk repositioning) — they aren't travel.
            if (distance > TELEPORT_DISTANCE) {
                distance = 0.0;
            }
        }
        state.lastHungerPos = now;

        if (distance > 0.0) {
            CompanionHunger.addTravelExhaustion(face, distance);
        }

        // Working a job burns extra; sprinting burns extra.
        float extra = 0.0F;
        if (isWorking(state)) {
            extra += WORK_EXHAUSTION_PER_TICK;
        }
        if (brain != null && brain.isSprinting()) {
            extra += SPRINT_EXHAUSTION_PER_TICK;
        }
        if (extra > 0.0F) {
            CompanionHunger.addExhaustion(face, extra);
        }
    }

    /** Eats one food item from the inventory when hungry (restores hunger). */
    private static void eatWhenHungry(final Mannequin face, final CompanionState state) {
        // Once fed, clear the "asked the player" flag so a future hunger episode can ask again.
        if (!CompanionHunger.isHungry(face)) {
            state.foodAsked = false;
            // If it was mid food-run but now has food (e.g. the player dropped some), cancel the run.
            if (state.getCoordinatorMode() == AutoCoordinatorMode.FOOD_RUN) {
                state.setCoordinatorMode(AutoCoordinatorMode.IDLE);
            }
            return;
        }
        // Don't eat while mid food-run/eat (those handle eating at home / asking the player) — unless
        // it has food in its inventory (e.g. absorbed from the player), in which case just eat it.
        final AutoCoordinatorMode mode = state.getCoordinatorMode();
        final boolean hasFood = CompanionInventory.findSlot(face,
                stack -> !stack.isEmpty() && CompanionHunger.isFood(stack)) >= 0;
        if ((mode == AutoCoordinatorMode.FOOD_RUN || mode == AutoCoordinatorMode.EATING) && !hasFood) {
            return;
        }
        final ItemStack eaten = CompanionHunger.eatFromInventory(face);
        if (eaten != null) {
            LOGGER.debug("Companion ate {} (food now {})", eaten.getItem(),
                CompanionHunger.getFoodLevel(face));
        }
    }

    /**
     * Applies a slowness effect to the brain while starving (0 food). Never deals damage — the
     * companion simply moves slower and never dies of hunger.
     */
    private static void applyStarvingPenalty(final Mannequin face, final Mob brain) {
        if (brain == null || !CompanionHunger.isStarving(face)) {
            return;
        }
        brain.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,
            STARVING_SLOWNESS_DURATION, STARVING_SLOWNESS_AMPLIFIER, false, false));
    }

    /**
     * Triggers a FOOD_RUN when hunger is very low and the companion has no food in its inventory
     * (if it has food, the auto-eat above already handles it). The coordinator then heads home to
     * eat from the home chests, or asks the player if there's no food there either.
     */
    private static void maybeStartFoodRun(final Mannequin face, final CompanionState state) {
        if (!CompanionHunger.isHungry(face)) {
            return;
        }
        final AutoCoordinatorMode mode = state.getCoordinatorMode();
        // Only start a food run when the coordinator is idle (not already managing another task like
        // heading home to dump, or already handling food). This avoids thrashing between tasks.
        if (mode != AutoCoordinatorMode.IDLE) {
            return;
        }
        // If it has food in its inventory, the auto-eat handles it — no food-run needed.
        final boolean hasFood = CompanionInventory.findSlot(face,
                stack -> !stack.isEmpty() && CompanionHunger.isFood(stack)) >= 0;
        if (hasFood) {
            return;
        }
        state.setCoordinatorMode(AutoCoordinatorMode.FOOD_RUN);
        LOGGER.info("Companion is hungry with no food — starting food run");
    }

    /** Whether the companion is actively working a job (burns extra hunger). */
    private static boolean isWorking(final CompanionState state) {
        return state.getQuarryingJob() != null || state.getFarmingJob() != null
            || state.getSmeltingJob() != null || state.getAnimalJob() != null
            || state.getFishingJob() != null || state.getOrganizingJob() != null
            || state.getCraftingJob() != null || state.getVillageJob() != null;
    }
}