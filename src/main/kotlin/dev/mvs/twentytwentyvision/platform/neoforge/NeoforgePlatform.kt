package dev.mvs.twentytwentyvision.platform.neoforge

//? neoforge {

import dev.mvs.twentytwentyvision.platform.Platform
import net.neoforged.fml.ModList
import net.neoforged.fml.loading.FMLLoader
import net.neoforged.fml.loading.VersionInfo

class NeoforgePlatform : Platform {
    override fun isModLoaded(modId: String): Boolean = ModList.get().isLoaded(modId)

    override fun loader(): Platform.ModLoader = Platform.ModLoader.NEOFORGE

    override fun mcVersion(): String = ""

    override fun isDevelopmentEnvironment(): Boolean = !FMLLoader/*? if > 1.21.7 {*/.getCurrent()/*?}*/.isProduction
}

//?}
