package dev.mvs.twentytwentyvision.platform.fabric

//? fabric {

/*import dev.mvs.twentytwentyvision.platform.Platform
import net.fabricmc.loader.api.FabricLoader

class FabricPlatform : Platform {
    override fun isModLoaded(modId: String): Boolean = FabricLoader.getInstance().isModLoaded(modId)

    override fun loader(): Platform.ModLoader = Platform.ModLoader.FABRIC

    override fun mcVersion(): String = FabricLoader.getInstance().rawGameVersion

    override fun isDevelopmentEnvironment(): Boolean = FabricLoader.getInstance().isDevelopmentEnvironment
}
*///?}
