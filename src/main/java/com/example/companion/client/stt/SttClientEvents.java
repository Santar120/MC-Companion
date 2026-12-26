package com.example.companion.client.stt;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.event.TickEvent;

/**
 * Client-side event handler that ticks the push-to-talk STT controller every client tick.
 * Registered from {@code ClientModInit} so it only runs on the client.
 */
@OnlyIn(Dist.CLIENT)
public final class SttClientEvents {

    private static boolean registered = false;

    private SttClientEvents() {}

    /** Registers the client-tick listener once (call from the client mod constructor). */
    public static void init() {
        if (registered) {
            return;
        }
        registered = true;
        TickEvent.ClientTickEvent.Post.BUS.addListener(event -> SttController.tick());
    }
}