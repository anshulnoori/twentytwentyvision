@file:Suppress("unused", "DuplicatedCode")

import dev.kikugie.fletching_table.extension.FletchingTableExtension
import dev.kikugie.fletching_table.extension.dependency.FTDependenciesExtension
import dev.kikugie.stonecutter.build.StonecutterBuildExtension
import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import me.modmuss50.mpp.ModPublishExtension
import me.modmuss50.mpp.ReleaseType
import org.gradle.api.JavaVersion
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.dsl.RepositoryHandler
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Copy
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.internal.extensions.stdlib.toDefaultLowerCase
import org.gradle.jvm.tasks.Jar
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.create
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.the
import org.gradle.kotlin.dsl.withType
import org.gradle.language.jvm.tasks.ProcessResources
import org.gradle.plugins.ide.idea.model.IdeaModel
import java.io.File
import java.util.Locale
import javax.inject.Inject

private const val MIN_SUPPORTED_VERSION = "26.2"

fun Project.prop(name: String): String = (findProperty(name) ?: "") as String

fun Project.requireProp(name: String): String = prop(name).ifEmpty { error("Required Gradle property '$name' is not set or is empty.") }

fun Project.env(variable: String): String? = providers.environmentVariable(variable).orNull

fun Project.envTrue(variable: String): Boolean = env(variable)?.toDefaultLowerCase() == "true"

fun RepositoryHandler.strictMaven(
    url: String,
    vararg groups: String,
    configure: MavenArtifactRepository.() -> Unit = {},
) = exclusiveContent {
    forRepository {
        maven {
            setUrl(url)
            configure()
        }
    }
    filter { groups.forEach(::includeGroup) }
}

private data class RawDep(
    val slug: String,
    val category: String,
    val ranges: List<String>,
)

private fun parseRanges(value: Any?): List<String> = parseStringListProperty(value)

private fun normalizeSide(value: String?): String =

    when (value?.trim()?.lowercase(Locale.ROOT)) {
        null, "", "*", "both" -> "BOTH"
        "client" -> "CLIENT"
        "server" -> "SERVER"
        else -> value.trim().uppercase(Locale.ROOT)
    }

