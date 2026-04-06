package dev.mvs.twentytwentyvision.event

import dev.mvs.twentytwentyvision.TwentyTwentyVision
import net.minecraft.server.level.ServerPlayer

object ExampleEventHandler {
    @JvmStatic
    fun onPlayerHurt(player: ServerPlayer) {
        TwentyTwentyVision.LOGGER.info("{} took damage.", player.displayName.string)
    }
}
