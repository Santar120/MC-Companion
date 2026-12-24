package com.example.companion;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A tiny, tightly-scoped local HTTP server that serves the companion's custom skin
 * ({@code config/companion/skin.png}) so MC's skin downloader can fetch it over HTTP.
 *
 * <p>Why this exists: MC's skin pipeline is HTTP-only — it fetches skins from a URL via the
 * SkinManager, and a {@code data:} URI can't be fetched (it isn't an HTTP URL). Serving the local
 * skin over a loopback HTTP URL lets MC fetch it natively, exactly like a real player's skin from
 * Mojang.</p>
 *
 * <p><b>Security & cost:</b> this is deliberately minimal and safe:</p>
 * <ul>
 *   <li><b>Loopback only</b> — binds to {@code 127.0.0.1}, so nothing on your network or the
 *       internet can reach it. Only your own Minecraft client can.</li>
 *   <li><b>Single read-only file</b> — serves only {@code skin.png} at a fixed path. No directory
 *       listing, no other files, no writes.</li>
 *   <li><b>Random port</b> — binds to port 0 (OS picks a free port), avoiding conflicts.</li>
 *   <li><b>Ephemeral</b> — started when the skin is needed, stopped when the world unloads. It
 *       exists for moments, not permanently.</li>
 *   <li><b>Built-in</b> — uses Java's {@code com.sun.net.httpserver.HttpServer} (no dependencies).
 *       It responds to one small request, then idles; CPU/memory cost is negligible.</li>
 * </ul>
 */
public final class LocalSkinServer {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalSkinServer.class);

    private static HttpServer server;
    private static int port = -1;

    private LocalSkinServer() {}

    /**
     * Starts the loopback skin server (if not already running) and returns the URL MC should fetch
     * the skin from (e.g. {@code http://127.0.0.1:<port>/skin.png}), or null if the server couldn't
     * start or no skin file is present.
     */
    public static synchronized String start(final Path skinPath) {
        if (server != null) {
            // Already running — return the existing URL.
            return url();
        }
        if (skinPath == null || !Files.exists(skinPath)) {
            return null;
        }
        try {
            // Bind to loopback only, random free port (0 = OS picks).
            server = HttpServer.create(new InetSocketAddress(java.net.InetAddress.getByName("127.0.0.1"), 0), 0);
            port = server.getAddress().getPort();

            // Serve only skin.png at /skin.png (read-only, single file).
            server.createContext("/skin.png", exchange -> {
                try {
                    final byte[] bytes = Files.readAllBytes(skinPath);
                    exchange.getResponseHeaders().set("Content-Type", "image/png");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (final OutputStream os = exchange.getResponseBody()) {
                        os.write(bytes);
                    }
                } catch (final IOException e) {
                    LOGGER.warn("Failed to serve skin.png", e);
                    exchange.sendResponseHeaders(500, -1);
                }
            });
            server.setExecutor(null); // default executor
            server.start();
            LOGGER.info("Local skin server started on {} (loopback only)", url());
            return url();
        } catch (final IOException e) {
            LOGGER.error("Failed to start local skin server", e);
            server = null;
            port = -1;
            return null;
        }
    }

    /** The URL MC should fetch the skin from, or null if the server isn't running. */
    public static String url() {
        return port > 0 ? "http://127.0.0.1:" + port + "/skin.png" : null;
    }

    /** Stops the server (call on world unload / shutdown). */
    public static synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
            port = -1;
            LOGGER.info("Local skin server stopped");
        }
    }

    /** Whether the server is currently running. */
    public static boolean isRunning() {
        return server != null;
    }
}