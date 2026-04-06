package dev.mvs.twentytwentyvision.platform.fabric

//? fabric {
/*import net.fabricmc.loader.api.LanguageAdapter
import net.fabricmc.loader.api.LanguageAdapterException
import net.fabricmc.loader.api.ModContainer
import java.lang.invoke.MethodHandleProxies
import java.lang.invoke.MethodHandles
import kotlin.reflect.KProperty1
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.declaredMemberProperties
import kotlin.reflect.full.isSuperclassOf
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.jvm.javaMethod
import kotlin.reflect.jvm.jvmErasure

class InternalKotlinAdapter : LanguageAdapter {
    override fun <T : Any> create(mod: ModContainer, value: String, type: Class<T>): T {
        val parts = value.split("::")
        val className = parts[0]

        val clazz = try {
            Class.forName(className)
        } catch (e: ClassNotFoundException) {
            throw LanguageAdapterException("Could not find class $className", e)
        }
        val kClass = clazz.kotlin

        return when (parts.size) {
            1 -> {
                if (!type.isAssignableFrom(clazz)) {
                    throw LanguageAdapterException("Class $className cannot be cast to ${type.name}")
                }
                @Suppress("UNCHECKED_CAST")
                (kClass.objectInstance ?: kClass.createInstance()) as T
            }
            2 -> {
                val memberName = parts[1]
                val instance = kClass.objectInstance
                    ?: throw LanguageAdapterException("Method/Field references require a Kotlin 'object' or 'companion object': $value")

                kClass.declaredMemberProperties.find { it.name == memberName }?.let { property ->
                    if (!type.kotlin.isSuperclassOf(property.returnType.jvmErasure)) {
                        throw LanguageAdapterException("Property $value cannot be cast to ${type.name}")
                    }
                    @Suppress("UNCHECKED_CAST")
                    return (property as KProperty1<Any, *>).get(instance) as T
                }

                if (!type.isInterface) {
                    throw LanguageAdapterException("Cannot proxy method $value to non-interface type ${type.name}")
                }

                val method = kClass.memberFunctions.find { it.name == memberName }
                    ?: throw LanguageAdapterException("Could not find member $memberName in $className")

                try {
                    val handle = MethodHandles.lookup()
                        .unreflect(method.javaMethod)
                        .bindTo(instance)
                    return MethodHandleProxies.asInterfaceInstance(type, handle)
                } catch (e: Exception) {
                    throw LanguageAdapterException("Failed to create method handle for $value", e)
                }
            }
            else -> throw LanguageAdapterException("Invalid handle format: $value. Use 'package.Class' or 'package.Class::member'")
        }
    }
}
*///?}
