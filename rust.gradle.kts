import org.gradle.api.tasks.SourceSetContainer

val nativeProfile: String = project.findProperty("nativeProfile")?.toString() ?: "debug"
val rustDir = project.findProperty("rust.dir")?.let { rootProject.file(it) } ?: rootProject.file("rust")

fun nativeLibName(): String {
    val os = System.getProperty("os.name").lowercase()
    return when {
        "win" in os -> "lod_ffi.dll"
        "mac" in os -> "liblod_ffi.dylib"
        else -> "liblod_ffi.so"
    }
}

fun nativeOsFolder(): String {
    val os = System.getProperty("os.name").lowercase()
    return when {
        "win" in os -> "windows"
        "mac" in os -> "macos"
        else -> "linux"
    }
}

fun nativeArchFolder(): String = System.getProperty("os.arch").lowercase()

val buildRustTask = rootProject.tasks.maybeCreate("buildRust", Exec::class.java).apply {
    workingDir(rustDir)
    val cmd = mutableListOf("cargo", "build", "-p", "lod-ffi")
    if (nativeProfile == "release") {
        cmd += "--release"
    }
    commandLine(cmd)
    // Use inputs.dir to track all rust source changes
    inputs.dir(rustDir.resolve("crates"))
    inputs.file(rustDir.resolve("Cargo.toml"))
    outputs.file(rustDir.resolve("target/$nativeProfile/${nativeLibName()}"))
}

val copyRustNative by tasks.registering(Copy::class) {
    dependsOn(buildRustTask)
    from(rustDir.resolve("target/$nativeProfile/${nativeLibName()}"))
    into(layout.buildDirectory.dir("generated/resources/main/natives/${nativeOsFolder()}-${nativeArchFolder()}"))
}

project.extensions.getByType<SourceSetContainer>().matching { it.name == "main" }.configureEach {
    resources.srcDir(layout.buildDirectory.dir("generated/resources/main"))
}

tasks.named("processResources") {
    dependsOn(copyRustNative)
}

tasks.configureEach {
    if (name == "sourcesJar") {
        dependsOn(copyRustNative)
    }
}
