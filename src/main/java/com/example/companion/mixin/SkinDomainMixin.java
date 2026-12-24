package com.example.companion.mixin;

import com.mojang.authlib.services.MinecraftServicesDiscoveryService;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Allows the companion's loopback skin server URL to be accepted by MC's skin system.
 *
 * <p>MC's skin pipeline only trusts texture URLs from Mojang's domain
 * ({@code textures.minecraft.net}); it rejects localhost/loopback URLs as a security measure. The
 * companion serves its custom skin ({@code config/companion/skin.png}) over a tight loopback-only
 * HTTP server, but MC refuses to fetch from it. This mixin tells MC to <b>also</b> trust the
 * companion's loopback skin server URL, so offline local skins load.</p>
 *
 * <p>This is tightly scoped: it only allows the specific loopback host the companion's skin server
 * uses ({@code http://127.0.0.1:}), and only for the skin-domain check. Nothing else is affected,
 * and the server is loopback-only (nothing external can reach it).</p>
 */
@Mixin(MinecraftServicesDiscoveryService.class)
public abstract class SkinDomainMixin {

    /**
     * If the URL is the companion's loopback skin server, allow it (return true) even though it's
     * not a Mojang domain. Otherwise, leave MC's original decision untouched.
     */
    @Inject(method = "isAllowedTextureDomain", at = @At("RETURN"), cancellable = true)
    private void companion$allowLoopbackSkin(String url, CallbackInfoReturnable<Boolean> cir) {
        if (url != null && url.startsWith("http://127.0.0.1:")) {
            cir.setReturnValue(true);
        }
    }
}