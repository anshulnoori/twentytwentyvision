@file:Suppress("unused")

import org.gradle.api.Action
import org.gradle.api.JavaVersion
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Nested
import javax.inject.Inject

abstract class ModPlatformExtension {
    abstract val requiredJava: Property<JavaVersion>
    abstract val loader: Property<String>
    abstract val jarTask: Property<String>
    abstract val sourcesJarTask: Property<String>

    @get:Nested
    abstract val dependencies: DependenciesConfig

    init {
        requiredJava.convention(JavaVersion.VERSION_25)
    }

    fun dependencies(action: Action<DependenciesConfig>) {
        action.execute(dependencies)
    }
}

abstract class DependenciesConfig
    @Inject
    constructor(
        private val objects: ObjectFactory,
    ) {
        private fun container(): NamedDomainObjectContainer<Dependency> = objects.domainObjectContainer(Dependency::class.java)

        val required: NamedDomainObjectContainer<Dependency> = container()
        val runtime: NamedDomainObjectContainer<Dependency> = container()
        val optional: NamedDomainObjectContainer<Dependency> = container()
        val incompatible: NamedDomainObjectContainer<Dependency> = container()
        val embeds: NamedDomainObjectContainer<Dependency> = container()
        val conflicts: NamedDomainObjectContainer<Dependency> = container()

        private fun upsert(
            container: NamedDomainObjectContainer<Dependency>,
            modid: String,
            action: Action<Dependency>,
        ): Dependency {
            val dependency = container.findByName(modid) ?: container.create(modid)
            action.execute(dependency)
            return dependency
        }

        fun required(
            modid: String,
            action: Action<Dependency>,
        ): Dependency = upsert(required, modid, action)

        fun runtime(
            modid: String,
            action: Action<Dependency>,
        ): Dependency = upsert(runtime, modid, action)

        fun optional(
            modid: String,
            action: Action<Dependency>,
        ): Dependency = upsert(optional, modid, action)

        fun incompatible(
            modid: String,
            action: Action<Dependency>,
        ): Dependency = upsert(incompatible, modid, action)

        fun embeds(
            modid: String,
            action: Action<Dependency>,
        ): Dependency = upsert(embeds, modid, action)

        fun conflicts(
            modid: String,
            action: Action<Dependency>,
        ): Dependency = upsert(conflicts, modid, action)
    }

abstract class Dependency
    @Inject
    constructor(
        val name: String,
    ) {
        abstract val modid: Property<String>
        abstract val modrinth: Property<String>
        abstract val curseforge: Property<String>
        abstract val versionRange: Property<String>
        abstract val versionRanges: ListProperty<String>
        abstract val forgeVersionRange: Property<String>
        abstract val environment: Property<String>
        abstract val ordering: Property<String>
        abstract val reason: Property<String>
        abstract val referralUrl: Property<String>

        init {
            modid.convention(name)
            versionRange.convention("*")
            versionRanges.convention(emptyList())
            forgeVersionRange.convention("")
            environment.convention("both")
            ordering.convention("NONE")
            reason.convention("")
            referralUrl.convention("")
        }

        fun slug(slug: String) {
            modrinth.set(slug)
            curseforge.set(slug)
        }

        fun slug(
            modrinthSlug: String? = null,
            curseforgeSlug: String? = null,
        ) {
            modrinthSlug?.let(modrinth::set)
            curseforgeSlug?.let(curseforge::set)
        }
    }
