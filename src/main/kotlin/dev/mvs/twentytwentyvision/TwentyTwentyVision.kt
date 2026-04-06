package dev.mvs.twentytwentyvision

import dev.mvs.twentytwentyvision.platform.Platform
import org.slf4j.Logger
import org.slf4j.LoggerFactory

//? fabric {
/*import dev.mvs.twentytwentyvision.platform.fabric.FabricPlatform
*///?} neoforge {
import dev.mvs.twentytwentyvision.platform.neoforge.NeoforgePlatform

//?}

@Suppress("LoggingSimilarMessage")
object TwentyTwentyVision {
    const val MOD_ID: String = "twentytwentyvision"
    const val MOD_VERSION: String = "0.1.0-alpha.1"
    const val MOD_FRIENDLY_NAME: String = "20/20 Vision"
    val LOGGER: Logger = LoggerFactory.getLogger(MOD_ID)

    private val PLATFORM: Platform = createPlatformInstance()

    fun onInitialize() {
        LOGGER.info("Initializing {} on {}", MOD_ID, xplat().loader())
        LOGGER.debug("{}: { version: {}; friendly_name: {} }", MOD_ID, MOD_VERSION, MOD_FRIENDLY_NAME)
    }

    fun onInitializeClient() {
        LOGGER.info("Initializing {} Client on {}", MOD_ID, xplat().loader())
        LOGGER.debug("{}: { version: {}; friendly_name: {} }", MOD_ID, MOD_VERSION, MOD_FRIENDLY_NAME)
    }

    @JvmStatic
    fun xplat(): Platform = PLATFORM

    private fun createPlatformInstance(): Platform =
        //? fabric {
        /*FabricPlatform()
    *///?} neoforge {
    NeoforgePlatform()
     
    //?}
}
