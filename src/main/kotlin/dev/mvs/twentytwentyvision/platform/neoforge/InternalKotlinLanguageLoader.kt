package dev.mvs.twentytwentyvision.platform.neoforge

//? neoforge {
import net.neoforged.fml.ModContainer
import net.neoforged.fml.common.Mod
import net.neoforged.neoforgespi.language.IModInfo
import net.neoforged.neoforgespi.language.IModLanguageLoader
import net.neoforged.neoforgespi.language.ModFileScanData
import org.objectweb.asm.Type

class InternalKotlinLanguageLoader : IModLanguageLoader {
    override fun name() = "internal-kotlin-loader"
    override fun version() = "1.0"

    override fun loadMod(info: IModInfo, modFileScanResults: ModFileScanData, layer: ModuleLayer): ModContainer {
        val modClasses = modFileScanResults.annotations
            .filter { it.annotationType == MOD_TYPE && info.modId == it.annotationData["value"] }
            .map { it.clazz.className }
        return InternalKotlinModContainer(info, modClasses, layer)
    }

    companion object {
        private val MOD_TYPE = Type.getType(Mod::class.java)
    }
}
//?}
