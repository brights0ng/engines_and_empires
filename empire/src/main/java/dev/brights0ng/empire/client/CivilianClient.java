// Written by Claude; civilian inventory screen, fishing bobber renderer, and cast fishing-rod property added by Gemini.
package dev.brights0ng.empire.client;

import dev.brights0ng.empire.Empire;
import dev.brights0ng.empire.EmpireContent;
import dev.brights0ng.empire.civilian.CivilianEntity;
import dev.brights0ng.empire.civilian.CivilianSpeechStore;
import net.minecraft.client.renderer.item.ItemProperties;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.FishingRodItem;
import net.minecraft.world.item.Items;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

/** Client registration for civilians: renderers, cast rod predicate, menu screen, skin library, and logout cleanup. */
@EventBusSubscriber(modid = Empire.MODID, value = Dist.CLIENT)
public final class CivilianClient {

    @SubscribeEvent
    static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(EmpireContent.CIVILIAN.get(), CivilianRenderer::new);
        event.registerEntityRenderer(EmpireContent.CIVILIAN_FISHING_BOBBER.get(), CivilianFishingHookRenderer::new);
    }

    @SubscribeEvent
    static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> ItemProperties.register(
                Items.FISHING_ROD,
                ResourceLocation.withDefaultNamespace("cast"),
                (stack, level, entity, seed) -> {
                    if (entity == null) {
                        return 0.0F;
                    }
                    boolean main = entity.getMainHandItem() == stack;
                    boolean off = entity.getOffhandItem() == stack;
                    if (entity.getMainHandItem().getItem() instanceof FishingRodItem) {
                        off = false;
                    }
                    if (!main && !off) {
                        return 0.0F;
                    }
                    if (entity instanceof Player player && player.fishing != null) {
                        return 1.0F;
                    }
                    if (entity instanceof CivilianEntity civilian && civilian.isFishingCast()) {
                        return 1.0F;
                    }
                    return 0.0F;
                }));
    }

    @SubscribeEvent
    static void onRegisterScreens(RegisterMenuScreensEvent event) {
        event.register(EmpireContent.CIVILIAN_INVENTORY_MENU.get(), CivilianInventoryScreen::new);
    }

    @SubscribeEvent
    static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(new CivilianSkinLibrary());
    }

    @SubscribeEvent
    static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        CivilianSkinCache.clear();
        CivilianSpeechStore.clear();
    }

    private CivilianClient() {
    }
}
