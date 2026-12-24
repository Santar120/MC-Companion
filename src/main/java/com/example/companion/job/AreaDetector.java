package com.example.companion.job;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Detects and designates areas by scanning for each area type's signature blocks around the
 * companion's current position. This is the "scan → mark → save range" pattern from the design:
 * each detector finds its signature blocks, computes a center + radius, and the area is saved so
 * jobs can navigate back to it even when it's far away.
 *
 * <p>If no signature blocks are found, it falls back to designating the area around the
 * companion's current position (the player said "this is our X" while standing in it).</p>
 */
public final class AreaDetector {
    private static final Logger LOGGER = LoggerFactory.getLogger(AreaDetector.class);

    /** How far (blocks) to scan for signature blocks when designating. */
    private static final int SCAN_RADIUS = 24;
    /** Default radius of a designated area when falling back to the companion's position. */
    private static final int DEFAULT_RADIUS = 8;

    private AreaDetector() {}

    /**
     * Designates an area of the given type near the companion's current position. Scans for the
     * area's signature blocks; if found, centers the area on them, otherwise centers on the
     * companion. Saves the area and returns a result string for the LLM.
     */
    public static String designate(final ServerLevel level, final Mannequin companion,
                                   final DesignatedArea.Type type, final DesignatedArea areas,
                                   final net.minecraft.server.MinecraftServer server) {
        if (type == null) {
            return "Error: unknown area type. Valid types: home, farm, furnace, villager, fishing.";
        }

        final BlockPos origin = companion.blockPosition();
        final BlockPos center = scanForSignature(level, origin, type);
        final BlockPos finalCenter = center != null ? center : origin;
        final int radius = center != null ? DEFAULT_RADIUS : DEFAULT_RADIUS;

        areas.set(type, finalCenter, radius, server);
        final String how = center != null ? "detected " + type.id() + " signature blocks"
            : "no signature blocks found — used your current position";
        return "Designated the " + type.id() + " area at " + finalCenter.toShortString()
            + " (" + how + ").";
    }

    /**
     * Scans for the signature blocks of the given area type around the origin. Returns the center
     * of the found blocks (averaged), or null if none were found.
     */
    private static BlockPos scanForSignature(final ServerLevel level, final BlockPos origin,
                                             final DesignatedArea.Type type) {
        long count = 0;
        long sumX = 0, sumY = 0, sumZ = 0;

        for (int dx = -SCAN_RADIUS; dx <= SCAN_RADIUS; dx++) {
            for (int dy = -SCAN_RADIUS; dy <= SCAN_RADIUS; dy++) {
                for (int dz = -SCAN_RADIUS; dz <= SCAN_RADIUS; dz++) {
                    final BlockPos pos = origin.offset(dx, dy, dz);
                    if (matchesSignature(level, pos, type)) {
                        count++;
                        sumX += pos.getX();
                        sumY += pos.getY();
                        sumZ += pos.getZ();
                    }
                }
            }
        }

        if (count == 0) {
            return null;
        }
        return new BlockPos((int) (sumX / count), (int) (sumY / count), (int) (sumZ / count));
    }

    /** Whether the block at the given position is a signature block for the area type. */
    private static boolean matchesSignature(final ServerLevel level, final BlockPos pos,
                                            final DesignatedArea.Type type) {
        return switch (type) {
            case FARM -> level.getBlockState(pos).is(Blocks.FARMLAND);
            case FURNACE -> {
                final var state = level.getBlockState(pos);
                yield state.is(Blocks.FURNACE) || state.is(Blocks.BLAST_FURNACE) || state.is(Blocks.SMOKER);
            }
            case VILLAGER -> {
                // Villagers are entities, not blocks; check for a village-like structure instead
                // (a bell or job-site block). For simplicity, look for a bell or composter.
                final var state = level.getBlockState(pos);
                yield state.is(Blocks.BELL) || state.is(Blocks.COMPOSTER);
            }
            case FISHING -> level.getBlockState(pos).is(Blocks.WATER);
            case HOME -> {
                // Home is an enclosed structure; hard to detect by a single signature block.
                // Fall back to the companion's position (handled by the caller).
                yield false;
            }
        };
    }
}