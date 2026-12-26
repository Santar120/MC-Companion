package com.example.companion.client;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Loads the companion's custom skin ({@code config/companion/skin.png}) as a local GPU texture and
 * builds a {@link PlayerSkin} from it — <b>fully local, no third-party service, no URL</b>.
 *
 * <p>This is the fully-local alternative to the (blocked) loopback-server approach. Instead of
 * giving MC a skin URL (which authlib validates and rejects for non-Mojang domains), we load the
 * PNG directly into a GPU texture via {@link TextureResources#from2dImage} + {@link
 * net.minecraft.client.renderer.texture.TextureManager#registerProvider}, then build a
 * {@link PlayerSkin} from a {@link ClientAsset.ResourceTexture}. The {@code PlayerSkinRenderCache}
 * mixin ({@link PlayerSkinRenderCacheMixin}) swaps the companion's skin to use this local texture,
 * bypassing the URL-validation path entirely.</p>
 *
 * <p>Proven approach on MC 26.4 (used by cgrkns-cosmetics).</p>
 */
public final class LocalSkinTexture {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalSkinTexture.class);

    /** The texture identifier under which the local skin is registered. */
    private static final Identifier SKIN_TEXTURE_ID =
        Identifier.fromNamespaceAndPath("companion", "custom_skin");

    /** The cached local skin (built once from skin.png), or null if unavailable. */
    private static PlayerSkin cachedSkin;
    /** The UUID of the companion this skin is for (so the mixin knows whose skin to swap). */
    private static UUID companionUuid;
    /** Whether the texture has been registered (avoid re-registering). */
    private static boolean registered = false;

    private LocalSkinTexture() {}

    /**
     * Sets the companion UUID whose skin should be swapped to the local texture (called on spawn).
     * The mixin uses this to decide when to apply the local skin.
     */
    public static void setCompanionUuid(final UUID uuid) {
        companionUuid = uuid;
    }

    /** The companion UUID this local skin is for (used by the mixin), or null. */
    public static UUID getCompanionUuid() {
        return companionUuid;
    }

    /**
     * Loads {@code config/companion/skin.png} as a local GPU texture and builds a {@link PlayerSkin}
     * from it. Call once (client side) when the companion spawns. Returns the PlayerSkin, or null if
     * the skin file is missing or loading failed.
     *
     * @param skinPath the path to skin.png
     * @param slim     true for the Alex (slim) model, false for Steve (classic)
     */
    public static PlayerSkin load(final Path skinPath, final boolean slim) {
        if (skinPath == null || !Files.exists(skinPath)) {
            return null;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getTextureManager() == null) {
            return null;
        }
        try (final InputStream in = Files.newInputStream(skinPath);
             final NativeImage image = NativeImage.read(in)) {

            LOGGER.info("Loading companion skin from {} ({}x{}, slim={})",
                skinPath, image.getWidth(), image.getHeight(), slim);

            final TextureManager textureManager = mc.getTextureManager();
            // Register the local PNG as a GPU texture (only once).
            if (!registered) {
                final TextureResources resources = TextureResources.from2dImage(
                    SKIN_TEXTURE_ID::toString, image);
                textureManager.registerProvider(SKIN_TEXTURE_ID,
                    new ExternalTextureProvider(resources));
                registered = true;
                LOGGER.info("Registered companion custom skin as local texture {}", SKIN_TEXTURE_ID);
            }

            // Build a PlayerSkin from the local texture (body = our skin; no cape/elytra).
            final ClientAsset.Texture body = new ClientAsset.ResourceTexture(SKIN_TEXTURE_ID, SKIN_TEXTURE_ID);
            final PlayerModelType model = slim ? PlayerModelType.SLIM : PlayerModelType.WIDE;
            cachedSkin = new PlayerSkin(body, null, null, model, false);
            LOGGER.info("Built companion PlayerSkin: body texturePath={}, model={}",
                body.texturePath(), model);
            return cachedSkin;
        } catch (final Exception e) {
            LOGGER.error("Failed to load companion custom skin from {}", skinPath, e);
            return null;
        }
    }

    /** The cached local skin PlayerSkin, or null if not loaded. */
    public static PlayerSkin getCachedSkin() {
        return cachedSkin;
    }

    /** Whether a local skin has been loaded for the companion. */
    public static boolean isLoaded() {
        return cachedSkin != null;
    }
}