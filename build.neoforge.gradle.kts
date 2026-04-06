plugins {
    id("mod-platform")
    id("net.neoforged.moddev")
}

platform {
    loader = "neoforge"
    dependencies {
        required("neoforge") {
            forgeVersionRange.set("[${requireProp("deps.neoforge").substringBefore("-")},)")
        }
    }
}

neoForge {
    version = requireProp("deps.neoforge")
    validateAccessTransformers = true

    runs {
        register("client") {
            client()
            gameDirectory = file("run/")
            ideName = "NeoForge Client (${stonecutter.active?.version})"
            programArgument("--username=Dev")
        }
        register("server") {
            server()
            gameDirectory = file("run/")
            ideName = "NeoForge Server (${stonecutter.active?.version})"
        }
    }

    mods {
        register(requireProp("mod.id")) {
            sourceSet(sourceSets["main"])
        }
    }

    sourceSets["main"].resources.srcDir(
        "$rootDir/versions/datagen/${stonecutter.current.version.split("-")[0]}/src/main/generated",
    )
}

repositories {
    mavenCentral()
    strictMaven("https://api.modrinth.com/maven", "maven.modrinth") { name = "Modrinth" }
}

apply(from = rootDir.resolve("rust.gradle.kts"))

dependencies {
    fletchingAuto(project)

    implementation(libs.kotlin.stdlib)
    jarJar(libs.kotlin.stdlib)
    implementation(libs.kotlin.reflect)
    jarJar(libs.kotlin.reflect)
    implementation(libs.kotlinx.coroutines.core)
    jarJar(libs.kotlinx.coroutines.core)
}

tasks.named("createMinecraftArtifacts") {
    dependsOn(tasks.named("stonecutterGenerate"))
}
