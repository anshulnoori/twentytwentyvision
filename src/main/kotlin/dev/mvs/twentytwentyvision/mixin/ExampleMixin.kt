package dev.mvs.twentytwentyvision.mixin

import dev.kikugie.fletching_table.annotation.MixinEnvironment
import dev.mvs.twentytwentyvision.TwentyTwentyVision
import net.minecraft.server.MinecraftServer
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(MinecraftServer::class)
@MixinEnvironment(type = MixinEnvironment.Env.MAIN)
class ExampleMixin {
    @Inject(method = ["loadLevel"], at = [At("RETURN")])
    private fun afterLoadLevel(ci: CallbackInfo) {
        TwentyTwentyVision.LOGGER.info("Level Loaded!")
    }
}
