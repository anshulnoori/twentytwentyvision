package dev.mvs.twentytwentyvision.platform.neoforge

//? neoforge {

import dev.mvs.twentytwentyvision.TwentyTwentyVision
import net.neoforged.fml.common.Mod

@Mod(TwentyTwentyVision.MOD_ID)
class NeoforgeEntrypoint {
    init {
        TwentyTwentyVision.onInitialize()
    }
}

//?}