private fun escapeJson(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

private fun escapeToml(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

private fun depConfig(
    loader: String,
    category: String,
): String? =
    when (category) {
        "required", "optional" -> "implementation"
        "suggests" -> "runtimeOnly"
        "embeds" -> if (loader == "fabric") "include" else "jarJar"
        else -> null
    }

private fun isTrueFlag(value: String?): Boolean =
    when (value?.trim()?.lowercase(Locale.ROOT)) {
        "1",
        "true",
        "yes",
        "on",
        -> true

        else -> false
    }

private fun whenNotNull(
    stringProp: Property<String>,
    action: (String) -> Unit,
) {
    if (!stringProp.orNull.isNullOrBlank()) action(stringProp.get())
}

fun org.gradle.api.artifacts.dsl.DependencyHandler.fletchingAuto(project: Project) {
    val platformExt = project.extensions.getByType(ModPlatformExtension::class.java)
    val stonecutter = project.extensions.getByType(StonecutterBuildExtension::class.java)
    val fletchingTable = (this as ExtensionAware).extensions.getByType(FTDependenciesExtension::class.java)
    val loader = platformExt.loader.get()

    fun addIfPresent(
        configuration: String,
        dependencyNotation: Any,
    ) {
        if (project.configurations.findByName(configuration) != null) {
            add(configuration, dependencyNotation)
        }
    }

    val rawDeps =
        listOf("required", "optional", "suggests", "incompatible", "conflicts", "embeds").flatMap { category ->
            project.properties.entries
                .filter { it.key.startsWith("deps.$category.") }
                .mapNotNull { (key, rawValue) ->
                    val slug = key.removePrefix("deps.$category.")
                    if (slug.isBlank()) null else RawDep(slug, category, parseRanges(rawValue))
                }
        }

    rawDeps.forEach { dep ->
        val slug = dep.slug
        val versionRange = dep.ranges.firstOrNull() ?: "*"

        platformExt.dependencies {
            val dependency = when (dep.category) {
                "required" -> required(slug) {}
                "optional" -> optional(slug) {}
                "suggests" -> runtime(slug) {}
                "incompatible" -> incompatible(slug) {}
                "conflicts" -> conflicts(slug) {}
                "embeds" -> embeds(slug) {}
                else -> error("Unknown dependency category: ${dep.category}")
            }
            dependency.slug(slug)
            dependency.versionRange.set(versionRange)
            dependency.versionRanges.set(dep.ranges)
        }

        depConfig(loader, dep.category)?.let { config ->
            val mcVersion = project.prop("deps.minecraft").ifBlank { stonecutter.current.version }
            if (versionRange == "*") {
                addIfPresent(config, fletchingTable.modrinth(slug, mcVersion, loader))
            } else {
                addIfPresent(config, fletchingTable.modrinth(slug, mcVersion, loader) {
                    constraint { stonecutter.eval(it.version, versionRange) }
                })
            }
        }
    }
}

private fun buildFabricDependenciesBlock(deps: DependenciesConfig): String {
    fun formatRanges(dependency: Dependency): String {
        val ranges =
            dependency.versionRanges.orNull
                .orEmpty()
                .filter(String::isNotBlank)
        return when {
            ranges.size > 1 -> ranges.joinToString(prefix = "[", postfix = "]", separator = ", ") { "\"${escapeJson(it)}\"" }
            ranges.size == 1 -> "\"${escapeJson(ranges.single())}\""
            else -> "\"${escapeJson(dependency.versionRange.get())}\""
        }
    }

    fun formatGroup(
        name: String,
        container: NamedDomainObjectContainer<Dependency>,
    ): String? {
        if (container.isEmpty()) return null
        val entries = container.joinToString(",\n    ") { "\"${escapeJson(it.modid.get())}\": ${formatRanges(it)}" }
        return "\n  \"$name\": {\n    $entries\n  }"
    }

    val groups =
        listOfNotNull(
            formatGroup("depends", deps.required),
            formatGroup("recommends", deps.optional),
            formatGroup("suggests", deps.runtime),
            formatGroup("breaks", deps.incompatible),
            formatGroup("conflicts", deps.conflicts),
        )

    return if (groups.isEmpty()) "" else ",${groups.joinToString(",")}"
}

private fun buildFabricDependenciesMap(deps: DependenciesConfig): Map<String, Map<String, Any>> {
    fun formatRanges(dependency: Dependency): Any {
        val ranges =
            dependency.versionRanges.orNull
                .orEmpty()
                .filter(String::isNotBlank)
        return when {
            ranges.size > 1 -> ranges
            ranges.size == 1 -> ranges.single()
            else -> dependency.versionRange.get()
        }
    }

    fun formatGroup(container: NamedDomainObjectContainer<Dependency>): Map<String, Any> =
        container.associate { it.modid.get() to formatRanges(it) }

    return buildMap {
        if (!deps.required.isEmpty()) put("depends", formatGroup(deps.required))
        if (!deps.optional.isEmpty()) put("recommends", formatGroup(deps.optional))
        if (!deps.runtime.isEmpty()) put("suggests", formatGroup(deps.runtime))
        if (!deps.incompatible.isEmpty()) put("breaks", formatGroup(deps.incompatible))
        if (!deps.conflicts.isEmpty()) put("conflicts", formatGroup(deps.conflicts))
    }
}

private fun readJsonObject(file: File): MutableMap<String, Any?> {
    val parsed = JsonSlurper().parse(file)
    require(parsed is Map<*, *>) { "Expected JSON object in ${file.path}" }
    val result = LinkedHashMap<String, Any?>()
    parsed.forEach { (key, value) ->
        if (key != null) result[key.toString()] = value
    }
    return result
}

private fun writeJsonObject(
    file: File,
    value: Map<String, Any?>,
) {
    file.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(value)) + "\n")
}

private fun buildNeoForgeDependenciesBlock(
    modId: String,
    deps: DependenciesConfig,
): String {
    fun appendGroup(
        target: StringBuilder,
        container: NamedDomainObjectContainer<Dependency>,
        type: String,
    ) {
        container.forEach { dep ->
            val ordering =
                dep.ordering.orNull
                    .orEmpty()
                    .trim()
                    .uppercase(Locale.ROOT)
            val reason =
                dep.reason.orNull
                    .orEmpty()
                    .trim()
            val referralUrl =
                dep.referralUrl.orNull
                    .orEmpty()
                    .trim()

            target.appendLine("[[dependencies.$modId]]")
            target.appendLine("modId = \"${escapeToml(dep.modid.get())}\"")
            target.appendLine("type = \"$type\"")
            target.appendLine("versionRange = \"${escapeToml(dep.forgeVersionRange.get())}\"")
            target.appendLine("side = \"${normalizeSide(dep.environment.orNull)}\"")
            if (ordering.isNotEmpty() && ordering != "NONE") target.appendLine("ordering = \"$ordering\"")
            if (reason.isNotEmpty()) target.appendLine("reason = \"${escapeToml(reason)}\"")
            if (referralUrl.isNotEmpty()) target.appendLine("referralUrl = \"${escapeToml(referralUrl)}\"")
            target.appendLine()
        }
    }

    return buildString {
        appendGroup(this, deps.required, "required")
        appendGroup(this, deps.optional, "optional")
        appendGroup(this, deps.runtime, "optional")
        appendGroup(this, deps.incompatible, "incompatible")
        appendGroup(this, deps.conflicts, "discouraged")
    }.trimEnd()
}

