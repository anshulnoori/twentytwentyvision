package dev.mvs.twentytwentyvision.platform.neoforge

//? neoforge {

import dev.mvs.twentytwentyvision.event.ExampleEventHandler
import net.minecraft.server.level.ServerPlayer
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent

@EventBusSubscriber
object NeoforgeEventSubscriber {
    @SubscribeEvent
    @JvmStatic
    fun onPlayerDamage(event: LivingDamageEvent.Post) {
        if (event.entity is ServerPlayer && event.newDamage > 0) {
            val player = event.entity as ServerPlayer
            ExampleEventHandler.onPlayerHurt(player)
        }
    }
}

//?}
