package com.example.companion;

import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;

@Mod(CompanionMod.MODID)
public final class CompanionMod {
    public static final String MODID = "companion";
    private static final Logger LOGGER = LogUtils.getLogger();

    public CompanionMod(final FMLJavaModLoadingContext context) {
        // Register the Forge config so it shows up in the in-game mod settings GUI (title screen →
        // Mods → Companion → Config) and is editable there.
        CompanionConfig.register(context.getContainer());

        // Client-only setup (config screen + renderers). Isolated in ClientModInit so this shared
        // constructor never references client classes (e.g. Screen) that the dedicated-server dist
        // cleaner would reject. The dist check below is the only client reference here.
        if (net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT) {
            com.example.companion.client.ClientModInit.init(context);
        }

        // Network channel for companion speech (server -> client bubbles). Registered on both sides.
        com.example.companion.network.CompanionSpeechPacket.register();

        CompanionManager.register(context);
        LOGGER.info("Companion mod loaded");
    }
}