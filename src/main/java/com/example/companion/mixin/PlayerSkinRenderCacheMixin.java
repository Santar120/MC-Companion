package com.example.companion.mixin;

import com.example.companion.client.LocalSkinTexture;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.component.ResolvableProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Swaps the companion's skin to the locally-loaded custom skin texture, bypassing MC's
 * profile→URL→authlib-validation path entirely.
 *
 * <p>MC resolves a skin via {@link PlayerSkinRenderCache#getOrDefault} / {@code createLookup}, which
 * goes through the profile's texture URL (validated by authlib — which rejects non-Mojang domains,
 * blocking local/loopback skins). This mixin hooks those MC methods (which ARE mixin-able, unlike
 * authlib) and, for the companion's UUID, returns a {@link PlayerSkin} built from the local
 * {@code skin.png} texture instead.</p>
 *
 * <p>Fully local: the texture is loaded from {@code config/companion/skin.png} into GPU memory
 * ({@link LocalSkinTexture}); no third-party service, no URL. Proven approach on MC 26.4.</p>
 */
@Mixin(PlayerSkinRenderCache.class)
public abstract class PlayerSkinRenderCacheMixin {

    @Unique
    private static final Logger COMPANION_SKIN_LOGGER = LoggerFactory.getLogger("CompanionSkin");

    /**
     * Override getOrDefault: if the requested profile is the companion's, return the local-skin
     * RenderInfo instead of the URL-resolved one.
     */
    @Inject(method = "getOrDefault", at = @At("RETURN"), cancellable = true)
    private void companion$overrideGetOrDefault(final ResolvableProfile profile,
                                                 final CallbackInfoReturnable<PlayerSkinRenderCache.RenderInfo> cir) {
        final PlayerSkinRenderCache.RenderInfo base = cir.getReturnValue();
        final PlayerSkinRenderCache.RenderInfo swapped = companion$swap(base);
        if (swapped != null) {
            cir.setReturnValue(swapped);
        }
    }

    /**
     * Override createLookup: wrap the supplier so the companion's skin is swapped to the local one.
     */
    @Inject(method = "createLookup", at = @At("RETURN"), cancellable = true)
    private void companion$overrideLookupSupplier(final ResolvableProfile profile,
                                                   final CallbackInfoReturnable<Supplier<PlayerSkinRenderCache.RenderInfo>> cir) {
        final Supplier<PlayerSkinRenderCache.RenderInfo> baseSupplier = cir.getReturnValue();
        if (baseSupplier != null) {
            cir.setReturnValue(() -> {
                final PlayerSkinRenderCache.RenderInfo base = baseSupplier.get();
                final PlayerSkinRenderCache.RenderInfo swapped = companion$swap(base);
                return swapped != null ? swapped : base;
            });
        }
    }

    /**
     * Override lookup: this is the method the ClientMannequin actually uses to resolve its skin
     * (via skinLookup). Wrap the future so the companion's skin is swapped to the local one.
     */
    @Inject(method = "lookup", at = @At("RETURN"), cancellable = true)
    private void companion$overrideLookup(final ResolvableProfile profile,
                                           final CallbackInfoReturnable<java.util.concurrent.CompletableFuture<java.util.Optional<PlayerSkinRenderCache.RenderInfo>>> cir) {
        final java.util.concurrent.CompletableFuture<java.util.Optional<PlayerSkinRenderCache.RenderInfo>> baseFuture = cir.getReturnValue();
        if (baseFuture != null) {
            cir.setReturnValue(baseFuture.thenApply(opt -> {
                if (opt == null || opt.isEmpty()) {
                    return opt;
                }
                final PlayerSkinRenderCache.RenderInfo swapped = companion$swap(opt.get());
                return swapped != null ? java.util.Optional.of(swapped) : opt;
            }));
        }
    }

    /**
     * If the base RenderInfo is for the companion and a local skin is loaded, build a new RenderInfo
     * using the local skin. Otherwise return null (use the base).
     */
    @Unique
    private PlayerSkinRenderCache.RenderInfo companion$swap(final PlayerSkinRenderCache.RenderInfo base) {
        if (base == null || base.gameProfile() == null || base.gameProfile().id() == null) {
            return null;
        }
        final UUID uuid = base.gameProfile().id();
        final UUID companionUuid = LocalSkinTexture.getCompanionUuid();
        COMPANION_SKIN_LOGGER.debug("swap check: profile uuid={}, companion uuid={}, localSkinLoaded={}",
            uuid, companionUuid, LocalSkinTexture.isLoaded());
        if (companionUuid == null || !companionUuid.equals(uuid)) {
            return null; // Not the companion — use the base skin.
        }
        final PlayerSkin localSkin = LocalSkinTexture.getCachedSkin();
        if (localSkin == null) {
            COMPANION_SKIN_LOGGER.warn("Companion matched but no local skin loaded!");
            return null; // No local skin loaded — use the base.
        }
        // Build a new RenderInfo with the local skin, using this cache instance.
        final PlayerSkinRenderCache self = (PlayerSkinRenderCache) (Object) this;
        COMPANION_SKIN_LOGGER.info("SWAPPING companion skin to local texture (uuid={})", uuid);
        return self.new RenderInfo(base.gameProfile(), localSkin, PlayerSkin.Patch.EMPTY);
    }
}