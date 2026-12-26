package com.example.companion;

import com.mojang.authlib.GameProfile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.component.ResolvableProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resolves the companion's skin profile.
 *
 * <p><b>Online mode</b> (the reliable path): given a username, look up that player's real profile
 * from Mojang and use it — the companion then wears that player's skin, fetched over HTTP by MC's
 * skin system (exactly how real players' skins work). This is the proven approach from the old
 * project.</p>
 *
 * <p><b>Offline mode</b>: use a local skin file ({@code config/companion/skin.png}). Note: MC's
 * skin pipeline is HTTP-only (it fetches skins from a URL via the SkinManager), so rendering a
 * purely-local file requires a deeper hook into the render cache that isn't built yet — offline
 * mode currently falls back to the default skin until that's implemented. The local file is still
 * read/validated here so the plumbing is ready.</p>
 *
 * <p><b>Steve/Alex detection:</b> {@link #detectModel} inspects a skin PNG's arm width to tell the
 * slim (Alex, 3px arms) model from the classic (Steve, 4px arms) model. The config can override
 * this with an explicit choice.</p>
 */
public final class SkinLoader {
    private static final Logger LOGGER = LoggerFactory.getLogger(SkinLoader.class);

    /** The config subfolder + filename for the local skin. */
    private static final String SKIN_DIR = "companion";
    private static final String SKIN_FILE = "skin.png";

    private SkinLoader() {}

    /**
     * Resolves the companion's skin profile based on the config.
     *
     * @param server       the server (for profile lookup in online mode)
     * @param companionUuid the companion's UUID
     * @param name         the companion's display name (fallback username)
     * @return a resolved profile, or null to use the default skin
     */
    public static ResolvableProfile resolveProfile(final MinecraftServer server, final UUID companionUuid,
                                                   final String name) {
        final boolean online = !Boolean.FALSE.equals(CompanionConfig.SKIN_ONLINE.get());
        if (online) {
            return resolveOnlineProfile(server, name);
        }
        // Offline mode: the local skin (config/companion/skin.png) is loaded client-side as a GPU
        // texture and swapped in via the PlayerSkinRenderCache mixin. We still set a profile whose
        // gameProfile.id() equals the companion's entity UUID, so the mixin can identify the
        // companion by UUID and swap in the local skin. No skin URL is needed (the mixin provides
        // the texture), which also avoids authlib's URL validation.
        return createOfflineProfile(companionUuid, name);
    }

    /**
     * Creates a profile for offline mode whose gameProfile.id() equals the companion's entity UUID
     * (so the mixin can match it). No skin URL/texture property — the mixin supplies the local skin.
     */
    private static ResolvableProfile createOfflineProfile(final UUID companionUuid, final String name) {
        try {
            final GameProfile profile = new GameProfile(companionUuid, name != null ? name : "Companion");
            return ResolvableProfile.createResolved(profile);
        } catch (final Exception e) {
            LOGGER.warn("Failed to create offline skin profile", e);
            return null;
        }
    }

    /**
     * Online mode: look up the username's real profile from Mojang so the companion wears that
     * player's skin. Falls back to the companion's name, then to an unresolved name-based profile.
     */
    private static ResolvableProfile resolveOnlineProfile(final MinecraftServer server, final String name) {
        final String username = resolveUsername(name);
        if (server == null || username == null || username.isBlank()) {
            return null;
        }
        try {
            // Look up the named player's real profile (so the companion gets that player's skin).
            final Optional<GameProfile> lookedUp = server.services().profileResolver().fetchByName(username);
            if (lookedUp.isPresent()) {
                LOGGER.info("Resolved online skin profile for '{}'", username);
                return ResolvableProfile.createResolved(lookedUp.get());
            }
            // Name not found on Mojang — use an unresolved name-based profile (MC may still resolve
            // it, or fall back to default).
            LOGGER.info("Online skin: username '{}' not found on Mojang; using name-based profile", username);
            return ResolvableProfile.createUnresolved(username);
        } catch (final Exception e) {
            LOGGER.warn("Failed to resolve online skin profile for '{}'", username, e);
            return null;
        }
    }

    /** The username to use for the skin: the configured one, or the companion's name. */
    private static String resolveUsername(final String name) {
        final String configured = CompanionConfig.SKIN_USERNAME.get();
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        return name;
    }

    /**
     * Detects the skin model (Steve vs Alex) from a skin PNG by checking the arm width. Alex (slim)
     * has 3px arms; Steve (classic) has 4px arms. Returns "steve", "alex", or null if it can't tell.
     *
     * <p>This is a best-effort heuristic; the config {@code skin.model} can override it.</p>
     */
    public static String detectModel(final Path skinPath) {
        if (skinPath == null || !Files.exists(skinPath)) {
            return null;
        }
        try {
            final java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(skinPath.toFile());
            if (img == null) {
                return null;
            }
            // The right arm's outer edge: for a 64x64 skin, the right arm occupies x=40..43 (Steve,
            // 4px) or x=40..42 (Alex, 3px) at the body row. Check whether the pixel at x=43 (the 4th
            // arm column) is part of the arm (non-transparent) — if yes, it's Steve (4px); if no,
            // Alex (3px). Sample a few rows in the arm region (y=20..36) to be robust.
            for (int y = 20; y <= 36; y++) {
                final int pixel = img.getRGB(43, y);
                final int alpha = (pixel >> 24) & 0xFF;
                if (alpha > 0) {
                    // The 4th arm column is filled -> classic (Steve) 4px arms.
                    return "steve";
                }
            }
            // No pixel in the 4th column -> slim (Alex) 3px arms.
            return "alex";
        } catch (final Exception e) {
            LOGGER.debug("Failed to detect skin model from {}", skinPath, e);
            return null;
        }
    }

    /**
     * Returns the effective skin model: the config override if set to steve/alex, else auto-detect
     * from the local skin file, else null (use MC's default).
     */
    public static String effectiveModel() {
        final String configured = CompanionConfig.SKIN_MODEL.get();
        if (configured != null) {
            final String lower = configured.toLowerCase().trim();
            if (lower.equals("steve") || lower.equals("alex")) {
                return lower;
            }
        }
        // Auto: try to detect from the local skin file.
        return detectModel(getSkinPath());
    }

    /**
     * Returns the path to the local skin file ({@code config/companion/skin.png}), checking the dev
     * config dir and the standard macOS MC config location.
     */
    public static Path getSkinPath() {
        final Path devConfig = java.nio.file.Paths.get(System.getProperty("user.dir"), "config",
            SKIN_DIR, SKIN_FILE);
        if (Files.exists(devConfig)) {
            return devConfig;
        }
        final Path macConfig = java.nio.file.Paths.get(System.getProperty("user.home"), "Library",
            "Application Support", "minecraft", "config", SKIN_DIR, SKIN_FILE);
        if (Files.exists(macConfig)) {
            return macConfig;
        }
        return devConfig;
    }
}