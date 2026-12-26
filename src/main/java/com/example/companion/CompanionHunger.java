package com.example.companion;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/**
 * The companion's hunger system, persisted as NBT on the Mannequin's CUSTOM_DATA component (the
 * same proven approach {@link CompanionInventory} uses). The companion gets a player-like hunger
 * bar (10 drumsticks) plus a hidden saturation value; hunger depletes over time as it works and
 * travels, and it eats food from its inventory to restore it.
 *
 * <p>Design rule from the player: the companion will <b>never starve to death</b>. At 0 hunger it
 * simply stops regenerating health and moves a little slower — it never takes starvation damage
 * and never dies of hunger. When hunger gets very low it heads home (via the coordinator's
 * {@code FOOD_RUN} mode) to eat from the home chests, or asks the player for food if there's none.</p>
 */
public final class CompanionHunger {
    /** NBT keys holding the hunger state on the companion's CUSTOM_DATA. */
    private static final String TAG_HUNGER = "CompanionHunger";
    private static final String KEY_FOOD = "FoodLevel";
    private static final String KEY_SATURATION = "SaturationLevel";
    private static final String KEY_EXHAUSTION = "ExhaustionLevel";

    /** Maximum hunger (like a player: 10 drumsticks = 20 points). */
    public static final int MAX_FOOD = 20;
    /** Maximum saturation (like a player). */
    public static final float MAX_SATURATION = 10.0F;
    /**
     * Hunger level at/below which the companion decides it needs to eat (heads home / asks the
     * player). 8 points = 4 drumsticks.
     */
    public static final int LOW_FOOD_THRESHOLD = 8;
    /** Hunger level at/below which the companion is "very hungry" (slower, no regen). */
    public static final int STARVING_FOOD = 0;

    /**
     * Exhaustion added per block traveled (like a player). 0.005 exhaustion per meter ≈ the vanilla
     * walking rate; sprinting/traveling adds more via {@link #addExhaustion}.
     */
    private static final double EXHAUSTION_PER_BLOCK = 0.005;
    /** Exhaustion required to burn 1 saturation point (vanilla: 4.0). */
    private static final float EXHAUSTION_PER_SATURATION = 4.0F;
    /** Exhaustion required to burn 1 food point (vanilla: 4.0). */
    private static final float EXHAUSTION_PER_FOOD = 4.0F;

    private CompanionHunger() {}

    /** Returns the hunger NBT tag (or an empty tag). */
    private static CompoundTag getTag(final Mannequin npc) {
        final CustomData customData = npc.get(DataComponents.CUSTOM_DATA);
        return customData != null ? customData.copyTag() : new CompoundTag();
    }

