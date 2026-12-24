package com.example.companion.job;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import java.util.List;
import java.util.Set;

/**
 * Maps sign labels to item categories for chest sorting, with flexible keyword matching (the
 * human writing the sign isn't perfect, so "ores", "ore", and "raw ores" all map to the ores
 * category). Each category is a set of items that belong in a chest labeled with its keywords.
 *
 * <p>This powers the organize job: a sign next to a chest says what goes in it ("ores", "smelted
 * items", "coal"), and the companion sorts items into the matching chest.</p>
 */
public final class ChestSorter {

    private ChestSorter() {}

    /** A sorting category: the keywords that match it, and the items that belong in it. */
    public record Category(List<String> keywords, Set<Item> items) {

        /** Whether an item belongs to this category. */
        public boolean matches(final Item item) {
            return items.contains(item);
        }
    }

    // ---- The categories (keywords a sign might use → the items that belong) ----

    /** Raw ores and ore blocks: anything mined as an ore. */
    private static final Category ORES = new Category(
        List.of("ore", "ores", "raw ore", "raw ores"),
        Set.of(Items.RAW_IRON, Items.RAW_GOLD, Items.RAW_COPPER, Items.IRON_ORE, Items.GOLD_ORE,
            Items.COPPER_ORE, Items.DIAMOND_ORE, Items.EMERALD_ORE, Items.LAPIS_ORE,
            Items.REDSTONE_ORE, Items.COAL_ORE, Items.DEEPSLATE_DIAMOND_ORE,
            Items.DEEPSLATE_IRON_ORE, Items.DEEPSLATE_GOLD_ORE, Items.DEEPSLATE_COPPER_ORE,
            Items.DEEPSLATE_EMERALD_ORE, Items.DEEPSLATE_LAPIS_ORE, Items.DEEPSLATE_REDSTONE_ORE,
            Items.DEEPSLATE_COAL_ORE));

    /** Smelted ingots and metal products: "smelted items", "ingots", "metals". */
    private static final Category SMELTED = new Category(
        List.of("smelted", "smelt", "ingot", "ingots", "metal", "metals", "iron", "gold", "copper"),
        Set.of(Items.IRON_INGOT, Items.GOLD_INGOT, Items.COPPER_INGOT, Items.NETHERITE_INGOT));

    /** Coal specifically: "coal", "fuel". */
    private static final Category COAL = new Category(
        List.of("coal", "fuel", "charcoal"),
        Set.of(Items.COAL, Items.CHARCOAL, Items.COAL_BLOCK));

    /** Gems: "gems", "diamonds", "diamond", "emerald", "lapis", "redstone". */
    private static final Category GEMS = new Category(
        List.of("gem", "gems", "diamond", "diamonds", "emerald", "emeralds", "lapis", "redstone"),
        Set.of(Items.DIAMOND, Items.EMERALD, Items.LAPIS_LAZULI, Items.REDSTONE));

    /** Food: "food", "foods", "eat", "edible". */
    private static final Category FOOD = new Category(
        List.of("food", "foods", "eat", "edible", "bread", "meat"),
        Set.of(Items.BREAD, Items.COOKED_BEEF, Items.COOKED_PORKCHOP, Items.COOKED_CHICKEN,
            Items.COOKED_MUTTON, Items.COOKED_COD, Items.COOKED_SALMON, Items.COOKED_RABBIT,
            Items.APPLE, Items.CARROT, Items.POTATO, Items.BAKED_POTATO, Items.BEETROOT,
            Items.BEETROOT_SOUP, Items.MUSHROOM_STEW, Items.PUMPKIN_PIE, Items.GOLDEN_CARROT,
            Items.COD, Items.SALMON, Items.TROPICAL_FISH, Items.PUFFERFISH));

    /** Wood/logs: "wood", "logs", "planks", "wooden". */
    private static final Category WOOD = new Category(
        List.of("wood", "logs", "log", "planks", "wooden"),
        Set.of(Items.OAK_LOG, Items.SPRUCE_LOG, Items.BIRCH_LOG, Items.JUNGLE_LOG,
            Items.ACACIA_LOG, Items.DARK_OAK_LOG, Items.MANGROVE_LOG, Items.CHERRY_LOG,
            Items.OAK_PLANKS, Items.SPRUCE_PLANKS, Items.BIRCH_PLANKS, Items.JUNGLE_PLANKS,
            Items.ACACIA_PLANKS, Items.DARK_OAK_PLANKS, Items.MANGROVE_PLANKS, Items.CHERRY_PLANKS,
            Items.STICK));

    /** Stone/cobble: "stone", "cobble", "cobblestone", "rock". */
    private static final Category STONE = new Category(
        List.of("stone", "cobble", "cobblestone", "rock", "cobbled"),
        Set.of(Items.COBBLESTONE, Items.STONE, Items.DEEPSLATE, Items.COBBLED_DEEPSLATE,
            Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.TUFF));

    /** All categories, in priority order (first match wins). */
    private static final List<Category> CATEGORIES = List.of(ORES, SMELTED, COAL, GEMS, FOOD, WOOD, STONE);

    /**
     * Finds the category whose keywords match the given sign label, or null if none match.
     * Matching is flexible: the label is lowercased and checked for each keyword (so "Ores!",
     * "raw ores", and "ORE" all match the ores category).
     */
    public static Category matchLabel(final String label) {
        if (label == null || label.isBlank()) {
            return null;
        }
        final String lower = label.toLowerCase().trim();
        for (final Category category : CATEGORIES) {
            for (final String keyword : category.keywords()) {
                if (lower.contains(keyword)) {
                    return category;
                }
            }
        }
        return null;
    }

    /** Whether the given item belongs in a chest labeled with the given sign text. */
    public static boolean belongs(final String label, final Item item) {
        final Category category = matchLabel(label);
        return category != null && category.matches(item);
    }
}