private fun parseStringListProperty(value: Any?): List<String> =
    when (value) {
        null -> emptyList()
        is Iterable<*> -> value.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
        is Array<*> -> value.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
        else -> {
            val text = value.toString().trim()
            if (text.startsWith("[") && text.endsWith("]")) {
                text.removeSurrounding("[", "]")
                    .split(',')
                    .map { it.trim().trim('"').trim() }
                    .filter(String::isNotEmpty)
            } else {
                text.split(',').map { it.trim() }.filter(String::isNotEmpty)
            }
        }
    }

abstract class ModPlatformPlugin
    @Inject
    constructor() : Plugin<Project> {
        override fun apply(project: Project) =
            with(project) {
                val inferredLoader = buildFile.name.substringAfter('.').removeSuffix(".gradle.kts")

                val extension =
                    extensions.create("platform", ModPlatformExtension::class.java).apply {
                        loader.convention(inferredLoader)
                        jarTask.convention("jar")
                        sourcesJarTask.convention("sourcesJar")
                    }

                listOf("org.jetbrains.kotlin.jvm", "com.google.devtools.ksp", "dev.kikugie.fletching-table")
                    .forEach { apply(mapOf("plugin" to it)) }

                afterEvaluate {
                    configureProject(extension)
                }
            }

        private fun Project.configureProject(extension: ModPlatformExtension) {
            val loader = extension.loader.get()
            val isFabric = loader == "fabric"
            val isNeoForge = loader == "neoforge"

            require(isFabric || isNeoForge) { "Unsupported loader '$loader'. Supported loaders: fabric, neoforge." }

            val modId = requireProp("mod.id")
            val modVersion = requireProp("mod.version")
            val channelTag = prop("mod.channel_tag")
            val mcVersion = requireProp("deps.minecraft")

            val stonecutter = extensions.getByType(StonecutterBuildExtension::class.java)
            require(stonecutter.eval(stonecutter.current.version, ">=$MIN_SUPPORTED_VERSION")) {
                "Minecraft ${stonecutter.current.version} is unsupported. Minimum supported version is $MIN_SUPPORTED_VERSION."
            }

            listOf("java", "me.modmuss50.mod-publish-plugin", "idea").forEach { apply(mapOf("plugin" to it)) }

            version = "$modVersion$channelTag+$mcVersion-$loader"
            extension.requiredJava.set(JavaVersion.VERSION_25)

            if (isFabric) {
                extension.dependencies {
                    required("java") { versionRange.set(">=${extension.requiredJava.get().majorVersion}") }
                }
            }

            extension.dependencies {
                required("minecraft") {
                    if (isNeoForge) {
                        forgeVersionRange.set(getRelaxedMinecraftRange(isNeoForge = true))
                    } else {
                        versionRange.set(getRelaxedMinecraftRange(isNeoForge = false))
                    }
                }
            }

            configureFletchingTable(loader, stonecutter.current.version)
            configureJarTask(modId)
            configureIdea()
            configureProcessResources(
                isFabric,
                isNeoForge,
                modId,
                "$modVersion$channelTag",
                stonecutter.current.version,
                extension,
                extension.requiredJava.get(),
            )
            configureJava(extension.requiredJava.get())
            registerBuildAndCollectTask(extension, "$modVersion$channelTag")
            configurePublishing(extension, loader, stonecutter, "$modVersion$channelTag", channelTag, version.toString())
        }

        private fun Project.configureJarTask(modId: String) {
            tasks.withType<Jar>().configureEach {
                archiveBaseName.set(modId)
            }
        }

        private fun Project.configureProcessResources(
            isFabric: Boolean,
            isNeoForge: Boolean,
            modId: String,
            modVersion: String,
            mcVersion: String,
            extension: ModPlatformExtension,
            requiredJava: JavaVersion,
        ) {
            tasks.named<ProcessResources>("processResources") {
                dependsOn(tasks.named("stonecutterGenerate"))
                dependsOn("kspKotlin")

                var contributors = prop("mod.contributors")
                var authors = prop("mod.authors")
                val issuesUrl = prop("mod.issues_url").ifBlank { "${requireProp("mod.sources_url")}/issues" }

                if (isFabric) {
                    contributors = contributors.replace(", ", "\", \"")
                    authors = authors.replace(", ", "\", \"")
                }

                val dependencies =
                    if (isFabric) {
                        ""
                    } else {
                        buildNeoForgeDependenciesBlock(modId, extension.dependencies).let { if (it.isEmpty()) "" else "\n$it" }
                    }

                val fabricDependencyMetadata = if (isFabric) buildFabricDependenciesMap(extension.dependencies) else emptyMap()

                val props =
                    mapOf(
                        "version" to modVersion,
                        "minecraft" to mcVersion,
                        "id" to modId,
                        "name" to requireProp("mod.name"),
                        "group" to requireProp("mod.group"),
                        "authors" to authors,
                        "contributors" to contributors,
                        "license" to requireProp("mod.license"),
                        "description" to requireProp("mod.description"),
                        "issues_url" to issuesUrl,
                        "homepage_url" to prop("mod.homepage_url"),
                        "sources_url" to requireProp("mod.sources_url"),
                        "discord_url" to prop("mod.discord_url"),
                        "dependencies" to dependencies,
                        "java" to "JAVA_${requiredJava.majorVersion}",
                    )

                filesMatching("*.mixins.json") { expand(props) }

                when {
                    isFabric -> {
                        filesMatching("fabric.mod.json") { expand(props) }
                        exclude("META-INF/mods.toml", "META-INF/neoforge.mods.toml", "aw/*.cfg", ".cache", "pack.mcmeta")
                    }

                    isNeoForge -> {
                        filesMatching("META-INF/neoforge.mods.toml") { expand(props) }
                        exclude("META-INF/mods.toml", "fabric.mod.json", "aw/*.accesswidener", ".cache", "pack.mcmeta")
                    }
                }

                if (isFabric) {
                    doLast {
                        val fabricModJson = destinationDir.resolve("fabric.mod.json")
                        if (!fabricModJson.exists()) return@doLast

                        val json = readJsonObject(fabricModJson)
                        listOf("depends", "recommends", "suggests", "breaks", "conflicts").forEach(json::remove)
                        json.putAll(fabricDependencyMetadata)
                        writeJsonObject(fabricModJson, json)
                    }
                }
            }
        }

        private fun Project.configureJava(requiredJava: JavaVersion) {
            extensions.configure<JavaPluginExtension>("java") {
                withSourcesJar()
                withJavadocJar()
                sourceCompatibility = requiredJava
                targetCompatibility = requiredJava
            }
        }

        private fun Project.configureIdea() {
            extensions.configure<IdeaModel>("idea") {
                module {
                    isDownloadJavadoc = true
                    isDownloadSources = true
                }
            }
        }

        private fun Project.configureFletchingTable(
            loader: String,
            stonecutterVersion: String,
        ) {
            extensions.configure<FletchingTableExtension> {
                mixins.create("main").apply {
                    mixin("default", "${prop("mod.id")}.mixins.json")
                    automatic.set(false)
                }

                if (loader == "neoforge") {
                    accessConverter.register(project.the<SourceSetContainer>().getByName("main")) {
                        add("aw/$stonecutterVersion.accesswidener", "META-INF/accesstransformer.cfg")
                    }
                }
            }
        }

        private fun Project.registerBuildAndCollectTask(
            extension: ModPlatformExtension,
            modVersion: String,
        ) {
            tasks.register<Copy>("buildAndCollect") {
                group = "build"
                from(
                    tasks.named(extension.jarTask.get()),
                    tasks.named(extension.sourcesJarTask.get()),
                    tasks.named("javadocJar").get(),
                )
                into(rootProject.layout.buildDirectory.file("libs/$modVersion"))
                dependsOn("build")
            }
        }

        private fun Project.configurePublishing(
            ext: ModPlatformExtension,
            loader: String,
            stonecutter: StonecutterBuildExtension,
            modVersion: String,
            channelTag: String,
            fullVersion: String,
        ) {
            val additionalVersions = parseStringListProperty(findProperty("publish.additionalVersions"))
            val releaseType = ReleaseType.of(channelTag.substringAfter('-').substringBefore('.').ifEmpty { "stable" })

            extensions.configure<ModPublishExtension>("publishMods") {
                val mrStaging = envTrue("TEST_PUBLISHING_WITH_MR_STAGING")
                val modrinthAccessToken = env("MODRINTH_API_TOKEN")
                val curseforgeAccessToken = env("CURSEFORGE_API_TOKEN")
                if (!envTrue("ENABLE_PUBLISHING")) {
                    dryRun.set(true)
                }

                val jarTask = tasks.named(ext.jarTask.get()).map { it as Jar }
                val srcJarTask = tasks.named(ext.sourcesJarTask.get()).map { it as Jar }
                val currentVersion = stonecutter.current.version
                val deps = ext.dependencies

                file.set(jarTask.flatMap(Jar::getArchiveFile))
                additionalFiles.from(srcJarTask.flatMap(Jar::getArchiveFile))
                type.set(releaseType)
                version.set(fullVersion)
                changelog.set(rootProject.providers.fileContents(rootProject.layout.projectDirectory.file("CHANGELOG.md")).asText)
                modLoaders.add(loader)
                displayName.set("${requireProp("mod.name")} $modVersion ${loader.replaceFirstChar(Char::titlecase)} $currentVersion")

                setupModrinth(deps, currentVersion, additionalVersions, mrStaging, modrinthAccessToken)
                if (!mrStaging) setupCurseforge(deps, currentVersion, additionalVersions, curseforgeAccessToken)
            }
        }

        private fun configurePublishDependencies(
            deps: DependenciesConfig,
            idAccessor: (Dependency) -> Property<String>,
            requires: (String) -> Unit,
            optional: (String) -> Unit,
            incompatible: (String) -> Unit,
            embeds: (String) -> Unit,
        ) {
            deps.required.forEach { dep -> whenNotNull(idAccessor(dep)) { requires(it) } }
            deps.runtime.forEach { dep -> whenNotNull(idAccessor(dep)) { optional(it) } }
            deps.optional.forEach { dep -> whenNotNull(idAccessor(dep)) { optional(it) } }
            deps.incompatible.forEach { dep -> whenNotNull(idAccessor(dep)) { incompatible(it) } }
            deps.conflicts.forEach { dep -> whenNotNull(idAccessor(dep)) { incompatible(it) } }
            deps.embeds.forEach { dep -> whenNotNull(idAccessor(dep)) { embeds(it) } }
        }

        private fun ModPublishExtension.setupModrinth(
            deps: DependenciesConfig,
            currentVersion: String,
            additionalVersions: List<String>,
            staging: Boolean,
            accessToken: String?,
        ) = modrinth {
            if (staging) apiEndpoint.set("https://staging-api.modrinth.com/v2")
            projectId.set(project.prop("publish.modrinth"))
            this.accessToken.set(accessToken)
            minecraftVersions.addAll(listOf(currentVersion) + additionalVersions)

            if (!staging) {
                configurePublishDependencies(
                    deps,
                    { it.modrinth },
                    ::requires,
                    ::optional,
                    ::incompatible,
                    ::embeds,
                )
            }
        }

        private fun ModPublishExtension.setupCurseforge(
            deps: DependenciesConfig,
            currentVersion: String,
            additionalVersions: List<String>,
            accessToken: String?,
        ) = curseforge {
            projectId.set(project.prop("publish.curseforge"))
            this.accessToken.set(accessToken)
            minecraftVersions.addAll(listOf(currentVersion) + additionalVersions)

            configurePublishDependencies(
                deps,
                { it.curseforge },
                ::requires,
                ::optional,
                ::incompatible,
                ::embeds,
            )
        }

        private fun Project.getRelaxedMinecraftRange(isNeoForge: Boolean): String {
            val mcVersion = requireProp("deps.minecraft")
            val additionalVersions = parseStringListProperty(findProperty("publish.additionalVersions"))

            val versions = (listOf(mcVersion) + additionalVersions)
                .map { it.substringBefore("-") }

            val minVersion = versions.minOrNull() ?: mcVersion.substringBefore("-")
            val hasSnapshot = (listOf(mcVersion) + additionalVersions).any { it.contains("-") }
            val suffix = if (hasSnapshot) "-alpha.0" else ""

            return if (isNeoForge) {
                "[$minVersion$suffix,)"
            } else {
                ">=$minVersion$suffix"
            }
        }
    }
