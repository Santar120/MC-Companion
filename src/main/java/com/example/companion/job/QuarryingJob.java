package com.example.companion.job;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The quarrying job (v1): digs a quarry pit, stages the walls, then mines the walls
 * target-driven with torches.
 *
 * <ol>
 *   <li><b>Pit</b> — dig the NxN pit straight down to bedrock from the center.</li>
 *   <li><b>Stage walls</b> — quick 4-block indent on all 4 walls.</li>
 *   <li><b>Target-driven wall mining</b> — pick a target resource with its valid Y-range,
 *       mine the wall closest to the pit that hasn't been mined. Torch every ~4 blocks.</li>
 *   <li><b>Lifecycle</b> — tunnel done-for-pass at 64 blocks; hard cap 128 (retire).</li>
 * </ol>
 */
public final class QuarryingJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(QuarryingJob.class);

    private static final double REACH = 4.0;
    private static final int PIT_SIZE = 5;
    private static final int BEDROCK_Y = 0;
    /**
     * Base mining interval (ticks) — used as the denominator for the tool-scaled rate. A better
     * pickaxe mines faster: {@code interval = clamp(WORK_SPEED_K / pickaxeSpeed, MIN, MAX)}. With
     * WORK_SPEED_K = 48: bare hands (speed 1) ≈ 48 ticks, wooden pick (2) ≈ 24, stone (4) ≈ 12,
     * iron (6) ≈ 8, diamond (8) ≈ 6, diamond + Efficiency I (9) ≈ 5.
     */
    private static final float WORK_SPEED_K = 48.0F;
    /** Fastest allowed mine interval (ticks). */
    private static final int MIN_WORK_INTERVAL = 4;
    /** Slowest allowed mine interval (ticks) — bare hands are slow but not absurdly so. */
    private static final int MAX_WORK_INTERVAL = 48;
    private static final int STAGE_DEPTH = 4;
    private static final int TORCH_SPACING = 4;
    private static final int TUNNEL_PASS_LENGTH = 64;
    private static final int TUNNEL_HARD_CAP = 128;

    public enum Phase { TRAVELING, DIGGING_PIT, STAGING_WALLS, MINING_WALL, DONE }

    private Phase phase = Phase.TRAVELING;
    private int ticksInPhase = 0;
    private BlockPos quarryTop;
    private QuarryTarget.Target target;
    private int currentWall = 0;
    private int tunnelLength = 0;
    private int pitDepth = 0;
    private final boolean[] wallsStaged = new boolean[4];
    private final boolean[] wallsMined = new boolean[4];

    public String start(final ServerLevel level, final Mannequin face, final DesignatedArea areas,
                        final net.minecraft.server.MinecraftServer server, final String targetName) {
        final DesignatedArea.Area area = areas.getAreas().isEmpty() ? null : areas.getAreas().get(0);
        if (area == null) {
            phase = Phase.DONE;
            return "No designated quarry spot. Stand where you want the quarry and mark it first.";
        }
        quarryTop = area.center();
        target = QuarryTarget.byName(targetName);
        if (target == null) {
            target = QuarryTarget.IRON;
        }
        phase = Phase.TRAVELING;
        ticksInPhase = 0;
        pitDepth = 0;
        tunnelLength = 0;
        currentWall = 0;
        LOGGER.info("Quarrying job: top at {}, target {}", quarryTop.toShortString(), target.name());
        return "Heading to the quarry. Targeting " + QuarryTarget.describe(target) + ".";
    }

    public String tick(final ServerLevel level, final Mannequin face, final net.minecraft.world.entity.Mob brain) {
        ticksInPhase++;
        switch (phase) {
            case TRAVELING -> travel(level, brain, face);
            case DIGGING_PIT -> digPit(level, face);
            case STAGING_WALLS -> stageWalls(level, face);
            case MINING_WALL -> mineWall(level, face);
            case DONE -> { }
        }
        return status();
    }

    private void travel(final ServerLevel level, final net.minecraft.world.entity.Mob brain, final Mannequin face) {
        if (quarryTop == null) { phase = Phase.DONE; return; }
        final net.minecraft.world.phys.Vec3 t = net.minecraft.world.phys.Vec3.atCenterOf(quarryTop);
        if (brain.position().distanceToSqr(t) <= REACH * REACH) {
            phase = Phase.DIGGING_PIT; ticksInPhase = 0; return;
        }
        if (brain.getNavigation().isDone() || brain.getNavigation().getPath() == null) {
            brain.getNavigation().moveTo(t.x, t.y, t.z, 1.0);
        }
    }

    /**
     * The mining interval (ticks between mining actions), scaled by the best pickaxe the companion
     * has — a better pickaxe (or Efficiency) mines faster, bare hands are slowest, like a player.
     * Uses the pickaxe's destroy speed against the block below (the quarry's common block) as the
     * reference.
     */
    private static int mineInterval(final ServerLevel level, final Mannequin face) {
        final float speed = ToolSpeed.miningSpeed(face, level.getBlockState(face.blockPosition().below()),
            level, "_pickaxe");
        final int interval = Math.round(WORK_SPEED_K / Math.max(1.0F, speed));
        return Math.max(MIN_WORK_INTERVAL, Math.min(MAX_WORK_INTERVAL, interval));
    }

    private void digPit(final ServerLevel level, final Mannequin face) {
        if (ticksInPhase < mineInterval(level, face)) return;
        ticksInPhase = 0;
        final int y = face.blockPosition().getY();
        if (y <= BEDROCK_Y) {
            phase = Phase.STAGING_WALLS; ticksInPhase = 0;
            LOGGER.info("Quarry: pit dug to y={}", y);
            return;
        }
        final BlockPos feet = face.blockPosition();
        boolean broke = false;
        for (int dx = -PIT_SIZE / 2; dx <= PIT_SIZE / 2; dx++) {
            for (int dz = -PIT_SIZE / 2; dz <= PIT_SIZE / 2; dz++) {
                final BlockPos below = feet.offset(dx, -1, dz);
                if (isMineable(level, below)) { MineHelper.mine(level, face, below); broke = true; }
            }
        }
        if (broke) { pitDepth++; face.setDeltaMovement(face.getDeltaMovement().x, -0.1, face.getDeltaMovement().z); }
        else { phase = Phase.STAGING_WALLS; }
    }

    private void stageWalls(final ServerLevel level, final Mannequin face) {
        if (ticksInPhase < mineInterval(level, face)) return;
        ticksInPhase = 0;
        stageWall(level, face, currentWall);
        wallsStaged[currentWall] = true;
        currentWall = (currentWall + 1) % 4;
        if (allTrue(wallsStaged)) {
            phase = Phase.MINING_WALL; currentWall = 0;
            LOGGER.info("Quarry: all walls staged, mining");
        }
    }

    private void mineWall(final ServerLevel level, final Mannequin face) {
        if (ticksInPhase < mineInterval(level, face)) return;
        ticksInPhase = 0;
        if (wallsMined[currentWall]) {
            currentWall = (currentWall + 1) % 4;
            if (allTrue(wallsMined)) { phase = Phase.DONE; return; }
        }
        final boolean mined = mineWallBlock(level, face, currentWall);
        if (mined) {
            tunnelLength++;
            if (tunnelLength % TORCH_SPACING == 0) placeTorch(level, face);
            if (tunnelLength >= TUNNEL_HARD_CAP) {
                wallsMined[currentWall] = true; tunnelLength = 0;
                currentWall = (currentWall + 1) % 4;
            }
        }
    }

    private boolean stageWall(final ServerLevel level, final Mannequin face, final int wall) {
        final BlockPos edge = wallEdge(quarryTop, wall);
        boolean broke = false;
        for (int i = 1; i <= STAGE_DEPTH; i++) {
            final BlockPos pos = edge.offset(wallOffsetX(wall) * i, 0, wallOffsetZ(wall) * i);
            if (isMineable(level, pos)) { MineHelper.mine(level, face, pos); broke = true; }
        }
        return broke;
    }

    private boolean mineWallBlock(final ServerLevel level, final Mannequin face, final int wall) {
        final BlockPos edge = wallEdge(quarryTop, wall);
        final BlockPos pos = edge.offset(wallOffsetX(wall) * (tunnelLength + 1), 0, wallOffsetZ(wall) * (tunnelLength + 1));
        if (isMineable(level, pos)) { MineHelper.mine(level, face, pos); return true; }
        return false;
    }

    private void placeTorch(final ServerLevel level, final Mannequin face) {
        final int slot = com.example.companion.CompanionInventory.findSlot(face, s -> s.is(Items.TORCH));
        if (slot < 0) return;
        final BlockPos feet = face.blockPosition();
        final BlockPos torchPos = level.getBlockState(feet).isAir() ? feet : feet.below();
        if (level.getBlockState(torchPos).isAir()) {
            level.setBlock(torchPos, Blocks.TORCH.defaultBlockState(), 3);
            final ItemStack torches = com.example.companion.CompanionInventory.getItem(face, slot);
            torches.shrink(1);
            com.example.companion.CompanionInventory.setItem(face, slot, torches.isEmpty() ? ItemStack.EMPTY : torches);
        }
    }

    private static BlockPos wallEdge(final BlockPos top, final int wall) {
        return switch (wall) {
            case 0 -> top.north(PIT_SIZE / 2);
            case 1 -> top.south(PIT_SIZE / 2);
            case 2 -> top.east(PIT_SIZE / 2);
            case 3 -> top.west(PIT_SIZE / 2);
            default -> top;
        };
    }

    private static int wallOffsetX(final int wall) { return wall == 2 ? 1 : (wall == 3 ? -1 : 0); }
    private static int wallOffsetZ(final int wall) { return wall == 0 ? -1 : (wall == 1 ? 1 : 0); }

    private boolean isMineable(final ServerLevel level, final BlockPos pos) {
        final BlockState state = level.getBlockState(pos);
        return !state.isAir() && !state.is(Blocks.BEDROCK) && !state.is(Blocks.BARRIER);
    }

    private static boolean allTrue(final boolean[] arr) {
        for (final boolean b : arr) { if (!b) return false; }
        return true;
    }

    public String status() {
        return switch (phase) {
            case TRAVELING -> "heading to the quarry spot";
            case DIGGING_PIT -> "digging the pit (depth " + pitDepth + ")";
            case STAGING_WALLS -> "staging the walls";
            case MINING_WALL -> "mining wall " + (currentWall + 1) + " (" + tunnelLength + " blocks, target: "
                + (target != null ? target.name() : "none") + ")";
            case DONE -> "done (pit " + pitDepth + " deep)";
        };
    }

    public boolean isDone() { return phase == Phase.DONE; }

    /** Sets the quarry target resource (e.g. "iron", "diamond"). Returns a result string. */
    public String setTarget(final String targetName) {
        final QuarryTarget.Target t = QuarryTarget.byName(targetName);
        if (t == null) {
            return "Unknown target '" + targetName + "'. Valid: " + QuarryTarget.ALL.stream()
                .map(QuarryTarget.Target::name).reduce((a, b) -> a + ", " + b).orElse("");
        }
        this.target = t;
        return "Quarry target set to " + QuarryTarget.describe(t) + ".";
    }
}