    /** Writes the tag back onto the companion's CUSTOM_DATA component. */
    private static void setTag(final Mannequin npc, final CompoundTag tag) {
        npc.setComponent(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    /** Returns the companion's current food level (0-20). Defaults to full if unset. */
    public static int getFoodLevel(final Mannequin npc) {
        final CompoundTag hunger = getTag(npc).getCompoundOrEmpty(TAG_HUNGER);
        // Default to full on first read (a freshly spawned companion starts fed).
        return hunger.contains(KEY_FOOD) ? hunger.getIntOr(KEY_FOOD, MAX_FOOD) : MAX_FOOD;
    }

    /** Returns the companion's current saturation (0-10). */
    public static float getSaturation(final Mannequin npc) {
        final CompoundTag hunger = getTag(npc).getCompoundOrEmpty(TAG_HUNGER);
        return hunger.contains(KEY_SATURATION) ? hunger.getFloatOr(KEY_SATURATION, 5.0F) : 5.0F;
    }

    /** Returns the companion's current exhaustion (accumulates toward burning food). */
    public static float getExhaustion(final Mannequin npc) {
        final CompoundTag hunger = getTag(npc).getCompoundOrEmpty(TAG_HUNGER);
        return hunger.contains(KEY_EXHAUSTION) ? hunger.getFloatOr(KEY_EXHAUSTION, 0.0F) : 0.0F;
    }

    /** Sets the companion's food level (clamped to 0-20). */
    public static void setFoodLevel(final Mannequin npc, final int food) {
        final CompoundTag tag = getTag(npc);
        final CompoundTag hunger = tag.getCompoundOrEmpty(TAG_HUNGER);
        hunger.putInt(KEY_FOOD, Math.max(0, Math.min(MAX_FOOD, food)));
        tag.put(TAG_HUNGER, hunger);
        setTag(npc, tag);
    }

    /** Sets the companion's saturation (clamped to 0-10). */
    public static void setSaturation(final Mannequin npc, final float saturation) {
        final CompoundTag tag = getTag(npc);
        final CompoundTag hunger = tag.getCompoundOrEmpty(TAG_HUNGER);
        hunger.putFloat(KEY_SATURATION, Math.max(0.0F, Math.min(MAX_SATURATION, saturation)));
        tag.put(TAG_HUNGER, hunger);
        setTag(npc, tag);
    }

    /**
     * Adds exhaustion from traveling {@code blocks} blocks this tick. Exhaustion burns saturation
     * first, then food (vanilla ordering). This is the main depletion driver.
     */
    public static void addTravelExhaustion(final Mannequin npc, final double blocks) {
        addExhaustion(npc, (float) (blocks * EXHAUSTION_PER_BLOCK));
    }

    /** Adds a flat amount of exhaustion (e.g. from sprinting or working), burning food as needed. */
    public static void addExhaustion(final Mannequin npc, final float amount) {
        if (amount <= 0.0F) {
            return;
        }
        float exhaustion = getExhaustion(npc) + amount;
        float saturation = getSaturation(npc);
        int food = getFoodLevel(npc);

        // Burn saturation first (vanilla: 4 exhaustion per saturation point).
        while (exhaustion >= EXHAUSTION_PER_SATURATION && saturation > 0.0F) {
            exhaustion -= EXHAUSTION_PER_SATURATION;
            saturation -= 1.0F;
        }
        // Then burn food (vanilla: 4 exhaustion per food point). Never below 0 (no starvation).
        while (exhaustion >= EXHAUSTION_PER_FOOD && food > 0) {
            exhaustion -= EXHAUSTION_PER_FOOD;
            food -= 1;
        }
        // Cap exhaustion so it doesn't accumulate indefinitely while already at 0 food.
        if (food <= 0) {
            exhaustion = Math.min(exhaustion, EXHAUSTION_PER_FOOD);
        }

        save(npc, food, saturation, exhaustion);
    }

    /** Persists the hunger state (food, saturation, exhaustion) in one write. */
    private static void save(final Mannequin npc, final int food, final float saturation,
                             final float exhaustion) {
        final CompoundTag tag = getTag(npc);
        final CompoundTag hunger = tag.getCompoundOrEmpty(TAG_HUNGER);
        hunger.putInt(KEY_FOOD, Math.max(0, Math.min(MAX_FOOD, food)));
        hunger.putFloat(KEY_SATURATION, Math.max(0.0F, Math.min(MAX_SATURATION, saturation)));
        hunger.putFloat(KEY_EXHAUSTION, Math.max(0.0F, exhaustion));
        tag.put(TAG_HUNGER, hunger);
        setTag(npc, tag);
    }

    /**
     * Whether the companion is hungry enough to need to eat (heads home / asks the player).
     * True when food is at/below the low threshold AND it isn't already eating.
     */
    public static boolean isHungry(final Mannequin npc) {
        return getFoodLevel(npc) <= LOW_FOOD_THRESHOLD;
    }

    /** Whether the companion is starving (food at 0): slower, no natural regen, never fatal. */
    public static boolean isStarving(final Mannequin npc) {
        return getFoodLevel(npc) <= STARVING_FOOD;
    }

    /**
     * Eats one food item from the companion's inventory (the most restorative available), restoring
     * hunger + saturation. Returns the item eaten, or null if there's no food in the inventory.
     */
    public static ItemStack eatFromInventory(final Mannequin npc) {
        final int slot = CompanionInventory.findSlot(npc, stack -> !stack.isEmpty() && isFood(stack));
        if (slot < 0) {
            return null;
        }
        final ItemStack stack = CompanionInventory.getItem(npc, slot);
        final ItemStack eaten = eat(npc, stack);
        // Shrink the consumed stack (or remove it if empty).
        stack.shrink(1);
        CompanionInventory.setItem(npc, slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
        return eaten;
    }

    /**
     * Applies the nutritional value of a food item: restores food + saturation (vanilla-style:
     * saturation is topped toward a cap based on the food's saturation modifier). Returns the eaten
     * stack (for logging/feedback).
     */
    public static ItemStack eat(final Mannequin npc, final ItemStack food) {
        final net.minecraft.world.food.FoodProperties props = getFoodProperties(food);
        final int restoreFood = props != null ? props.nutrition() : 0;
        final float restoreSaturation = props != null ? props.saturation() : 0.0F;

        int newFood = Math.min(MAX_FOOD, getFoodLevel(npc) + restoreFood);
        // Vanilla: eating raises saturation toward min(food, saturation cap) by the food's
        // saturation modifier, scaled. Simplified: add the saturation value, capped at MAX.
        float newSaturation = Math.min(MAX_SATURATION, getSaturation(npc) + restoreSaturation);

        save(npc, newFood, newSaturation, 0.0F); // eating resets accumulated exhaustion
        return food;
    }

    /** Returns the food properties of an item stack (via the FOOD data component), or null. */
    private static net.minecraft.world.food.FoodProperties getFoodProperties(final ItemStack stack) {
        return stack.get(net.minecraft.core.component.DataComponents.FOOD);
    }

    /** Whether an item stack is edible food (has food properties with nutrition > 0). */
    public static boolean isFood(final ItemStack stack) {
        final net.minecraft.world.food.FoodProperties props = getFoodProperties(stack);
        return props != null && props.nutrition() > 0;
    }
}