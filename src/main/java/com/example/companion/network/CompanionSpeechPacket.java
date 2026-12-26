package com.example.companion.network;

import java.util.UUID;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraftforge.network.ChannelBuilder;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.SimpleChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Network channel for companion speech. When the companion "says" something, the server sends
 * this packet to nearby players so the client can render an overhead speech bubble instead of
 * (or in addition to) spamming chat.
 *
 * <p>Registered once during mod construction. The client-side bubble rendering is wired in a
 * later step; for now the handler logs the speech.</p>
 */
public final class CompanionSpeechPacket {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionSpeechPacket.class);
    public static final String CHANNEL_NAME = "companion";

    /** The payload: which entity spoke, and what it said. */
    public record Speech(UUID entityId, String message) {}

    /**
     * Server -> client: a companion's thinking state. When {@code thinking} is true, the client shows
     * an animated "Thinking..." bubble above the companion while the LLM processes; when false, the
     * bubble is cleared (the real response bubble takes over).
     */
    public record Thinking(UUID entityId, boolean thinking) {}

    /** Server -> client: capture a screenshot for the companion's {@code sight} tool. */
    public record SightRequest(UUID requestId, UUID companionId) {}

    /** Client -> server: the captured screenshot as a base64 PNG. */
    public record SightResponse(UUID requestId, String base64Png) {}

    /** Server -> client: load the local custom skin for this companion (client-side texture load). */
    public record LoadSkin(UUID companionId) {}

    private static SimpleChannel channel;

    private CompanionSpeechPacket() {}

    /** Registers the channel (server and client). Call once during mod construction. */
    public static void register() {
        if (channel != null) {
            return;
        }
        channel = ChannelBuilder.named(CHANNEL_NAME)
            .networkProtocolVersion(1)
            .simpleChannel();

        // Server -> client: the companion spoke.
        channel.messageBuilder(Speech.class, 0)
            .direction(PacketFlow.CLIENTBOUND)
            .encoder((speech, buf) -> {
                buf.writeUUID(speech.entityId());
                buf.writeUtf(speech.message(), 32767);
            })
            .decoder(buf -> new Speech(buf.readUUID(), buf.readUtf(32767)))
            // consumerMainThread runs the handler on the client main thread (it enqueues the work
            // and marks the packet handled), so we can touch game state directly. The handler lives
            // in the client-only CompanionClient, which forwards to the speech-bubble renderer.
            .consumerMainThread((speech, context) ->
                com.example.companion.client.CompanionClient.onSpeech(speech.entityId(), speech.message()))
            .add();

        // Server -> client: the companion's thinking state (drives the animated "Thinking..." bubble).
        channel.messageBuilder(Thinking.class, 4)
            .direction(PacketFlow.CLIENTBOUND)
            .encoder((thinking, buf) -> {
                buf.writeUUID(thinking.entityId());
                buf.writeBoolean(thinking.thinking());
            })
            .decoder(buf -> new Thinking(buf.readUUID(), buf.readBoolean()))
            .consumerMainThread((thinking, context) ->
                com.example.companion.client.CompanionClient.onThinking(thinking.entityId(), thinking.thinking()))
            .add();

        // Server -> client: capture a screenshot for the sight tool.
        channel.messageBuilder(SightRequest.class, 1)
            .direction(PacketFlow.CLIENTBOUND)
            .encoder((req, buf) -> {
                buf.writeUUID(req.requestId());
                buf.writeUUID(req.companionId());
            })
            .decoder(buf -> new SightRequest(buf.readUUID(), buf.readUUID()))
            .consumerMainThread((req, context) ->
                com.example.companion.client.CompanionClient.onSightRequest(req.requestId(), req.companionId()))
            .add();

        // Client -> server: the captured screenshot.
        channel.messageBuilder(SightResponse.class, 2)
            .direction(PacketFlow.SERVERBOUND)
            .encoder((resp, buf) -> {
                buf.writeUUID(resp.requestId());
                buf.writeUtf(resp.base64Png(), 16777215);
            })
            .decoder(buf -> new SightResponse(buf.readUUID(), buf.readUtf(16777215)))
            .consumerMainThread((resp, context) -> SightManager.complete(resp.requestId(), resp.base64Png()))
            .add();

        // Server -> client: load the local custom skin for this companion (client-side texture load).
        channel.messageBuilder(LoadSkin.class, 3)
            .direction(PacketFlow.CLIENTBOUND)
            .encoder((req, buf) -> buf.writeUUID(req.companionId()))
            .decoder(buf -> new LoadSkin(buf.readUUID()))
            .consumerMainThread((req, context) ->
                com.example.companion.client.CompanionClient.onLoadSkin(req.companionId()))
            .add();

        LOGGER.info("Companion network channel registered");
    }

    /**
     * Tells the client(s) to load the local custom skin for the companion. Sent to ALL players (not
     * just trackers) so it isn't dropped when no one is tracking the entity yet (right after spawn).
     * The skin load is harmless for players not near the companion.
     */
    public static void sendLoadSkin(final net.minecraft.world.entity.Entity companion) {
        if (channel == null) {
            return;
        }
        try {
            channel.send(new LoadSkin(companion.getUUID()), PacketDistributor.ALL.noArg());
        } catch (final RuntimeException e) {
            LOGGER.warn("Failed to send load-skin packet: {}", e.getMessage());
        }
    }

    /** Sends a speech packet to all players tracking the given entity. */
    public static void sendToTrackers(final net.minecraft.world.entity.Entity entity, final String message) {
        if (channel == null) {
            return;
        }
        try {
            channel.send(new Speech(entity.getUUID(), message), PacketDistributor.TRACKING_ENTITY_AND_SELF.with(entity));
        } catch (final RuntimeException e) {
            LOGGER.warn("Failed to send speech packet: {}", e.getMessage());
        }
    }

    /** Sends a speech packet to one specific player (used for proximity-based bubble routing). */
    public static void sendToPlayer(final net.minecraft.world.entity.Entity entity,
                                    final net.minecraft.server.level.ServerPlayer player, final String message) {
        if (channel == null) {
            return;
        }
        try {
            channel.send(new Speech(entity.getUUID(), message), PacketDistributor.PLAYER.with(player));
        } catch (final RuntimeException e) {
            LOGGER.warn("Failed to send speech packet: {}", e.getMessage());
        }
    }

    /**
     * Sends a thinking-state packet to all players tracking the companion (drives the animated
     * "Thinking..." bubble). {@code thinking=true} shows it; {@code false} clears it.
     */
    public static void sendThinking(final net.minecraft.world.entity.Entity entity, final boolean thinking) {
        if (channel == null) {
            return;
        }
        try {
            channel.send(new Thinking(entity.getUUID(), thinking),
                PacketDistributor.TRACKING_ENTITY_AND_SELF.with(entity));
        } catch (final RuntimeException e) {
            LOGGER.warn("Failed to send thinking packet: {}", e.getMessage());
        }
    }

    /**
     * Asks the client(s) tracking the given companion to capture a screenshot. Returns true if the
     * request was sent.
     */
    public static boolean sendSightRequest(final net.minecraft.world.entity.Entity companion, final UUID requestId) {
        if (channel == null) {
            return false;
        }
        try {
            channel.send(new SightRequest(requestId, companion.getUUID()),
                PacketDistributor.TRACKING_ENTITY_AND_SELF.with(companion));
            return true;
        } catch (final RuntimeException e) {
            LOGGER.warn("Failed to send sight request: {}", e.getMessage());
            return false;
        }
    }

    /** Sends a captured screenshot back to the server (client side). */
    public static void sendSightResponse(final UUID requestId, final String base64Png) {
        if (channel == null) {
            return;
        }
        try {
            channel.send(new SightResponse(requestId, base64Png), PacketDistributor.SERVER.noArg());
        } catch (final RuntimeException e) {
            LOGGER.warn("Failed to send sight response: {}", e.getMessage());
        }
    }
}