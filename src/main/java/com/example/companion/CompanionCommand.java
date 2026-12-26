package com.example.companion;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/**
 * The {@code /companion} command: spawn a companion in-world and customize its personality.
 *
 * <ul>
 *   <li>{@code /companion spawn <name>} — spawn a companion in front of the executor.</li>
 *   <li>{@code /companion personality <text>} — set the nearest companion's personality.</li>
 * </ul>
 */
public final class CompanionCommand {
    private CompanionCommand() {}

    /** Requires game-master (cheat) permission to run these commands. */
    private static final PermissionProviderCheck<CommandSourceStack> CHEAT_CHECK =
        Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER));

    /** Registers the command listener. Called once during mod construction. */
    public static void register(final FMLJavaModLoadingContext context) {
        RegisterCommandsEvent.BUS.addListener(CompanionCommand::onRegister);
    }

    public static void onRegister(final RegisterCommandsEvent event) {
        event.getDispatcher().register(buildCommand());
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildCommand() {
        return Commands.literal("companion")
            .then(Commands.literal("spawn")
                .requires(CHEAT_CHECK)
                .then(Commands.argument("name", StringArgument.word())
                    .executes(CompanionCommand::spawn)))
            .then(Commands.literal("personality")
                .requires(CHEAT_CHECK)
                .then(Commands.argument("text", StringArgument.greedyString())
                    .executes(CompanionCommand::setPersonality)))
            .then(Commands.literal("skin")
                .requires(CHEAT_CHECK)
                .then(Commands.argument("username", StringArgument.word())
                    .executes(CompanionCommand::setSkin)));
    }

    /**
     * Registers the {@code /dm <companion name> <message>} command: privately message a companion
     * (the reply comes back as a DM only you see), at any distance. Registered separately from
     * {@code /companion} so it's a short, easy-to-type command.
     */
    public static void registerDmCommand(final FMLJavaModLoadingContext context) {
        RegisterCommandsEvent.BUS.addListener(event ->
            event.getDispatcher().register(Commands.literal("dm")
                .then(Commands.argument("name", StringArgument.word())
                    // Tab-completion: suggest the names of companions in the world (so you don't have
                    // to remember/type the exact name).
                    .suggests(CompanionCommand.suggestCompanionNames())
                    .then(Commands.argument("message", StringArgument.greedyString())
                        .executes(CompanionCommand::directMessage)))));
    }

    /**
     * Tab-completion for the {@code /dm <name>} argument: suggests the custom names of all companions
     * (Mannequins with companion state) in the world, so the player can tab-complete the name.
     */
    private static com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack>
            suggestCompanionNames() {
        return (ctx, builder) -> {
            final CommandSourceStack source = ctx.getSource();
            final net.minecraft.server.MinecraftServer server = source.getServer();
            if (server != null) {
                for (final net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
                    for (final net.minecraft.world.entity.Entity entity : level.getAllEntities()) {
                        if (entity instanceof Mannequin mannequin
                                && CompanionManager.getState(mannequin.getUUID()) != null
                                && mannequin.getCustomName() != null) {
                            builder.suggest(mannequin.getCustomName().getString());
                        }
                    }
                }
            }
            return builder.buildFuture();
        };
    }

    /** {@code /dm <name> <message>} — privately message a companion (reply is a DM to the sender). */
    private static int directMessage(final CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final String name = StringArgument.getString(ctx, "name");
        final String message = StringArgument.getString(ctx, "message");

        final net.minecraft.world.entity.Entity executor = source.getEntity();
        if (executor == null) {
            throw new SimpleCommandExceptionType(Component.literal("Must be run by a player.")).create();
        }
        final net.minecraft.server.level.ServerPlayer player =
            (net.minecraft.server.level.ServerPlayer) executor;

        // Find the companion by name (case-insensitive); fall back to the nearest companion if no
        // name matches, so "/dm hello" still works when there's one companion.
        Mannequin target = null;
        Mannequin nearest = null;
        double nearestDist = Double.MAX_VALUE;
        final AABB area = executor.getBoundingBox().inflate(256.0, 256.0, 256.0);
        for (final net.minecraft.world.entity.Entity entity : executor.level().getEntities(
                executor, area, e -> !e.isRemoved() && e.isAlive())) {
            if (entity instanceof Mannequin mannequin
                    && CompanionManager.getState(mannequin.getUUID()) != null) {
                final String companionName = mannequin.getCustomName() != null
                    ? mannequin.getCustomName().getString() : "";
                if (companionName.equalsIgnoreCase(name)) {
                    target = mannequin;
                    break; // Exact name match — use it.
                }
                final double dist = executor.distanceToSqr(mannequin);
                if (dist < nearestDist) {
                    nearestDist = dist;
                    nearest = mannequin;
                }
            }
        }
        if (target == null) {
            target = nearest; // No exact name match — use the nearest companion.
        }
        if (target == null) {
            throw new SimpleCommandExceptionType(
                Component.literal("No companion named '" + name + "' found (and no companion nearby)."))
                .create();
        }
        final Mannequin finalTarget = target; // effectively-final for the lambda below

        final boolean started = CompanionManager.sendDirectMessage(
            source.getServer(), player, finalTarget, message);
        if (!started) {
            throw new SimpleCommandExceptionType(
                Component.literal("That companion is busy — try again in a moment.")).create();
        }
        source.sendSuccess(() -> Component.literal("Sent a DM to " +
            (finalTarget.getCustomName() != null ? finalTarget.getCustomName().getString() : "the companion")
            + ". They'll reply privately."), true);
        return 1;
    }

    /** Sets the companion's skin username (online mode fetches that player's skin from Mojang). */
    private static int setSkin(final CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final String username = StringArgument.getString(ctx, "username");
        CompanionConfig.SKIN_USERNAME.set(username);
        CompanionConfig.SPEC.save();
        source.sendSuccess(() -> Component.literal(
            "Skin username set to '" + username + "'. Respawn the companion to apply the skin."), true);
        return 1;
    }

    /** Spawns a companion in front of the executing player. */
    private static int spawn(final CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final String name = StringArgument.getString(ctx, "name");

        // Position in front of the executor (or at the command source position for consoles).
        final Vec3 position;
        final float yaw;
        final Entity executor = source.getEntity();
        if (executor != null) {
            final float executorYaw = executor.getYRot();
            final double offsetX = -Math.sin(Math.toRadians(executorYaw)) * 2.0D;
            final double offsetZ = Math.cos(Math.toRadians(executorYaw)) * 2.0D;
            position = new Vec3(executor.getX() + offsetX, executor.getY(), executor.getZ() + offsetZ);
            yaw = executorYaw;
        } else {
            position = source.getPosition();
            yaw = source.getRotation().y;
        }

        final Mannequin companion = CompanionManager.spawnCompanion(
            source.getLevel(), name, position, yaw, "");
        if (companion == null) {
            throw new SimpleCommandExceptionType(Component.literal("Could not spawn the companion here.")).create();
        }

        source.sendSuccess(() -> Component.literal("Spawned companion '" + name + "'."), true);
        return 1;
    }

    /** Sets the personality of the nearest companion to the executor. */
    private static int setPersonality(final CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final String text = StringArgument.getString(ctx, "text");

        // Find the nearest companion to the executor.
        final Entity executor = source.getEntity();
        if (executor == null) {
            throw new SimpleCommandExceptionType(Component.literal("Must be run by a player.")).create();
        }
        Mannequin nearest = null;
        double nearestDist = Double.MAX_VALUE;
        final AABB area = executor.getBoundingBox().inflate(64.0, 64.0, 64.0);
        for (final net.minecraft.world.entity.Entity entity : executor.level().getEntities(
                executor, area, e -> !e.isRemoved() && e.isAlive())) {
            if (entity instanceof Mannequin mannequin && CompanionManager.getState(mannequin.getUUID()) != null) {
                final double dist = executor.distanceToSqr(mannequin);
                if (dist < nearestDist) {
                    nearestDist = dist;
                    nearest = mannequin;
                }
            }
        }
        if (nearest == null) {
            throw new SimpleCommandExceptionType(Component.literal("No companion nearby.")).create();
        }

        CompanionManager.setPersonality(nearest.getUUID(), text, source.getServer());
        source.sendSuccess(() -> Component.literal("Set the companion's personality."), true);
        return 1;
    }
}