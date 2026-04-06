plugins {
    id("mod-platform")
    id("net.fabricmc.fabric-loom")
}

platform {
    loader = "fabric"
    dependencies {
        required("fabricloader") {
            versionRange.set(">=${libs.fabric.loader.get().version}")
        }
    }
}

loom {
    fabricModJsonPath = rootProject.file("src/main/resources/fabric.mod.json")
    accessWidenerPath = rootProject.file("src/main/resources/aw/${stonecutter.current.version}.accesswidener")

    runs {
        named("client") {
            client()
            ideConfigGenerated(true)
            runDir = "run/"
            environment = "client"
            programArgs("--username=Dev")
            configName = "Fabric Client"
        }

        named("server") {
            server()
            ideConfigGenerated(true)
            runDir = "run/"
            environment = "server"
            configName = "Fabric Server"
        }
    }
}

fabricApi {
    configureDataGeneration {
        outputDirectory = file("$rootDir/versions/datagen/${stonecutter.current.version.split("-")[0]}/src/main/generated")
        client = true
    }
}

repositories {
    mavenCentral()
    strictMaven("https://maven.terraformersmc.com/", "com.terraformersmc") { name = "TerraformersMC" }
    strictMaven("https://api.modrinth.com/maven", "maven.modrinth") { name = "Modrinth" }
}

dependencies {
    minecraft("com.mojang:minecraft:${prop("deps.minecraft")}")
    implementation(libs.fabric.loader)
    fletchingAuto(project)

    implementation(libs.kotlin.stdlib)
    include(libs.kotlin.stdlib)
    implementation(libs.kotlin.reflect)
    include(libs.kotlin.reflect)
    implementation(libs.kotlinx.coroutines.core)
    include(libs.kotlinx.coroutines.core)

    implementation(libs.moulberry.mixinconstraints)
    include(libs.moulberry.mixinconstraints)
}

apply(from = rootDir.resolve("rust.gradle.kts"))
