package com.example.companion;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import net.minecraft.world.item.component.ResolvableProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Loads a custom skin for the companion from a PNG file in the config folder
 * ({@code config/companion/skin.png}). The skin is applied to the companion's Mannequin "face"
 * via a resolved profile with a base64-encoded skin texture.
 *
 * <p>The user drops their skin PNG (64x64 or 64x32, the standard Minecraft skin format) into
 * {@code config/companion/skin.png}. On spawn, the companion uses that skin; if no file is present,
 * it falls back to the default player skin.</p>
 */
public final class SkinLoader {
    private static final Logger LOGGER = LoggerFactory.getLogger(SkinLoader.class);

    /** The config subfolder + filename for the custom skin. */
    private static final String SKIN_DIR = "companion";
    private static final String SKIN_FILE = "skin.png";

    private SkinLoader() {}

    /**
     * Builds a {@link ResolvableProfile} for the companion using the custom skin at
     * {@code config/companion/skin.png}, if present. Returns null if no custom skin is available
     * (the caller should fall back to the default/unresolved profile).
     */
    public static ResolvableProfile loadSkinProfile(final UUID companionUuid, final String name) {
        final Path skinPath = getSkinPath();
        if (skinPath == null || !Files.exists(skinPath)) {
            return null; // No custom skin — use the default.
        }
        try {
            final byte[] pngBytes = Files.readAllBytes(skinPath);
            final String base64Skin = Base64.getEncoder().encodeToString(pngBytes);

            // Build the textures JSON: {"textures":{"SKIN":{"url":"data:image/png;base64,..."}}}
            final JsonObject skin = new JsonObject();
            skin.addProperty("url", "data:image/png;base64," + base64Skin);
            final JsonObject textures = new JsonObject();
            textures.add("SKIN", skin);
            final JsonObject root = new JsonObject();
            root.add("textures", textures);
            final String texturesJson = new com.google.gson.Gson().toJson(root);
            final String encodedTextures = Base64.getEncoder().encodeToString(
                texturesJson.getBytes(java.nio.charset.StandardCharsets.UTF_8));

            // Build a GameProfile with the textures property, then a resolved profile. Insert the
            // property into the multimap BEFORE constructing the PropertyMap (PropertyMap.put can
            // fail if the backing multimap is treated as immutable; pre-populating avoids put).
            final com.google.common.collect.Multimap<String, Property> multimap =
                com.google.common.collect.ArrayListMultimap.create();
            multimap.put("textures", new Property("textures", encodedTextures));
            final PropertyMap properties = new PropertyMap(multimap);

            final GameProfile profile = new GameProfile(companionUuid, name, properties);
            LOGGER.info("Loaded custom skin from {}", skinPath);
            return ResolvableProfile.createResolved(profile);
        } catch (final Exception e) {
            LOGGER.error("Failed to load custom skin from {}", skinPath, e);
            return null;
        }
    }

    /**
     * Returns the path to the custom skin file ({@code config/companion/skin.png}). Checks the
     * working directory's config folder first, then the standard macOS MC config location. Returns
     * the working-directory path (whether or not it exists) as the default.
     */
    public static Path getSkinPath() {
        // The config folder is <run-dir>/config (dev) or the MC config folder. Check a few common
        // locations so the skin works in both dev and packaged launches.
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
        // Default to the dev config path (may not exist; caller checks existence).
        return devConfig;
    }
}