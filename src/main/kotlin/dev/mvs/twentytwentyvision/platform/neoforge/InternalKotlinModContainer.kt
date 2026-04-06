package dev.mvs.twentytwentyvision.platform.neoforge

//? neoforge {
import net.neoforged.bus.api.BusBuilder
import net.neoforged.bus.api.IEventBus
import net.neoforged.fml.ModContainer
import net.neoforged.fml.event.IModBusEvent
import net.neoforged.neoforgespi.language.IModInfo

class InternalKotlinModContainer(
    info: IModInfo,
    entrypoints: List<String>,
    gameLayer: ModuleLayer
) : ModContainer(info) {
    private val eventBus: IEventBus = BusBuilder.builder().markerType(IModBusEvent::class.java).build()
    private val modClasses = entrypoints.map { Class.forName(gameLayer.findModule(info.owningFile.file.id).get(), it) }
    private var modInstance: Any? = null

    override fun getEventBus() = eventBus

    override fun constructMod() {
        for (modClass in modClasses) {
            val kotlinClass = modClass.kotlin
            modInstance = kotlinClass.objectInstance ?: run {
                val constructor = modClass.constructors.first()
                val args = constructor.parameterTypes.map { type ->
                    when (type) {
                        IEventBus::class.java -> eventBus
                        ModContainer::class.java -> this
                        else -> throw IllegalArgumentException("Unknown arg $type")
                    }
                }.toTypedArray()
                constructor.newInstance(*args)
            }
        }
    }
}
//?}
