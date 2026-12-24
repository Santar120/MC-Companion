package com.example.companion.network;

import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Server-side tracking of pending {@code sight} image requests. When the companion's {@code sight}
 * tool runs, it registers a request here and waits (on the background thread) for the client to
 * capture a screenshot and send it back. The client responds with a base64 PNG, which completes the
 * future and unblocks the turn.
 *
 * <p>Requests are keyed by a random request id so multiple companions (or retries) don't collide.</p>
 */
public final class SightManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(SightManager.class);

    /** How long to wait for a client screenshot before giving up (seconds). */
    private static final int TIMEOUT_SECONDS = 8;

    /** Pending image requests: request id -> future that completes with the base64 PNG. */
    private static final Map<UUID, CompletableFuture<String>> PENDING = new ConcurrentHashMap<>();

    private SightManager() {}

    /**
     * Registers a pending sight request and returns a future that completes with the base64 PNG
     * (or completes exceptionally on timeout). The caller should block on this from a background
     * thread (never the main server thread).
     */
    public static CompletableFuture<String> request(final UUID requestId) {
        final CompletableFuture<String> future = new CompletableFuture<>();
        PENDING.put(requestId, future);
        // Auto-expire so a lost packet doesn't leak the entry forever.
        future.orTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .exceptionally(ex -> {
                PENDING.remove(requestId);
                return null;
            });
        return future;
    }

    /** Completes a pending request with the received base64 PNG. Returns true if it was pending. */
    public static boolean complete(final UUID requestId, final String base64Png) {
        final CompletableFuture<String> future = PENDING.remove(requestId);
        if (future == null) {
            LOGGER.debug("Sight response for unknown/expired request {}", requestId);
            return false;
        }
        future.complete(base64Png);
        return true;
    }

    /** Encodes raw PNG bytes to a base64 string (for the wire). */
    public static String encode(final byte[] pngBytes) {
        return Base64.getEncoder().encodeToString(pngBytes);
    }

    /** Decodes a base64 PNG string back to bytes. */
    public static byte[] decode(final String base64) {
        return Base64.getDecoder().decode(base64);
    }
}