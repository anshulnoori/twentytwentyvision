package dev.mvs.twentytwentyvision.platform.neoforge

//? neoforge {

import dev.mvs.twentytwentyvision.TwentyTwentyVision
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent

@EventBusSubscriber(modid = TwentyTwentyVision.MOD_ID, value = [Dist.CLIENT])
object NeoforgeClientEventSubscriber {
    @SubscribeEvent
    @JvmStatic
    fun onClientSetup(event: FMLClientSetupEvent) {
        TwentyTwentyVision.onInitializeClient()
    }
}

//?}
