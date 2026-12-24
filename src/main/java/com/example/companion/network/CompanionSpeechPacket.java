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

        LOGGER.info("Companion speech channel registered");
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
}