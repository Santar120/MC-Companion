package com.example.companion.client;

import java.util.UUID;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * Client-side entry point for companion speech packets. Forwards each received message to the
 * overhead speech-bubble renderer. Kept separate from {@code CompanionSpeechPacket} so the packet
 * class stays side-neutral (it's registered on both server and client) while the rendering hand-off
 * is clearly client-only.
 */
@OnlyIn(Dist.CLIENT)
public final class CompanionClient {
    private CompanionClient() {}

    /** Called on the client main thread when a companion speech packet arrives. */
    public static void onSpeech(final UUID entityId, final String message) {
        CompanionSpeechBubbles.onSpeech(entityId, message);
    }
}