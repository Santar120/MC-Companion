package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The animal-farming job: an atomized, autonomous process that runs at a designated animal pen.
 * Once set ({@code set_job("animal")}), it runs on its own each server tick:
 *
 * <ol>
 *   <li><b>Go</b> — pathfind the companion's brain to the designated animal area.</li>
 *   <li><b>Breed</b> — feed breeding food to nearby animals (sets them in love) so they breed.</li>
 *   <li><b>Collect</b> — pick up products (wool, eggs) that animals drop as item entities.</li>
 * </ol>
 *
 * <p>Breeding needs food in the companion's inventory (wheat/carrot for cows/sheep, seeds for
 * chickens). The LLM never controls the animal tending — it just sets the job and observes.</p>
 */
public final class AnimalFarmingJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(AnimalFarmingJob.class);

    /** How close (blocks) the companion must be to the animal area to start. */
    private static final double WORK_REACH = 6.0;
    /** Range (blocks) to scan for animals and dropped products around the companion. */
    private static final double WORK_RANGE = 8.0;
    /** Ticks between work passes. */
    private static final int WORK_INTERVAL_TICKS = 40;

    /** The job's current phase. */
    public enum Phase { TRAVELING, WORKING, DONE }

    private Phase phase = Phase.TRAVELING;
    private int ticksInPhase = 0;
    private BlockPos animalCenter;
    /** Products collected this session. */
    private int collected = 0;

    /**
     * Starts the job: resolves the designated animal area (reuses a designated FARM area).
     */
    public String start(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                        final net.minecraft.server.MinecraftServer server) {
        final DesignatedArea.Area area = areas.find(DesignatedArea.Type.FARM);
        if (area == null) {
            phase = Phase.DONE;
            return "There's no designated animal pen area yet. Ask the player to mark the pen first.";
        }
        animalCenter = area.center();
        phase = Phase.TRAVELING;
        ticksInPhase = 0;
        LOGGER.info("Animal job: pen at {}", animalCenter.toShortString());
        return "Heading to the animal pen.";
    }

    /**
     * Advances the job by one server tick.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        ticksInPhase++;
        switch (phase) {
            case TRAVELING -> travel(level, brain, face);
            case WORKING -> work(level, face);
            case DONE -> { /* nothing */ }
        }
        return status();
    }

    /** Phase 1: pathfind to the animal area; switch to working when close. */
    private void travel(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (animalCenter == null) {
            phase = Phase.DONE;
            return;
        }
        final Vec3 target = Vec3.atCenterOf(animalCenter);
        if (brain.position().distanceToSqr(target) <= WORK_REACH * WORK_REACH) {
            phase = Phase.WORKING;
            ticksInPhase = 0;
            return;
        }
        if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
            brain.getNavigation().moveTo(target.x, target.y, target.z, 1.0);
        }
    }

    /** Phase 2: breed animals and collect dropped products. */
    private void work(final ServerLevel level, final Mannequin face) {
        if (ticksInPhase < WORK_INTERVAL_TICKS) {
            return;
        }
        ticksInPhase = 0;

        final net.minecraft.world.phys.AABB area = face.getBoundingBox().inflate(WORK_RANGE, WORK_RANGE, WORK_RANGE);

        // Breed nearby animals that aren't already in love.
        for (final Animal animal : level.getEntitiesOfClass(Animal.class, area,
                e -> e.isAlive() && !e.isDeadOrDying() && !e.isInLove())) {
            feedToBreed(level, face, animal);
        }

        // Collect dropped products (wool, eggs, etc.) lying on the ground nearby.
        for (final ItemEntity dropped : level.getEntitiesOfClass(ItemEntity.class, area,
                e -> e.isAlive() && !e.isRemoved())) {
            final ItemStack stack = dropped.getItem();
            if (isProduct(stack)) {
                collected++;
                dropped.discard();
                LOGGER.debug("Animal job: collected {}", stack.getDisplayName().getString());
            }
        }
    }

    /** Feeds breeding food to an animal so it breeds (if the companion has food). */
    private void feedToBreed(final ServerLevel level, final Mannequin face, final Animal animal) {
        final ItemStack food = findBreedingFood(face);
        if (food.isEmpty()) {
            return;
        }
        animal.setInLove(null);
        food.shrink(1);
        final int slot = CompanionInventory.findSlot(face, stack -> stack.is(food.getItem()));
        if (slot >= 0) {
            CompanionInventory.setItem(face, slot, food.isEmpty() ? ItemStack.EMPTY : food);
        }
        LOGGER.debug("Animal job: fed an animal to breed");
    }

    /** Finds breeding food (wheat/carrot/seeds/beetroot) in the inventory, or EMPTY. */
    private ItemStack findBreedingFood(final Mannequin face) {
        for (final net.minecraft.world.item.Item food : new net.minecraft.world.item.Item[]{
                Items.WHEAT, Items.CARROT, Items.POTATO, Items.BEETROOT, Items.WHEAT_SEEDS,
                Items.BEETROOT_SEEDS, Items.PUMPKIN_SEEDS, Items.MELON_SEEDS}) {
            final int slot = CompanionInventory.findSlot(face, stack -> stack.is(food));
            if (slot >= 0) {
                return CompanionInventory.getItem(face, slot);
            }
        }
        return ItemStack.EMPTY;
    }

    /** Whether the dropped item is an animal product worth collecting. */
    private boolean isProduct(final ItemStack stack) {
        final net.minecraft.world.item.Item item = stack.getItem();
        if (item == Items.EGG || item == Items.WHEAT || item == Items.MUTTON) {
            return true;
        }
        // Wool comes in many colors (Items.WOOL is a ColorCollection), so check by registry name.
        final String name = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).getPath();
        return name != null && name.contains("wool");
    }

    /** A short human-readable status for {@code view_job}. */
    public String status() {
        return switch (phase) {
            case TRAVELING -> "heading to the animal pen";
            case WORKING -> "tending animals" + (collected > 0 ? " (" + collected + " collected)" : "");
            case DONE -> collected > 0 ? "done (" + collected + " collected)" : "done";
        };
    }

    public boolean isDone() {
        return phase == Phase.DONE;
    }
}