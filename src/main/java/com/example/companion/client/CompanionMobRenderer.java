package com.example.companion.client;

import com.example.companion.CompanionMob;
import java.util.Map;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.EntityType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A no-op entity renderer for the invisible CompanionMob "brain" entity.
 *
 * <p>The client's entity render dispatcher requires every entity in the world to have a renderer,
 * even invisible ones — it looks one up every frame while extracting visible entities and crashes
 * with a null renderer if none is registered. The CompanionMob is never meant to be seen (the
 * linked Mannequin is the visible "face"), so this renderer simply reports that it should not
 * render.</p>
 */
public final class CompanionMobRenderer extends EntityRenderer<CompanionMob, EntityRenderState> {

    private static final Logger LOGGER = LoggerFactory.getLogger(CompanionMobRenderer.class);
    private static boolean registered = false;

    /**
     * Subscribes to Forge's AddLayers event and registers the no-op CompanionMob renderer. Forge
     * 26.4 builds the entity-renderer map as an immutable map and exposes no public registration
     * hook, so we reflectively swap the EntityRenderDispatcher's (non-final) renderers field for a
     * mutable copy that also contains our renderer. This runs on every renderer gather (including
     * resource reloads), so the registration survives reloads. Must be called once from the client
     * mod constructor.
     */
    public static void init() {
        if (registered) {
            return;
        }
        registered = true;
        net.minecraftforge.client.event.EntityRenderersEvent.AddLayers.BUS.addListener(event -> {
            try {
                final EntityType<CompanionMob> companionMobType = com.example.companion.CompanionManager.companionMobTypeOrNull();
                if (companionMobType == null) {
                    return;
                }
                final net.minecraft.client.renderer.entity.EntityRenderDispatcher dispatcher =
                    net.minecraft.client.Minecraft.getInstance().getEntityRenderDispatcher();
                final java.lang.reflect.Field field =
                    net.minecraft.client.renderer.entity.EntityRenderDispatcher.class.getDeclaredField("renderers");
                field.setAccessible(true);
                @SuppressWarnings("unchecked")
                final Map<EntityType<?>, EntityRenderer<?, ?>> current =
                    (Map<EntityType<?>, EntityRenderer<?, ?>>) field.get(dispatcher);
                final Map<EntityType<?>, EntityRenderer<?, ?>> updated = new java.util.HashMap<>(current);
                updated.put(companionMobType, new CompanionMobRenderer(event.getContext()));
                field.set(dispatcher, updated);
                LOGGER.info("Registered no-op CompanionMob entity renderer");
            } catch (final ReflectiveOperationException e) {
                LOGGER.error("Failed to register CompanionMob entity renderer", e);
            }
        });
    }

    public CompanionMobRenderer(final EntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    public EntityRenderState createRenderState() {
        return new EntityRenderState();
    }

    @Override
    public boolean shouldRender(final CompanionMob entity, final Frustum frustum,
                                final double x, final double y, final double z, final float delta) {
        // The CompanionMob is invisible; never render it.
        return false;
    }
}