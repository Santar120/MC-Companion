package com.example.companion.job;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import java.util.List;

/**
 * A quarry target: a resource the companion is mining for, with its valid Y-level range (the
 * "generalized advice" from Minecraft's ore distribution). The companion uses these ranges to pick
 * which depth/wall to mine — e.g. "looking for iron" → mine the Y-range where iron spawns
 * (Y=-16 to Y=64), "diamonds" → the deep levels (Y=-64 to Y=16).
 *
 * <p>These ranges are generalized advice based on real MC ore distribution; the companion picks the
 * wall/depth closest to the pit that hasn't been mined and falls within the target's range.</p>
 */
public final class QuarryTarget {

    /** A target: a name, the item it's after, and the valid Y-range (min to max). */
    public record Target(String name, Item item, int minY, int maxY) {

        /** Whether a given Y level is valid for this target. */
        public boolean isValidY(final int y) {
            return y >= minY && y <= maxY;
        }
    }

    // ---- The targets (generalized Y-range advice from MC ore distribution) ----

    /** Iron: spawns from Y=-16 up to Y=64 (most common around Y=16). */
    public static final Target IRON = new Target("iron", Items.RAW_IRON, -16, 64);
    /** Gold: deep, Y=-64 to Y=32 (most around Y=-16). */
    public static final Target GOLD = new Target("gold", Items.RAW_GOLD, -64, 32);
    /** Copper: Y=-16 to Y=64 (common around Y=0). */
    public static final Target COPPER = new Target("copper", Items.RAW_COPPER, -16, 64);
    /** Coal: Y=0 to Y=128 (wide range, common near surface). */
    public static final Target COAL = new Target("coal", Items.COAL, 0, 128);
    /** Diamond: very deep, Y=-64 to Y=16 (most around Y=-59). */
    public static final Target DIAMOND = new Target("diamond", Items.DIAMOND, -64, 16);
    /** Lapis: Y=-32 to Y=64 (most around Y=0). */
    public static final Target LAPIS = new Target("lapis", Items.LAPIS_LAZULI, -32, 64);
    /** Redstone: deep, Y=-64 to Y=16 (most around Y=-59). */
    public static final Target REDSTONE = new Target("redstone", Items.REDSTONE, -64, 16);
    /** Emerald: mountains only, Y=-16 to Y=328 (rare; mostly high). */
    public static final Target EMERALD = new Target("emerald", Items.EMERALD, -16, 328);
    /** Netherite: only in the Nether (not reachable from an overworld quarry). */

    /** All targets, for the LLM to choose from. */
    public static final List<Target> ALL = List.of(IRON, GOLD, COPPER, COAL, DIAMOND, LAPIS, REDSTONE, EMERALD);

    private QuarryTarget() {}

    /** Finds a target by name (e.g. "iron", "diamond"), or null. */
    public static Target byName(final String name) {
        if (name == null) {
            return null;
        }
        final String lower = name.toLowerCase().trim();
        for (final Target target : ALL) {
            if (target.name().equalsIgnoreCase(lower) || target.item().toString().contains(lower)) {
                return target;
            }
        }
        return null;
    }

    /** A description of a target's valid range (for the LLM / status). */
    public static String describe(final Target target) {
        return target.name() + " (Y " + target.minY() + " to " + target.maxY() + ")";
    }
}