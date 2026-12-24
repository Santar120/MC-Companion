package com.example.companion.job;

import com.example.companion.CompanionInventory;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * The crafting job: the companion's path to self-sufficiency. Once set ({@code set_job("craft")}),
 * it checks what tools it's missing or has broken, and crafts replacements from materials in its
 * inventory. If it lacks the materials, it reports what's missing so the LLM can ask the player.
 *
 * <p>Crafting is done directly from the companion's inventory (consume ingredients → produce the
 * tool) rather than through a crafting-table UI — reliable and self-contained. Recipes are hardcoded
 * for the common tools (pickaxe, axe, sword, shovel, hoe, fishing rod), which covers the
 * self-sufficiency goal without the complexity of the full recipe system.</p>
 */
public final class CraftingJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(CraftingJob.class);

    /** A tool recipe: the result tool, and the ingredients (item + count) needed. */
    private record Recipe(Item result, int resultCount, List<Ingredient> ingredients) {}

    /** One ingredient: an item and how many are needed. */
    private record Ingredient(Item item, int count) {}

    /** The tool recipes the companion can craft (material + stick patterns). */
    private static final List<Recipe> RECIPES = List.of(
        // Pickaxes: 3 material + 2 sticks
        new Recipe(Items.WOODEN_PICKAXE, 1, List.of(new Ingredient(Items.OAK_PLANKS, 3), new Ingredient(Items.STICK, 2))),
        new Recipe(Items.STONE_PICKAXE, 1, List.of(new Ingredient(Items.COBBLESTONE, 3), new Ingredient(Items.STICK, 2))),
        new Recipe(Items.IRON_PICKAXE, 1, List.of(new Ingredient(Items.IRON_INGOT, 3), new Ingredient(Items.STICK, 2))),
        new Recipe(Items.DIAMOND_PICKAXE, 1, List.of(new Ingredient(Items.DIAMOND, 3), new Ingredient(Items.STICK, 2))),
        // Axes: 3 material + 2 sticks
        new Recipe(Items.WOODEN_AXE, 1, List.of(new Ingredient(Items.OAK_PLANKS, 3), new Ingredient(Items.STICK, 2))),
        new Recipe(Items.STONE_AXE, 1, List.of(new Ingredient(Items.COBBLESTONE, 3), new Ingredient(Items.STICK, 2))),
        new Recipe(Items.IRON_AXE, 1, List.of(new Ingredient(Items.IRON_INGOT, 3), new Ingredient(Items.STICK, 2))),
        new Recipe(Items.DIAMOND_AXE, 1, List.of(new Ingredient(Items.DIAMOND, 3), new Ingredient(Items.STICK, 2))),
        // Swords: 2 material + 1 stick
        new Recipe(Items.WOODEN_SWORD, 1, List.of(new Ingredient(Items.OAK_PLANKS, 2), new Ingredient(Items.STICK, 1))),
        new Recipe(Items.STONE_SWORD, 1, List.of(new Ingredient(Items.COBBLESTONE, 2), new Ingredient(Items.STICK, 1))),
        new Recipe(Items.IRON_SWORD, 1, List.of(new Ingredient(Items.IRON_INGOT, 2), new Ingredient(Items.STICK, 1))),
        new Recipe(Items.DIAMOND_SWORD, 1, List.of(new Ingredient(Items.DIAMOND, 2), new Ingredient(Items.STICK, 1))),
        // Shovels: 1 material + 2 sticks
        new Recipe(Items.WOODEN_SHOVEL, 1, List.of(new Ingredient(Items.OAK_PLANKS, 1), new Ingredient(Items.STICK, 2))),
        new Recipe(Items.IRON_SHOVEL, 1, List.of(new Ingredient(Items.IRON_INGOT, 1), new Ingredient(Items.STICK, 2))),
        // Hoes: 2 material + 2 sticks
        new Recipe(Items.WOODEN_HOE, 1, List.of(new Ingredient(Items.OAK_PLANKS, 2), new Ingredient(Items.STICK, 2))),
        new Recipe(Items.IRON_HOE, 1, List.of(new Ingredient(Items.IRON_INGOT, 2), new Ingredient(Items.STICK, 2))),
        // Fishing rod: 3 string + 2 sticks
        new Recipe(Items.FISHING_ROD, 1, List.of(new Ingredient(Items.STRING, 3), new Ingredient(Items.STICK, 2)))
    );

    /** The tools the companion should always have (and craft if missing/broken). */
    private static final List<Item> ESSENTIAL_TOOLS = List.of(
        Items.WOODEN_PICKAXE, Items.WOODEN_AXE, Items.WOODEN_SHOVEL, Items.WOODEN_HOE,
        Items.WOODEN_SWORD, Items.FISHING_ROD
    );

    /** The job's current phase. */
    public enum Phase { CHECKING, DONE }

    private Phase phase = Phase.CHECKING;
    /** Tools crafted this session. */
    private int crafted = 0;
    /** What's missing (for the LLM to report to the player). */
    private final List<String> missing = new ArrayList<>();

    /**
     * Starts the job: checks tools and crafts what it can.
     */
    public String start(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                        final net.minecraft.server.MinecraftServer server) {
        phase = Phase.CHECKING;
        crafted = 0;
        missing.clear();
        return doCraft(face);
    }

    /**
     * Advances the job by one server tick. Crafting is a one-shot check, so it completes immediately.
     */
    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        if (phase == Phase.CHECKING) {
            doCraft(face);
        }
        return status();
    }

    /** Checks essential tools and crafts replacements from inventory materials. */
    private String doCraft(final Mannequin face) {
        crafted = 0;
        missing.clear();

        for (final Item tool : ESSENTIAL_TOOLS) {
            // Does the companion already have this tool (and is it not broken)?
            if (hasUsableTool(face, tool)) {
                continue;
            }
            // Find a recipe for this tool and try to craft it.
            final Recipe recipe = findRecipe(tool);
            if (recipe == null) {
                continue;
            }
            if (hasIngredients(face, recipe)) {
                consumeIngredients(face, recipe);
                CompanionInventory.addItem(face, new ItemStack(recipe.result(), recipe.resultCount()));
                crafted++;
                LOGGER.info("Crafting job: crafted {} from inventory", recipe.result().toString());
            } else {
                missing.add(describeMissing(face, recipe));
            }
        }

        phase = Phase.DONE;
        if (crafted > 0) {
            return "Crafted " + crafted + " tool(s) from my materials."
                + (missing.isEmpty() ? "" : " Still missing: " + String.join(", ", missing) + ".");
        }
        if (!missing.isEmpty()) {
            return "I don't have the materials to craft my tools. I'm missing: "
                + String.join(", ", missing) + ". Could you get me some?";
        }
        return "I have all my tools — nothing to craft.";
    }

    /** Whether the companion has a usable (non-broken) instance of the tool. */
    private boolean hasUsableTool(final Mannequin face, final Item tool) {
        for (int slot = 0; slot < CompanionInventory.SIZE; slot++) {
            final ItemStack stack = CompanionInventory.getItem(face, slot);
            if (!stack.isEmpty() && stack.is(tool) && !stack.isDamaged()) {
                return true;
            }
        }
        return false;
    }

    /** Finds the recipe for the given tool result, or null. */
    private Recipe findRecipe(final Item tool) {
        for (final Recipe recipe : RECIPES) {
            if (recipe.result() == tool) {
                return recipe;
            }
        }
        return null;
    }

    /** Whether the companion's inventory has all the ingredients for the recipe. */
    private boolean hasIngredients(final Mannequin face, final Recipe recipe) {
        for (final Ingredient ing : recipe.ingredients()) {
            if (CompanionInventory.countItem(face, ing.item()) < ing.count()) {
                return false;
            }
        }
        return true;
    }

    /** Consumes the ingredients for the recipe from the inventory. */
    private void consumeIngredients(final Mannequin face, final Recipe recipe) {
        for (final Ingredient ing : recipe.ingredients()) {
            CompanionInventory.removeItem(face, ing.item(), ing.count());
        }
    }

    /** Describes what's missing for the recipe (e.g. "3 iron ingots (have 1)"). */
    private String describeMissing(final Mannequin face, final Recipe recipe) {
        final StringBuilder sb = new StringBuilder();
        for (final Ingredient ing : recipe.ingredients()) {
            final int have = CompanionInventory.countItem(face, ing.item());
            if (have < ing.count()) {
                if (sb.length() > 0) {
                    sb.append("; ");
                }
                sb.append(ing.count() - have).append("x ").append(ingredientName(ing.item()))
                    .append(" (have ").append(have).append(")");
            }
        }
        return sb.toString();
    }

    /** A human-readable name for an ingredient item. */
    private String ingredientName(final Item item) {
        final String path = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).getPath();
        // Turn "oak_planks" into "Oak Planks", "iron_ingot" into "Iron Ingot".
        final String[] words = path.split("_");
        final StringBuilder sb = new StringBuilder();
        for (final String word : words) {
            if (sb.length() > 0) {
                sb.append(" ");
            }
            sb.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return sb.toString();
    }

    /** A short human-readable status for {@code view_job}. */
    public String status() {
        return phase == Phase.DONE
            ? (crafted > 0 ? "done (" + crafted + " crafted)" : "done (nothing to craft)")
            : "checking tools";
    }

    public boolean isDone() {
        return phase == Phase.DONE;
    }
}