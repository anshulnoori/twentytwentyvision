# 20/20 Vision — Complete Architecture Report

---

## 1. Why Voxy Is Good (And Where It Falls Short)

Before designing a replacement, you need to understand exactly what makes Voxy work and where its ceiling is.

### What Voxy Gets Right

**GPU-driven rendering.** Voxy never issues one draw call per chunk. Instead, a compute shader (`cmdgen.comp`) reads a visibility buffer and writes `VkDrawIndexedIndirectCommand` structs into a GPU buffer. The CPU then calls a single `glMultiDrawElementsIndirectCountARB` — one API call renders the entire world. This is the single biggest performance win in any modern renderer and Voxy does it correctly.

**Hierarchical LoD traversal.** Voxy's node graph is an octree-like structure where each node is a 16-byte packed `uvec4`: position+lod in xy, mesh pointer in z, child pointer in w, flags packed into the high bytes. The GPU traverses this graph in a compute shader using BFS with ping-pong queue buffers (`scratchQueueA`/`scratchQueueB`). Each iteration dispatches one compute wave, processes the current queue level, and writes the next level into the other buffer. This is elegant and avoids CPU readback during traversal.

**Hi-Z occlusion culling.** Voxy builds a 7-mip depth pyramid after each frame using subgroup arithmetic and Z-curve swizzling for cache coherency. The traversal shader samples this pyramid to reject nodes whose closest depth is behind the stored maximum — if the entire AABB of a LoD section is behind already-rendered geometry, it's skipped entirely. This is the correct approach and it works well.

**Greedy meshing with directional face buckets.** Voxy's `ScanMesher2D` merges coplanar faces into large quads and sorts them into 8 buckets: 6 directional (±X, ±Y, ±Z), translucent, and double-sided. The `cmdgen` shader then uses the camera-relative position of each section to skip entire face buckets — if the camera is above a section, the bottom faces of that section are never drawn. This is a cheap and effective form of backface culling at the section level.

**Async node management.** The `AsyncNodeManager` runs on a dedicated background thread, managing the node graph independently of the render thread. It syncs results to the render thread at defined synchronization points, keeping frame time stable.

### Where Voxy's Ceiling Is

These are the specific weaknesses your mod must exploit:

| Weakness | Impact |
|---|---|
| OpenGL 4.6 only | No mesh shaders, no async compute queues, no timeline semaphores, no Vulkan portability |
| Iterative BFS traversal (fixed `MAX_ITERATIONS` dispatches) | Wastes GPU time on empty iterations; can't adapt to scene complexity |
| No async compute overlap | Cull pass and render pass are serialized on the same queue |
| CPU-side greedy meshing only | Mesh generation is a CPU bottleneck; no GPU parallelism |
| Naive Mipper | Picks most opaque block from 8 children — no color averaging, no weighted blending |
| Section-level culling only | No meshlet-level backface or occlusion culling within a section |
| LMDB resize lock contention | `resizeLock` blocks all transactions during map growth |
| No reverse-Z depth buffer | Depth precision degrades badly at LoD distances (hundreds of blocks) |
| TAA bolted on, not first-class | No dedicated velocity buffer, TAA is injected as a shader patch |
| No per-meshlet backface culling | Entire sections rendered even when most faces point away from camera |

---

## 2. Project Structure

The project is split into two halves: a Kotlin mod integration layer and a Rust native renderer. The Kotlin side is intentionally thin — it exists only because Minecraft requires it. All performance-critical work lives in Rust.

```
2020-vision/
├── common/
│   └── src/             # Version-agnostic code, the vast majority of the codebase
│       ├── ffm/         # FFM downcall handles, MemoryLayout definitions
│       ├── mixin/       # Minecraft mixins (LevelRenderer, ClientChunkCache, etc.)
│       └── compat/      # Sodium, Iris compat shims
├── fabric/
│   └── src/             # Fabric-specific entrypoints and event hooks
├── neoforge/
│   └── src/             # NeoForge-specific entrypoints and event hooks
├── rust/                # Rust renderer, unchanged by Minecraft version
│   ├── Cargo.toml
│   └── crates/
│       ├── lod-ffi/     # extern "C" entry points — thin dispatch only
│       ├── lod-renderer/# Vulkan pipeline, culling, draw dispatch, render graph
│       ├── lod-mesher/  # Binary greedy meshing, meshlet clustering
│       └── lod-data/    # Section data model, node graph, mipper, cache/storage
├── versions/
│   ├── 26.2/            # Minimum supported Minecraft version
│   └── 26.x/            # Future version-specific diffs only, not full copies
├── stonecutter.gradle.kts
├── settings.gradle.kts
└── build.gradle.kts     # Invokes Cargo as part of Gradle build
```

`lod-world` and `lod-storage` are intentionally merged into `lod-data` to reduce cross-crate churn on hot-path data ownership and simplify cache/storage threading contracts.

Use [Stonecutter](https://github.com/stonecutter-versioning/stonecutter) for multi-version and multi-loader support with a branched setup using split buildscripts — one buildscript per loader using that loader's native toolkit, no third-party abstraction framework. The key rule: **`common/src/` contains the vast majority of the code and is untouched by version churn. The `versions/` subdirectories contain only the diff — the small amount of code that actually changes between Minecraft versions.** The Rust renderer and all FFM bindings live in `rust/` and are compiled identically for all supported versions.

**Minimum supported version:** NeoForge 26.2 / the equivalent Fabric version.

**Renderer policy:** Vulkan-only. There is no OpenGL renderer path and no OpenGL↔Vulkan interop path in supported builds. Minecraft owns frame lifecycle (window, device, swapchain, acquire/present); this renderer records in-frame Vulkan work only.

**Legacy policy (<26.2):** Unsupported. Users may experiment with Zink at their own risk, but this project provides no compatibility guarantees, performance guarantees, CI coverage, or bug-fix SLA for that path.

### Build Integration (Rust)

```kotlin
// build.gradle.kts
val buildRust = tasks.register<Exec>("buildRust") {
    workingDir("rust/")
    val profile = if (gradle.startParameter.taskNames.any { "Release" in it }) "release" else "debug"
    commandLine("cargo", "build", if (profile == "release") "--release" else "--debug")
    outputs.file("rust/target/$profile/${nativeLibName()}")
}
tasks.named("processResources") { dependsOn(buildRust) }

fun nativeLibName() = when {
    Os.isFamily(Os.FAMILY_WINDOWS) -> "lod_ffi.dll"
    Os.isFamily(Os.FAMILY_MAC)     -> "liblod_ffi.dylib"
    else                           -> "liblod_ffi.so"
}
```

The compiled native library is bundled into the mod jar under `natives/{os}/`. At mod init, extract it to a temp directory and load it with `System.load()` before any FFM calls.

---

## 3. Kotlin Toolchain

### Language: Kotlin 2.2+ with K2 Compiler

The K2 compiler is the default from Kotlin 2.0 onwards and delivers up to 94% faster compilation. As of IntelliJ IDEA 2025.1, K2 mode is the default IDE analysis engine — the same frontend powers both compilation and IDE features, eliminating historical IDE/compiler disagreements. No opt-in needed.

Key language features in 2.2 that matter for this codebase:

- **Context parameters** — thread implicit dependencies (like `Arena`) through call chains without polluting signatures
- **Guard conditions in `when`** — `when (x) { is Foo if x.bar > 0 -> ... }` — cleaner state machine code
- **`allWarningsAsErrors`** — unified warning management, treat all warnings as errors in CI

### Build System

Use **Gradle 8+ with Kotlin DSL** exclusively. Never Groovy. Kotlin DSL gives type-safe build scripts with full IDE completion.

**Version catalog** (`gradle/libs.versions.toml`) — single source of truth for all dependency versions:

```toml
[versions]
kotlin          = "2.2.0"
coroutines      = "1.9.0"
arrow           = "2.0.0"
architectury    = "13.0.0"
kotest          = "5.9.0"
detekt          = "1.23.6"
ktlint-plugin   = "12.1.0"

[libraries]
kotlin-stdlib    = { module = "org.jetbrains.kotlin:kotlin-stdlib",            version.ref = "kotlin" }
coroutines-core  = { module = "org.jetbrains.kotlinx:kotlinx-coroutines-core", version.ref = "coroutines" }
arrow-core       = { module = "io.arrow-kt:arrow-core",                        version.ref = "arrow" }
kotest-runner    = { module = "io.kotest:kotest-runner-junit5",                version.ref = "kotest" }
kotest-property  = { module = "io.kotest:kotest-property",                     version.ref = "kotest" }

[plugins]
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm",       version.ref = "kotlin" }
ksp        = { id = "com.google.devtools.ksp",         version = "2.2.0-1.0.28" }
detekt     = { id = "io.gitlab.arturbosch.detekt",     version.ref = "detekt" }
ktlint     = { id = "org.jlleitschuh.gradle.ktlint",   version.ref = "ktlint-plugin" }
```

**Configuration cache** — serializes the task graph after the first build, skipping the configuration phase on subsequent builds. 30–60% faster incremental builds:

```properties
# gradle.properties
org.gradle.configuration-cache=true
org.gradle.parallel=true
org.gradle.caching=true
org.gradle.jvmargs=-Xmx4g -XX:+UseG1GC
```

**Compiler options** — applied to all Kotlin subprojects:

```kotlin
// build.gradle.kts (root)
subprojects {
    tasks.withType<KotlinCompile>().configureEach {
        compilerOptions {
            languageVersion = KotlinVersion.KOTLIN_2_2
            apiVersion      = KotlinVersion.KOTLIN_2_2
            freeCompilerArgs.addAll(
                "-Xjvm-default=all",    // interface methods get JVM default impls
                "-Xcontext-parameters", // stable in 2.2, used for Arena threading
            )
            allWarningsAsErrors = true
        }
    }
}
```

**KSP over kapt** — `kapt` is in maintenance mode (JetBrains: no new features). KSP runs directly on Kotlin IR, is 2× faster, and supports incremental processing. Apply it in subprojects that need annotation processing:

```kotlin
// subproject build.gradle.kts
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ksp)
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
}
```

### Dependencies

**kotlinx-coroutines 1.9** — structured concurrency for the chunk event pipeline:
- Always use a named scope with `SupervisorJob` — never `GlobalScope`
- `Dispatchers.Default` for CPU work (off-heap copies), `Dispatchers.IO` only for blocking I/O
- `Channel<T>` for event queues, `Flow<T>` for processing pipelines

**Arrow 2.0** — typed error handling at the FFM boundary and mod lifecycle:

```kotlin
// Either<Error, Value> — short-circuits on failure, no exceptions thrown
suspend fun initRenderer(host: HostVulkanContext): Either<RendererError, Unit> = either {
    loadNativeLib().bind()
    NativeRenderer.init(host.segment)
}

// Resource<T> — acquire/release guaranteed even on partial init failure
val rendererResource: Resource<Unit> = Resource(
    acquire = { NativeRenderer.init(...) },
    release = { _, _ -> NativeRenderer.shutdown() }
)
```

**`@JvmInline` value classes** — zero-overhead type-safe wrappers for every raw handle and packed primitive crossing the FFM boundary (covered in depth in Section 4).

### Code Quality

**ktlint** — Kotlin's de facto standard formatter, analogous to `gofmt`. Zero configuration, auto-fixes on `./gradlew ktlintFormat`, enforced in CI via `./gradlew ktlintCheck`.

**detekt** — static analysis for code smells and complexity:

```yaml
# detekt.yml
complexity:
  CyclomaticComplexMethod:
    threshold: 15
coroutines:
  GlobalCoroutineUsage:
    active: true      # prevent GlobalScope — always use structured scopes
  RedundantSuspendModifier:
    active: true
performance:
  SpreadOperator:
    active: true      # vararg spread allocates an array — flag it
potential-bugs:
  LateinitUsage:
    active: true      # lateinit hides initialization order bugs
```

### Testing

**Kotest 5.9** — Kotlin-native test framework with first-class coroutine support and property-based testing:

```kotlin
class FFMLayoutTest : FunSpec({

    test("CameraLayout byte offsets match Rust repr(C)") {
        CameraLayout.LAYOUT.byteOffset(PathElement.groupElement("cam_x")) shouldBe 64L
        CameraLayout.LAYOUT.byteOffset(PathElement.groupElement("fov"))   shouldBe 88L
        CameraLayout.LAYOUT.byteSize()                                    shouldBe 96L
    }

    test("SectionKey round-trips lod and x correctly") {
        checkAll(Arb.int(0..4), Arb.int(-1_000_000..1_000_000)) { lod, x ->
            val key = SectionKey.encode(lod, x, 0, 0)
            key.lod shouldBe lod
            key.x   shouldBe x
        }
    }
})
```

`checkAll` + `Arb` is **property-based testing** — generates hundreds of random inputs automatically. This is the right tool for `SectionKey` bit-packing and `MemoryLayout` offset verification. A wrong layout offset silently corrupts data in Rust with no error message — these tests are the highest-value tests in the Kotlin codebase.

### JVM Flags

Document these in your mod's README and launcher profile:

```
-XX:+UseZGC -XX:+ZGenerational    # sub-millisecond GC pauses — critical for render thread
-Xmx4G                             # enough heap for Minecraft + Kotlin layer
--enable-native-access=ALL-UNNAMED # required for FFM; without this every call prints a warning
```

**ZGC** is non-negotiable. G1GC (Minecraft's default) can pause for 50–200ms during major collections — that's 3–12 dropped frames. ZGC keeps pauses under 1ms regardless of heap size. `ZGenerational` (Java 21+) adds generational collection on top for better throughput.

---

## 4. Repository Conventions

### Folder Name

`2020-vision`

### Commit Standard

[Conventional Commits](https://www.conventionalcommits.org/), enforced client-side via Bun + Husky + commitlint. The commitlint config extends `@commitlint/config-conventional` — allowed types are inherited entirely from the package, not redefined. Project-specific overrides only: scope must be kebab-case, subject must be lower-case, header max length is 72 characters.

The tooling lives in a `package.json` shim at the repo root. This is not a Node project — Bun is used purely as a fast tooling runtime. `node_modules/` is gitignored. The Gradle build does not interact with `package.json` in any way.

**`package.json`:**
```json
{
  "name": "2020-vision",
  "private": true,
  "scripts": {
    "prepare": "husky"
  },
  "devDependencies": {
    "@commitlint/cli": "latest",
    "@commitlint/config-conventional": "latest",
    "husky": "latest"
  }
}
```

**`commitlint.config.js`:**
```js
export default {
  extends: ['@commitlint/config-conventional'],
  rules: {
    'scope-case':        [2, 'always', 'kebab-case'],
    'subject-case':      [2, 'always', 'lower-case'],
    'header-max-length': [2, 'always', 72],
  }
}
```

**`.husky/commit-msg`:**
```sh
bunx --no -- commitlint --edit $1
```

**`.husky/pre-push`:**
```sh
#!/bin/sh
branch=$(git rev-parse --abbrev-ref HEAD)
pattern='^(main|dev|feat|fix|perf|refactor|shader|rust|chore|docs|test)\/[a-z0-9-]+$'

if ! echo "$branch" | grep -qE "$pattern"; then
  echo "Branch name '$branch' does not follow naming convention."
  echo "Expected: type/short-kebab-description"
  echo "Example: feat/meshlet-clustering"
  exit 1
fi
```

Setup command a developer runs once after cloning:
```sh
bun install
```

### Branch Naming

`type/short-kebab-description` where type mirrors the conventional commit types. `main` and `dev` are exempt. The pre-push hook enforces this client-side. A GitHub Ruleset targeting all branches enforces it server-side using the same regex pattern.

### Branch Hierarchy

- `main` — latest supported Minecraft version, active development
- `dev` — integration branch, merges into main
- `feat/...`, `fix/...` etc. — topic branches, always cut from `dev`
- `release/X.X` — frozen archive branches, one per supported Minecraft version

### Release Branches

When development moves to a new Minecraft version, a `release/X.X` branch is cut from `main`. These branches follow the Mesa git model — permanent archives, never rebased, never receive new features. Critical bug fixes are cherry-picked from `main`. Protected by a GitHub Ruleset targeting `release/*` with: require pull request, block force pushes, require linear history, restrict deletions.

### Support Matrix

| Branch | Minecraft version | Renderer path | macOS |
|---|---|---|---|
| `main` | 26.2+ | `VulkanDepthInterop` | MoltenVK (default) / KosmicKrisp (opt-in) |

Legacy versions below 26.2 are out of support. Zink-based legacy runs are treated as community best-effort and are not part of release/CI gates.

---

## 5. FFM Architecture

The Foreign Function & Memory API (`java.lang.foreign.*`, stable since Java 22) replaces JNI entirely:

- **No boilerplate on the Rust side** — Rust exports plain `extern "C"` symbols, no JNI env pointer
- **JIT-inlinable downcalls** — `MethodHandle` calls with `Linker.Option.isTrivial()` can be inlined by the JIT; JNI calls never could
- **Lifetime-tracked off-heap memory** — `MemorySegment` + `Arena` give explicit, scoped control over native memory with no GC involvement

### The 5 Crossing Points

The entire FFM boundary is 5 function calls. Everything else is internal to Rust.
Minecraft owns frame lifecycle (acquire/present). Rust renderer is an in-frame module that records commands into host frame context.

| Call | When | Notes |
|---|---|---|
| `lod_init(host_ctx_ptr)` | Mod startup | Imports host Vulkan handles (instance/device/queues/formats), creates pipelines/allocators; no surface/swapchain creation |
| `lod_record_frame(frame_ctx_ptr, camera_ptr, delta_time) → i32` | Every frame, render thread | Returns `RecordFrameResult` (0=Recorded, 1=NoWork). Records commands into host command buffer for current frame |
| `lod_ingest_chunk(ptr, len, cx, cz, free_fn, free_ctx)` | Per chunk load/update | Takes a **full chunk column** (16×16 × full world height). Vertical decomposition into 32³ sections happens inside Rust. **Zero-copy: Rust calls `free_fn(free_ctx)` after rayon task completes** — not on return. Kotlin passes an `Arena.ofShared()` close handle as `free_fn`. |
| `lod_set_render_distance(blocks)` | Config change | Trivial |
| `lod_shutdown()` | Mod shutdown | Rust flushes and frees everything |

### Downcall Setup

```kotlin
object NativeRenderer {
    private val linker = Linker.nativeLinker()
    private val lib    = SymbolLookup.loaderLookup()

    // lod_record_frame returns RecordFrameResult (i32: 0=Recorded, 1=NoWork).
    // isTrivial() is safe here because lod_record_frame is structurally non-blocking:
    // records commands into host-provided command buffer only.
    // No swapchain acquire/present and no blocking waits in this path.
    private val recordFrameHandle: MethodHandle = linker.downcallHandle(
        lib.find("lod_record_frame").orElseThrow(),
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_FLOAT),
        Linker.Option.isTrivial()
    )

    fun recordFrame(frameCtx: MemorySegment, camera: MemorySegment, dt: Float): Boolean {
        val result = recordFrameHandle.invokeExact(frameCtx, camera, dt) as Int
        return result == 0 // false = NoWork
    }

    // Upcall stub: Rust calls this to close the Arena once the rayon task is done.
    private val arenaFreeStub: MemorySegment = linker.upcallStub(
        MethodHandles.lookup().findVirtual(Arena::class.java, "close", MethodType.methodType(Void.TYPE)),
        FunctionDescriptor.ofVoid(ValueLayout.ADDRESS),
        Arena.global()
    )

    fun ingestChunk(arena: Arena, seg: MemorySegment, cx: Int, cz: Int) {
        // arena.close() will be called by Rust after the rayon task completes — not on return.
        ingestChunkHandle.invokeExact(seg, seg.byteSize(), cx, cz, arenaFreeStub, arena)
    }
}
```

`Linker.Option.isTrivial()` remains key optimization on render hot path. Contract is structural: `lod_record_frame` does not acquire/present and does not block on fences. Frame pacing and V-Sync policy remain fully owned by Minecraft.

### Camera Uniform Layout

Define a `MemoryLayout` in Kotlin matching the `#[repr(C)]` struct in Rust exactly. **Pre-compute all `VarHandle`s at class load time** — `varHandle()` is not free and must never be called per frame:

```kotlin
object CameraLayout {
    val LAYOUT: StructLayout = MemoryLayout.structLayout(
        MemoryLayout.sequenceLayout(16, ValueLayout.JAVA_FLOAT).withName("mvp"),
        ValueLayout.JAVA_DOUBLE.withName("cam_x"),
        ValueLayout.JAVA_DOUBLE.withName("cam_y"),
        ValueLayout.JAVA_DOUBLE.withName("cam_z"),
        ValueLayout.JAVA_FLOAT.withName("fov"),
        MemoryLayout.paddingLayout(4)
    )
    val CAM_X: VarHandle = LAYOUT.varHandle(PathElement.groupElement("cam_x"))
    val CAM_Y: VarHandle = LAYOUT.varHandle(PathElement.groupElement("cam_y"))
    val CAM_Z: VarHandle = LAYOUT.varHandle(PathElement.groupElement("cam_z"))
    val FOV:   VarHandle = LAYOUT.varHandle(PathElement.groupElement("fov"))
}
```

Matching Rust struct:

```rust
#[repr(C)]
struct CameraUniforms {
    mvp: [f32; 16],
    cam_x: f64, cam_y: f64, cam_z: f64,
    fov: f32, _pad: u32,
}
```

**Reuse frame arenas** — allocate the camera segment once and overwrite it each frame rather than creating a new `Arena` at 60fps:

```kotlin
class FrameResources(private val arena: Arena = Arena.ofShared()) {
    val cameraSegment: MemorySegment = arena.allocate(CameraLayout.LAYOUT)
}
```

**Context parameters (Kotlin 2.2)** — thread `Arena` implicitly through FFM call chains:

```kotlin
context(arena: Arena)
fun buildFrameUniforms(camera: Camera, dt: Float): MemorySegment {
    val seg = arena.allocate(CameraLayout.LAYOUT)
    CameraLayout.CAM_X.set(seg, 0L, camera.x)
    CameraLayout.CAM_Y.set(seg, 0L, camera.y)
    CameraLayout.CAM_Z.set(seg, 0L, camera.z)
    return seg
}
```

### Type-Safe Vulkan Handles

Wrap every raw `Long` handle in an `@JvmInline` value class. At JVM level these are just `long` — zero allocation, zero overhead — but type system prevents passing a `VkDevice` where a `VkInstance` is expected:

```kotlin
@JvmInline value class VkInstance(val handle: Long)
@JvmInline value class VkDevice(val handle: Long)
@JvmInline value class VkQueue(val handle: Long)
@JvmInline value class VkCommandBuffer(val handle: Long)
@JvmInline value class SectionKey(val packed: Long)
```

`SectionKey` is particularly valuable — it prevents the packed `u64` from being confused with any other `Long`, and bit-packing/unpacking logic lives on the class itself.

### Host Vulkan Context Import (No Window/Surface Creation)

Minecraft owns window and frame lifecycle. Renderer imports host Vulkan handles and per-frame context; it never calls `glfwCreateWindowSurface`, never creates swapchain, never acquires/presents images.

```kotlin
val host = HostVulkanContext(
    instance = VkInstance(mcVk.instanceHandle),
    device = VkDevice(mcVk.deviceHandle),
    graphicsQueue = VkQueue(mcVk.graphicsQueueHandle),
)
NativeRenderer.init(host.segment)
```

Everything else — culling, meshing, pipeline execution, and command recording for LoD passes — is Rust's responsibility.

### Native Library Loading

```kotlin
object NativeLib {
    fun load(config: ModConfig) {
        val os   = System.getProperty("os.name").lowercase()
        val arch = System.getProperty("os.arch").lowercase()
        val name = when {
            "win" in os -> "lod_ffi.dll"
            "mac" in os -> "liblod_ffi.dylib"
            else        -> "liblod_ffi.so"
        }
        // Extract and load the main native library
        val tmp = Files.createTempFile("lod_ffi", name.substringAfterLast('.').let { ".$it" })
        tmp.toFile().deleteOnExit()
        NativeLib::class.java.getResourceAsStream("/natives/$os-$arch/$name")!!
            .use { Files.copy(it, tmp, StandardCopyOption.REPLACE_EXISTING) }
        System.load(tmp.toString())

        // On macOS, extract both portability libraries but only register the active one
        if ("mac" in os) {
            extractMacOSPortabilityLibs(config.macOSPortabilityLib)
        }
    }

    private fun extractMacOSPortabilityLibs(active: MacOSPortabilityLib) {
        val tmpDir = Files.createTempDirectory("2020-vision-macos")
        tmpDir.toFile().deleteOnExit()

        // Always extract both — user can switch without re-extracting
        for (lib in listOf("libMoltenVK.dylib", "libKosmicKrisp.dylib")) {
            val dest = tmpDir.resolve(lib)
            NativeLib::class.java.getResourceAsStream("/natives/macos/$lib")!!
                .use { Files.copy(it, dest, StandardCopyOption.REPLACE_EXISTING) }
        }

        // Only register the active library with the Vulkan loader
        val activeLib = when (active) {
            MacOSPortabilityLib.MOLTENVK    -> "libMoltenVK.dylib"
            MacOSPortabilityLib.KOSMICKRISP -> "libKosmicKrisp.dylib"
        }
        writeIcdJson(tmpDir, tmpDir.resolve(activeLib))
        System.setProperty("VK_ICD_FILENAMES", tmpDir.resolve("MoltenVK_icd.json").toString())
    }
}

enum class MacOSPortabilityLib { MOLTENVK, KOSMICKRISP }
```

---

## 6. Rust Crate Stack

All performance-critical work happens in Rust. Do **not** use `vulkano` — it abstracts away too much and prevents the fine-grained control needed for mesh shaders, async compute, and custom barrier placement.

| Crate | Purpose | Why this one |
|---|---|---|
| [`bon`](https://github.com/elastio/bon) | Builder derive macro | Ergonomic builders for config structs with optional fields and defaults — replaces manual builders and `Option<T>` noise |
| [`ash`](https://github.com/ash-rs/ash) | Raw Vulkan bindings | Zero-overhead thin wrapper, full API access, no opinions |
| [`gpu-allocator`](https://github.com/Traverse-Research/gpu-allocator) | GPU memory suballocation | Pure Rust (no C++ FFI unlike VMA), works with `ash`, handles defragmentation |
| [`glam`](https://github.com/bitshifter/glam-rs) | SIMD math (vec3, mat4) | SIMD intrinsics internally, `Mat4::perspective_infinite_reverse_rh` built-in |
| [`rayon`](https://github.com/rayon-rs/rayon) | CPU data parallelism | Work-stealing pool, ideal for parallel meshing across 6 face directions |
| [`wide`](https://github.com/Lokathor/wide) | Portable SIMD on stable Rust | `std::simd` is still nightly-only; `wide` gives `u32x8`/`u64x4` on stable for bitmask meshing ops |
| [`kanal`](https://github.com/fereidani/kanal) | MPSC/MPMC channels | Consistently fastest channel in Rust benchmarks; outperforms `crossbeam-channel` and `flume` for MPSC |
| [`crossbeam-utils`](https://github.com/crossbeam-rs/crossbeam) | `AtomicCell` for triple-buffer sync | Kept specifically for `AtomicCell<T>` — channels are replaced by `kanal` |
| [`papaya`](https://github.com/ibraheemdev/papaya) | Concurrent section cache | Lock-free reads via hazard pointers — render thread never blocks, even during resize |
| [`hashbrown`](https://github.com/rust-lang/hashbrown) | HashMap with `foldhash` | `foldhash` (adopted Oct 2024) is ~2× faster than SipHash on integer keys — ideal for packed `u64` section keys |
| [`fjall`](https://github.com/fjall-rs/fjall) | Persistent section storage | Pure Rust LSM-tree, no C++ FFI, no painful cross-compilation. Fjall 3.0 competitive with RocksDB |
| [`bitflags`](https://github.com/bitflags/bitflags) | Typed packed flags | Zero-cost bitmask state for node/section flags with strong typing |
| [`bytemuck`](https://github.com/Lokathor/bytemuck) | POD casts/layout safety | Safe pod/zeroable conversions for vertex, uniform, and upload structs |
| [`smallvec`](https://github.com/servo/rust-smallvec) | Stack-first small arrays | Avoid heap churn in tiny hot-path collections (draw batches, temporary worklists) |
| [`thiserror`](https://github.com/dtolnay/thiserror) | Error derive | Typed errors with minimal boilerplate across FFI, renderer, and storage layers |
| [`tracing`](https://github.com/tokio-rs/tracing) | Structured instrumentation | Span-based diagnostics across ingest, culling, and render phases |
| [`tracy-client`](https://github.com/nagisa/rust_tracy_client) | Tracy profiler integration | Native Tracy zones and GPU timing hooks aligned with `--tracy` workflow |
| [`mimalloc`](https://github.com/microsoft/mimalloc) | Global allocator | 2–4× allocation throughput vs system allocator in multithreaded workloads |
| [`shaderc`](https://github.com/google/shaderc) | GLSL → SPIR-V at build time | Compile shaders in `build.rs`, ship SPIR-V binaries in the jar |

### Global Allocator

Set `mimalloc` as the global allocator in `lod-ffi/src/lib.rs` — it applies to the entire native library:

```rust
#[global_allocator]
static ALLOC: mimalloc::MiMalloc = mimalloc::MiMalloc;
```

The worker thread pool allocates mesh buffers, section data, and node graph entries constantly — mimalloc's thread-local free lists eliminate the contention that glibc malloc suffers under concurrent allocation. Highest-ROI single line of code in the project.

### Cargo.toml Profile

```toml
[profile.release]
lto = "fat"        # cross-crate inlining — LLVM optimizes across all crates
codegen-units = 1  # single codegen unit, maximum optimization
panic = "abort"    # no unwinding tables, smaller binary, slight perf gain
```

`lto = "fat"` is particularly impactful: `rayon` closures, `wide` SIMD ops, and `ash` Vulkan calls all get inlined across crate boundaries. Expect 10–20% improvement on compute-heavy paths over the default.

---

## 7. Vulkan Setup

### Capability Tiers

Design your renderer around three tiers detected at startup:

**Tier 3 — Maximum (NVIDIA RTX / AMD RDNA2+)**
- `VK_EXT_mesh_shader` — mesh + task shaders
- `VK_KHR_draw_indirect_count` — GPU-driven draw count
- Async compute queue (separate compute queue family)
- `VK_EXT_descriptor_indexing` — bindless textures
- `VK_KHR_synchronization2` — cleaner barriers
- `VK_EXT_device_fault` — crash diagnostics

**Tier 2 — Modern (GTX 1000+, RX 5000+)**
- `VK_KHR_draw_indirect_count`
- Async compute queue
- `VK_EXT_descriptor_indexing`
- `VK_KHR_synchronization2`

**Tier 1 — Baseline / macOS (MoltenVK)**
- No `VK_KHR_draw_indirect_count` → zero-count indirect draw fallback
- No mesh shaders → standard vertex pipeline
- No async compute → single graphics queue
- No bindless → traditional texture atlas

```rust
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum CapabilityTier { Baseline, Modern, Maximum }
```

### gpu-allocator

`gpu-allocator` handles memory type selection, suballocation, and defragmentation. Key allocation strategies:

- Geometry buffers: `MemoryLocation::GpuOnly`, dedicated allocation for buffers >64MB
- Staging buffers: `MemoryLocation::CpuToGpu` with persistent mapping via `map_memory()`
- Readback buffers: `MemoryLocation::GpuToCpu`

### macOS — Bundled Portability Libraries

The mod bundles two macOS portability libraries: **MoltenVK** and **KosmicKrisp**. Exactly one is active at runtime — they are not used together. The active library is selected at init based on a config value, defaulting to MoltenVK. Both are bundled so the user never needs to install either manually.

**MoltenVK** (default) — implements the Vulkan API on top of Apple's Metal API. Bundled as `libMoltenVK.dylib` under `natives/macos/`. Registered via a `MoltenVK_icd.json` file so the Vulkan loader finds it automatically.

**KosmicKrisp** — bundled as `libKosmicKrisp.dylib` under `natives/macos/`. Currently inactive by default. Included in anticipation of surpassing MoltenVK in performance for this workload — when benchmarks confirm this, it will become the default. Switching requires only a config change and mod restart, no code changes.

At mod init on macOS, only the active library is registered with the Vulkan loader. The inactive one is extracted to the temp directory but not registered. See Section 4 (Native Library Loading) for the extraction code.

Key MoltenVK constraints (apply to both libraries until KosmicKrisp is benchmarked):
- No `vkCmdDrawIndexedIndirectCount` → zero-count indirect buffer trick
- No mesh shaders → vertex pipeline fallback
- No async compute → single queue
- Subgroup size fixed at 32 on Apple Silicon
- `VK_FORMAT_D32_SFLOAT` supported — reverse-Z works fine

---

## 8. LoD Data Model

### Section Format

Section size and LoD level count are governed by two compile-time constants:

```rust
const SECTION_SIZE: u32 = 32;    // blocks per section edge — uniform across all LoD levels
const MAX_LOD_LEVELS: u32 = 9;   // compile-time ceiling; covers 32 × 2⁸ = 8192 blocks
```

**32×32×32 blocks per section**, uniform across all LoD levels. Each block is stored as a packed `long` containing block state ID, biome ID, block light, and sky light.

The active LoD level count is derived from the user's render distance at runtime:

```
active_lod_levels = clamp(ceil(log2(render_distance / SECTION_SIZE)) + 1, 1, MAX_LOD_LEVELS)
```

At the default 2048-block render distance this yields 7 active levels (LoD 0 = full detail, LoD 6 = most coarse). All buffers — node graph, indirect draw, papaya cache — are allocated for `MAX_LOD_LEVELS` at init; traversal clamps to `active_lod_levels` at runtime. Buffer sizing within those allocations is deferred until the LoD selection function (screen-space size threshold) is defined, since ring thickness and loaded section count depend on it.

| LoD | Section world-space edge | Sections to reach 2048-block radius |
|-----|--------------------------|--------------------------------------|
| 0   | 32 blocks                | 64 per axis                          |
| 1   | 64 blocks                | 32 per axis                          |
| 2   | 128 blocks               | 16 per axis                          |
| 3   | 256 blocks               | 8 per axis                           |
| 4   | 512 blocks               | 4 per axis                           |
| 5   | 1024 blocks              | 2 per axis                           |
| 6   | 2048 blocks              | 1 per axis                           |

```
Section position key (64-bit):
[ 4 bits: lod | 8 bits: y | 26 bits: z | 26 bits: x ]
```

Voxy uses 24 bits for x/z which limits world size. Use 26 bits — that covers ±33 million blocks, well beyond any Minecraft world.

### LoD Downsampling (Mipper)

Voxy's mipper picks the single most opaque block from 8 children. At LoD 4, a mountain looks like a solid wall of the most opaque block type — no color variation.

**Your mipper should do weighted color averaging:**

1. Compute opacity weight for each child (0.0 for air, 1.0 for fully opaque, fractional for glass/leaves)
2. If total weight > 0: compute weighted average of block color/texture data
3. Select the block state whose color is closest to the weighted average (nearest-neighbor in color space)
4. Average light values: max for block light (preserve bright sources), average for sky light

This produces visually accurate distant terrain. The extra cost is negligible — mipping happens once per section update, not per frame.

### Storage Backend

Use [`fjall`](https://github.com/fjall-rs/fjall) 3.0 as the persistent backend. The `rocksdb` crate is a C++ FFI wrapper — requires a C++ toolchain, takes minutes to compile, and makes cross-compilation to macOS ARM painful. Fjall is a pure Rust LSM-tree competitive with RocksDB on throughput as of 3.0. Use ZSTD compression.

Keep an in-memory cache in front of Fjall using [`papaya`](https://github.com/ibraheemdev/papaya) — lock-free reads via hazard pointers, render thread never blocks even during resize.

```rust
// Section cache hierarchy (lod-data crate):
// L1: papaya::HashMap<u64, Arc<WorldSection>>  (~512 entries, lock-free reads)
// L2: fjall keyspace with ZSTD compression     (persistent, pure-Rust LSM-tree)
```

Use [`hashbrown`](https://github.com/rust-lang/hashbrown) with its `foldhash` default hasher for all internal `HashMap`s — ~2× faster than SipHash on the packed `u64` section position keys that dominate every hot-path lookup.

---

## 9. Threading Model

All threads except the Minecraft render thread are owned and managed by Rust. Kotlin never spawns worker threads.

### Thread Layout

```
Minecraft render thread (JVM, Kotlin)
  └── Calls lod_record_frame(frameCtx, camera) via FFM once per frame
  └── Calls lod_ingest_chunk() via FFM on chunk events (via coroutine Channel)

── FFM boundary ──────────────────────────────────────────────────────────────

Rust async node manager thread (dedicated, std::thread)
  └── Node graph updates, section load/unload decisions
  └── Syncs to render thread via triple-buffer (crossbeam-utils AtomicCell)

Rust worker thread pool (rayon global pool, N = logical cores - 2)
  └── CPU-only. No thread in this pool may block on I/O.
  └── Services dispatched via weighted work-stealing:
      ├── ChunkIngestService     (weight 3) — convert MC chunk data to section format
      ├── MipGenerationService   (weight 2) — downsample sections to higher LoD
      ├── MeshBuildService       (weight 4) — binary greedy mesh generation
      └── ModelBakeryService     (weight 2) — bake block model color data

Rust storage thread (dedicated, std::thread "lod-data-storage")
  └── Sole owner of the fjall DB handle — no other thread touches it
  └── Receives StorageMsg::Save via kanal::bounded(4096) — back-pressure at 4096 queued writes
  └── Rayon workers fire-and-forget via try_send; drops with a log warning on overflow

Rust transfer thread (dedicated, std::thread)
  └── Vulkan transfer queue submissions (staging buffer → GPU)
  └── Signals timeline semaphore when uploads complete
```

### Zero-Copy Chunk Ingest

Minecraft's chunk data lives on the JVM heap and can be moved by GC. Use a coroutine `Channel` + `Flow` to decouple the game thread event from the off-heap copy and FFM call — the game thread never blocks:

```kotlin
private val scope       = CoroutineScope(SupervisorJob() + Dispatchers.Default)
// Capacity sized for worst-case teleport burst: (renderDistance / 16)² chunk columns, rounded up
// to next power of two, capped at 65536. At 2048-block default: (2048/16)² = 16384 → 16384.
private val chunkEvents = Channel<ChunkEvent>(capacity = ((renderDistance / 16).toDouble().pow(2).toInt()).takeHighestOneBit().coerceAtMost(65536))

init {
    scope.launch {
        chunkEvents.consumeAsFlow().collect { event ->
            // Arena.ofShared(): Rust controls the lifetime. arena.close() is called by Rust
            // via the free_fn upcall after the rayon task finishes — not when this returns.
            // SAFETY contract: lod_ingest_chunk must not read ptr after calling free_fn.
            val arena = Arena.ofShared()
            val seg   = arena.allocate(CHUNK_DATA_BYTES)
            copyChunkData(event.chunk, seg)
            NativeRenderer.ingestChunk(arena, seg, event.x, event.z)
        }
    }
}

// Called from Minecraft's chunk load mixin — non-blocking
fun onChunkLoad(chunk: LevelChunk) {
    chunkEvents.trySend(ChunkEvent(chunk, chunk.pos.x, chunk.pos.z))
}
```

On the Rust side, `lod_ingest_chunk` accepts `free_fn: extern "C" fn(*mut c_void)` and `free_ctx: *mut c_void`. It spawns a rayon task and calls `free_fn(free_ctx)` at the end of that task — after all reads of `ptr` are complete. The Arena closes from Rust, not from Kotlin. This is zero-copy with a correct, enforced lifetime.

```rust
// lod-ffi/src/lib.rs
#[no_mangle]
pub unsafe extern "C" fn lod_ingest_chunk(
    ptr: *const u8, len: usize, cx: i32, cz: i32,
    free_fn: extern "C" fn(*mut c_void), free_ctx: *mut c_void,
) {
    // SAFETY: Caller guarantees ptr is valid until free_fn(free_ctx) is called.
    // We call free_fn only after the rayon task has finished reading all bytes.
    let slice = std::slice::from_raw_parts(ptr, len);
    rayon::spawn(move || {
        WORLD.ingest_chunk(slice, cx, cz);
        free_fn(free_ctx); // Arena.close() — Kotlin side releases the segment
    });
}
```

Use `SupervisorJob` so one failed chunk doesn't cancel the entire pipeline. Use `Dispatchers.Default` for the off-heap copy — never `Dispatchers.IO` (that's for blocking I/O, not CPU work).

### Lock-Free Render Thread Sync (Rust side)

The async node manager communicates with the render thread via a triple-buffer using `crossbeam-utils`'s `AtomicCell`. `crossbeam-channel` is replaced by `kanal` for all worker→render-thread message passing — `kanal` is consistently the fastest MPSC channel in Rust benchmarks. `crossbeam-utils` is kept only for `AtomicCell<T>`:

```rust
struct SyncBuffer {
    staging: Mutex<SyncResults>,
    ready:   AtomicCell<Option<Box<SyncResults>>>,
}
```

Background thread: lock staging, write, swap with ready atomically.
Render thread: swap ready with `None`, process if `Some`. Never waits.

---

## 10. Rendering Pipeline Overview

The render pipeline is GPU-driven and multi-pass. It executes inside Minecraft's current frame on host-owned command buffers and targets. LoD module never acquires or presents.

Full frame sequence:

```
Frame N (same image Minecraft presents)
        │
        ▼
[Minecraft opaque/cutout pass]← writes vanilla depth for frame N
        │
        ▼
[Hi-Z Pyramid Build]          ← compute, builds 7-mip depth pyramid from current depth copy
        │
        ▼
[LoD Graph Traversal]         ← compute, BFS over node graph, frustum + Hi-Z cull
        │                        outputs: render queue (section mesh pointers)
        ▼
[Phase 1 Cull + Draw]         ← vertex+fragment, renders sections visible last frame
        │                        writes depth buffer
        ▼
[Hi-Z Pyramid Rebuild]        ← compute, rebuild pyramid from phase 1 depth
        │
        ▼
[Phase 2 Cull]                ← compute, re-cull against new Hi-Z (catches disocclusions)
        │
        ▼
[Indirect Draw — Opaque]      ← single vkCmdDrawIndexedIndirect(Count)
        │
        ▼
[Translucent Sort + Draw]     ← prefix sum sort by distance, then draw
        │
        ▼
[TAA Resolve]                 ← temporal accumulation using velocity buffer
        │
        ▼
[Composite into current MC color target]
        │
        ▼
[Minecraft translucent + post]
        │
        ▼
[Minecraft present]           ← outside LoD module
```

Two-phase culling is the key upgrade over Voxy. Phase 1 draws sections visible last frame (fast, almost always correct). Phase 2 re-culls against the freshly written depth buffer, catching anything newly visible due to camera movement. This eliminates the one-frame pop-in that single-phase culling produces.

---

## 11. Hi-Z Depth Pyramid

The Hi-Z pyramid is a mip chain of the depth buffer where each texel stores the **maximum** depth of its 2×2 footprint in the level below. With reverse-Z (near=1, far=0), "maximum" becomes **minimum** float value — adjust the reduction accordingly.

```glsl
// One dispatch per mip level, reads mip N, writes mip N+1
layout(local_size_x = 8, local_size_y = 8) in;
layout(binding = 0) uniform sampler2D srcMip;
layout(binding = 1, r32f) writeonly uniform image2D dstMip;

void main() {
    ivec2 p = ivec2(gl_GlobalInvocationID.xy);
    ivec2 s = p * 2;
    float d = min(min(texelFetch(srcMip, s,              0).r,
                      texelFetch(srcMip, s + ivec2(1,0), 0).r),
                  min(texelFetch(srcMip, s + ivec2(0,1), 0).r,
                      texelFetch(srcMip, s + ivec2(1,1), 0).r));
    imageStore(dstMip, p, vec4(d));
}
```

Use `VK_IMAGE_LAYOUT_GENERAL` for mip images. Issue one dispatch per mip level with a `vkCmdPipelineBarrier2` between each.

---

## 12. Reverse-Z Depth Buffer

Standard depth maps near=0, far=1. Floats have more precision near zero, so standard Z wastes precision on distant geometry — exactly where your LoD mod renders. Reverse-Z maps near=1, far=0, putting high precision at the near plane where it's needed.

**The practical result:** Z-fighting and depth precision artifacts at LoD distances essentially disappear.

```rust
// Flip depth range in VkViewport
let viewport = vk::Viewport { min_depth: 1.0, max_depth: 0.0, ..viewport };

// Depth compare op becomes GREATER
let depth_stencil = vk::PipelineDepthStencilStateCreateInfo::default()
    .depth_compare_op(vk::CompareOp::GREATER)
    .depth_test_enable(true)
    .depth_write_enable(true);
```

Use `glam`'s `Mat4::perspective_infinite_reverse_rh` — handles the Z flip and uses an infinite far plane (no far plane clipping at all, ideal for LoD). The Hi-Z pyramid reduction uses `min()` instead of `max()`.

---

## 13. LoD Graph Traversal

### Node Format

Keep Voxy's 16-byte node format — fits in a single cache line fetch:

```glsl
// uvec4 per node (16 bytes)
// .xy = packed position + lod level
// .z  = [8 bits flags | 24 bits meshPtr]
// .w  = [8 bits childCount | 24 bits childPtr]
//
// flags byte layout:
//   bit 0 — region node (1) vs section node (0)
//   bits 1–7 — reserved
```

The region tier is always present in the node graph. At low render distances region nodes are sparsely populated — the traversal descends through them at negligible cost. This avoids any graph restructure when the user changes render distance. The discriminator bit costs nothing in the existing packed format.

### Persistent GPU Threads

Voxy dispatches exactly `MAX_ITERATIONS` (5) compute waves regardless of scene complexity — wasted work if the graph is shallow, silently wrong if it's deeper than 5.

Use **persistent threads with a GPU-side work queue** instead:

```glsl
layout(local_size_x = 64) in;
layout(binding = 0) buffer WorkQueue { uint count; uint nodes[]; } queue;

void main() {
    while (true) {
        uint idx = atomicAdd(queue.count, -1);
        if (idx == 0) break;
        UnpackedNode node = unpackNode(queue.nodes[idx - 1]);
        if (shouldDescend(node)) {
            for (uint i = 0; i < childCount(node); i++)
                atomicPush(queue, childPtr(node) + i);
        } else {
            renderQueue[atomicAdd(renderCount, 1)] = node.meshPtr;
        }
    }
}
```

One dispatch, adapts to any scene complexity, no wasted iterations, no hard cap on traversal depth.

### Screen-Space Size Threshold

Compute the projected screen-space area of the node's AABB. If below threshold (`minSSS`), render at current LoD. If above, descend into children. This directly measures how many pixels the section covers — the correct LoD metric.

---

## 14. Meshing

### Binary Greedy Meshing

Replace Voxy's `ScanMesher2D` (CPU scanline) with binary greedy meshing. Represent each slice as a bitmask, XOR adjacent slices to find exposed faces, use bitwise ops to find runs and merge into quads.

```rust
// lod-mesher crate:
// 1. Build bitmask slices: [u32; 32] per axis
// 2. XOR adjacent slices — use wide::u32x8 to process 8 rows at once
// 3. u32::trailing_zeros() + u32::count_ones() to find runs
// 4. Emit quads, clear bits, repeat
// All 6 face directions run in parallel via rayon::join
```

`wide::u32x8` processes 8 rows per instruction instead of 1 — 8× throughput on the hottest inner loop, on stable Rust.

### GPU-Driven Meshing (Tier 3, post-v1)

Section data already on the GPU after ingest. A compute shader can run binary greedy meshing across all 6 face directions simultaneously, writing quads directly into the geometry buffer. Eliminates the CPU→GPU upload roundtrip. Complex to implement correctly — defer to post-v1.

### Meshlet Clustering (Tier 3)

Group quads into **meshlets** (64–128 quads each) with a bounding sphere and backface cone. The task shader culls at meshlet granularity — Voxy culls at section granularity (32³ blocks). A section facing away from the camera: Voxy draws all of it, your task shader rejects most meshlets in one wave.

```glsl
void main() { // task shader, 1 thread per meshlet
    Meshlet m = meshlets[gl_WorkGroupID.x];
    bool backface = dot(normalize(cameraPos - m.coneApex), m.coneAxis) < m.coneCutoff;
    bool occluded = hiZCull(m.boundingSphere);
    if (!backface && !occluded) EmitMeshTasksEXT(1, 1, 1);
}
```

---

## 15. GPU Culling

### Indirect Buffer Strategy (macOS-compatible)

Pre-allocate the indirect draw buffer at worst-case size, initialized to all zeros (`instanceCount=0` = no-op draw). The cull shader writes real commands into slots for visible sections. Before each frame, a reset shader zeroes only slots that were active last frame, amortized across frames on bandwidth-constrained hardware:

```glsl
// reset.comp — push constants carry resetOffset and resetBudget
layout(push_constant) uniform PC {
    uint prevActiveCount;
    uint resetOffset;   // first dirty slot index to process this frame
    uint resetBudget;   // max slots to zero this frame
} pc;

layout(local_size_x = 64) in;
void main() {
    uint id = gl_GlobalInvocationID.x + pc.resetOffset;
    if (id >= pc.prevActiveCount) return;
    if (id >= pc.resetOffset + pc.resetBudget) return; // defer remainder to next frame
    drawBuffer[prevActiveSlots[id]].instanceCount = 0;
}
```

On the CPU side, detect Apple Silicon at init and set a per-frame budget:

```rust
// At device init:
let is_apple_silicon = device_properties.vendor_id == 0x106b;
let reset_budget_per_frame: u32 = if is_apple_silicon { 2_048 } else { 16_384 };

// Each frame: advance resetOffset, wrap when all slots are cleared
if reset_offset + reset_budget_per_frame < prev_active_count {
    reset_offset += reset_budget_per_frame;
    #[cfg(debug_assertions)]
    log::warn!("reset budget exceeded: {} slots deferred ({} remaining)",
        reset_budget_per_frame, prev_active_count - reset_offset);
} else {
    reset_offset = 0; // all slots cleared, start fresh next frame
}
```

Sections whose slot was not zeroed this frame are also excluded from draw submission that frame — a consistent fence that prevents drawing with a stale `instanceCount`. The debug warning makes the magnitude of any reset lag visible before users encounter it.

> **Apple Silicon reset lag (known):** At 2,048 budget/frame with e.g. 8,000 dirty slots, zeroing takes 3–4 frames. During that window some sections that should be visible are held back. This is a graceful degradation — no corruption, no crash — but it is visible as a partial-world lag spike at very high section counts on macOS. The debug counter will quantify the real-world magnitude once profiling data is available.

### Cull Compute Shader

```glsl
layout(local_size_x = 64) in;
void main() {
    uint id = gl_GlobalInvocationID.x;
    if (id >= sectionCount) return;
    SectionInstance inst = instances[id];
    if (frustumCull(inst.aabbMin, inst.aabbMax)) return;
    if (hiZCull(inst.aabbMin, inst.aabbMax)) return;
    drawBuffer[id].indexCount    = inst.indexCount;
    drawBuffer[id].instanceCount = 1;
    drawBuffer[id].firstIndex    = inst.firstIndex;
    drawBuffer[id].vertexOffset  = inst.vertexOffset;
    drawBuffer[id].firstInstance = id;
    atomicOr(activeSlotMask[id / 32], 1u << (id % 32));
}
```

### Async Compute Overlap (Tier 2+)

```
Graphics queue:  [Draw N] ──────────────────────► [Draw N+1]
Compute queue:        [Cull N+1] ──► [Hi-Z N+1]
                           ▲ timeline semaphore signal/wait
```

The cull pass for frame N+1 runs on the compute queue while the graphics queue renders frame N. Use `VkTimelineSemaphore` to express the dependency. This is the single biggest frame time win on modern hardware — Voxy cannot do this at all.

---

## 16. Mesh Shaders (Tier 3 — NVIDIA/AMD)

Mesh shaders replace the vertex+index buffer pipeline. A **task shader** runs per meshlet and decides whether to emit a mesh shader workgroup. A **mesh shader** workgroup directly emits triangles.

```
Task shader (1 thread per meshlet):
  - Bounding cone vs camera → backface cull
  - Bounding sphere vs Hi-Z → occlusion cull
  - If visible: EmitMeshTasksEXT(1,1,1)
  - If culled: emit nothing — zero GPU work

Mesh shader (1 workgroup per visible meshlet):
  - Read quad data from geometry buffer
  - Expand quads to triangles
  - Write gl_MeshVerticesEXT and gl_PrimitiveTriangleIndicesEXT
```

**NVIDIA:** Prefer `VK_EXT_mesh_shader` over `VK_NV_mesh_shader`. Warp size 32 — size meshlets to multiples of 32. Use `VK_NV_device_diagnostic_checkpoints` for GPU crash breadcrumbs during development.

**AMD:** RDNA2+ supports `VK_EXT_mesh_shader`. Wavefront size 64 on RDNA — size compute dispatches to 64 threads. `VK_AMD_shader_early_and_late_fragment_tests` allows early-Z AND late-Z in the same pass.

---

## 17. Bindless Textures

With `VK_EXT_descriptor_indexing`, allocate one large descriptor array containing all block textures, bind it once per frame, index into it from the shader:

```glsl
layout(set = 0, binding = 0) uniform sampler2D blockTextures[4096];
vec4 color = texture(blockTextures[quadData.textureId], uv);
```

Eliminates all per-draw descriptor binding overhead. For macOS (Tier 1), fall back to a traditional texture atlas since MoltenVK's bindless support is limited.

---

## 18. Temporal Anti-Aliasing (TAA)

Voxy bolts TAA on as an optional shader patch with no dedicated velocity buffer, producing ghosting artifacts.

**Velocity buffer:** `VK_FORMAT_R16G16_SFLOAT` render target written during the geometry pass. Each fragment writes `currentNDC.xy - reprojectedPreviousNDC.xy`. For static LoD geometry this is just camera motion from the delta between current and previous MVP matrices.

**TAA resolve pass (fullscreen compute):**
1. Sample current frame color at current pixel
2. Reproject using velocity buffer to find last frame position
3. Sample history buffer at reprojected position
4. Clamp history to neighborhood color AABB of current frame (prevents ghosting)
5. Blend: `output = lerp(history, current, 0.1)`

**Jitter:** Offset the projection matrix by a sub-pixel Halton sequence jitter (8-sample) each frame. The velocity buffer must account for this jitter.

---

## 19. Depth Buffer Interop with Minecraft

Your LoD geometry must depth-test against Minecraft's vanilla terrain and land in same presented frame. This project supports Minecraft 26.2+ only, so depth interop is Vulkan-only. Keep a `DepthInterop` interface to isolate engine integration details, but there is exactly one production implementation:

```kotlin
interface DepthInterop {
    fun acquireDepthImage(): VkImage
    fun releaseDepthImage()
}

class DepthInteropImpl : DepthInterop = VulkanDepthInterop()
```

The renderer only references `DepthInterop` — it never knows which implementation it is talking to.

### `VulkanDepthInterop` (26.2+)

On NeoForge 26.2+, Minecraft's renderer exposes a Vulkan depth attachment directly. No interop extensions required.

1. After Minecraft renders opaque terrain for current frame (mixin into `LevelRenderer`), copy depth buffer into your own `VK_FORMAT_D32_SFLOAT` image
2. Use your copy as the depth attachment with `VK_ATTACHMENT_LOAD_OP_LOAD`
3. Your LoD geometry depth-tests against vanilla terrain — sections behind nearby chunks are correctly occluded
4. In same frame, blend your color output back into Minecraft's color target

Minecraft now uses reverse depth buffer rendering, and so does this renderer. Keep depth conventions identical across both pipelines (`minDepth=1.0`, `maxDepth=0.0`, `GREATER` compare op, depth clear `0.0`). No depth-range remap is required.

Use a stencil mask as a conservative coverage mask: write `stencil=1` for pixels already covered by vanilla terrain, then enable stencil test in the LoD pass to prevent foreground overdraw.

**Translucency (Fabulous/Fancy):** Minecraft's translucent geometry (water, stained glass) may write depth to a separate framebuffer attachment not captured by the opaque depth copy. Without a fix, stencil=1 is never written for those pixels and LoD geometry can bleed through foreground water. Fix this with a second mixin injection point:

```kotlin
@Mixin(LevelRenderer::class)
abstract class LevelRendererMixin {

    @Inject(method = "renderChunkLayer", at = At("RETURN"))
    private fun onAfterOpaqueLayer(renderType: RenderType, ...) {
        if (renderType == RenderType.solid() || renderType == RenderType.cutout()) {
            LodRenderer.updateDepthStencilFromVanilla()
        }
    }

    @Inject(method = "renderChunkLayer", at = At("RETURN"))
    private fun onAfterTranslucentLayer(renderType: RenderType, ...) {
        if (renderType == RenderType.translucent()) {
            LodRenderer.extendStencilForTranslucency()
        }
    }
}
```

---

## 20. Render Graph

As the pipeline grows (Hi-Z build, traversal, phase 1 cull, phase 2 cull, opaque draw, translucent sort, TAA, composite), manually tracking barriers becomes error-prone.

A render graph represents all passes and their resource dependencies as a DAG. You declare reads and writes per pass; the graph automatically inserts minimum `vkCmdPipelineBarrier2` calls, transitions image layouts, and schedules async compute passes on the compute queue.

```rust
impl RenderGraph {
    fn add_pass(&mut self, name: &str, reads: &[ResourceId], writes: &[ResourceId], cb: PassFn);
    fn compile(&self) -> CompiledGraph;  // topological sort, insert barriers, assign queues
    fn execute(&self, cmd: vk::CommandBuffer, graph: &CompiledGraph);
}
```

This pays off immediately when adding async compute — the graph automatically schedules the cull pass on the compute queue while the graphics queue is busy.

---

## 21. Translucent Rendering

Voxy sorts translucent sections by Manhattan distance using a GPU prefix sum. Keep this approach — it's correct and efficient.

1. Each section writes its distance bucket into a histogram buffer (1024 buckets)
2. A compute shader runs an exclusive prefix sum over the histogram
3. Each section uses its bucket's prefix sum value as its draw command index, then atomically increments the bucket counter

O(n), entirely on the GPU, no CPU readback.

---

## 22. Performance Summary — Voxy vs Your Mod

| Feature | Voxy | Your Mod |
|---|---|---|
| Graphics API | OpenGL 4.6 | Vulkan 1.3 |
| Language | Java | Kotlin 2.2+ (mod layer) + Rust (renderer) |
| Kotlin compiler | K1 (legacy) | K2 (default, up to 94% faster compilation) |
| Mod boundary | N/A | FFM (Java 22+, JIT-inlinable, `isTrivial()`) |
| Build system | Gradle + Groovy | Gradle 8 + Kotlin DSL + version catalogs + config cache |
| Annotation processing | kapt (maintenance mode) | KSP (2× faster, incremental) |
| Error handling | Exceptions | Arrow 2.0 `Either` + `Resource` |
| Type safety | Raw primitives | `@JvmInline` value classes for all handles |
| Async | Java threads | kotlinx-coroutines + structured concurrency |
| Code quality | None | ktlint + detekt + `allWarningsAsErrors` |
| Testing | JUnit | Kotest + property-based testing |
| GC | G1GC (50–200ms pauses) | ZGC + Generational (<1ms pauses) |
| macOS support | No | Yes (MoltenVK) |
| Multi-loader | Fabric only | Fabric + NeoForge |
| Depth precision | Standard Z | Reverse-Z + infinite far plane |
| Culling granularity | Section (32³) | Meshlet (64–128 quads) on Tier 3 |
| Traversal | Fixed 5 iterations | Persistent threads, adaptive |
| Async compute | No | Yes (Tier 2+) |
| Mesh shaders | No | Yes (Tier 3) |
| Greedy meshing | CPU scanline (Java) | CPU bitwise + SIMD (Rust + rayon + wide) |
| LoD downsampling | Most opaque block | Weighted color average |
| TAA | Optional patch | First-class with velocity buffer |
| Storage | LMDB (C, resize lock) | fjall (pure Rust LSM-tree, no C FFI) |
| Section cache | N/A | papaya (lock-free reads, no RwLock) |
| HashMap hasher | N/A | foldhash via hashbrown (~2× faster on u64 keys) |
| Allocator | JVM GC | mimalloc (2–4× faster multithreaded allocation) |
| Channels | N/A | kanal (fastest MPSC in Rust benchmarks) |
| Bindless textures | No | Yes (Tier 2+) |
| Render graph | No | Yes |
| Frame pipelining | No | Yes (timeline semaphores) |
| Memory safety | JVM GC | Rust ownership (GPU resources verified at compile time) |

---

## 23. Implementation Roadmap

**Phase 1 — Foundation + Contract Freeze**
- Gradle 8 + Kotlin DSL, version catalogs, configuration cache, KSP, Stonecutter setup
- ktlint + detekt + `allWarningsAsErrors` configured from day one
- Kotest with FFM layout verification tests
- Freeze native contracts before feature work: 5 FFM entry points, `RecordFrameResult` codes, `CameraUniforms` layout, `HostVulkanContext`/`HostFrameContext` layouts, `SectionKey` packing, and `lod_ingest_chunk` ownership/lifetime rules
- Rust workspace, `lod-ffi` crate with 5 FFM entry points, `mimalloc` global allocator
- Native library extraction + `System.load()` at mod init
- `@JvmInline` value classes for all Vulkan handles and `SectionKey`
- Arrow `Resource` for native library lifecycle management
- Coroutine scope + `Channel<ChunkEvent>` pipeline for chunk ingest
- `lod_ingest_chunk` with `free_fn`/`free_ctx` zero-copy lifetime contract (Section 8)
- `lod_record_frame` returning `RecordFrameResult`; record-only path (no acquire/present); `isTrivial()` (Section 4)
- Dedicated storage thread in `lod-data` with `kanal::bounded(4096)`; rayon pool is CPU-only (Section 8)
- Vulkan renderer init via `ash` + `gpu-allocator` on host-provided device/queues, capability detection, Apple Silicon vendor detection for reset budget (Section 14)
- Reverse-Z depth state wired from day one (`minDepth=1.0`, `maxDepth=0.0`, `GREATER` compare, depth clear `0.0`)
- Basic section data model in Rust, `fjall` storage, `papaya` + `hashbrown`/`foldhash` section cache — buffers allocated for `MAX_LOD_LEVELS`; exact sizing deferred until LoD selection function is defined (see Section 23)
- CPU binary greedy mesher in Rust (`rayon` parallel across 6 faces, `wide` for SIMD bitmask ops)
- Simple forward render pass (no culling, just draw everything)
- Vulkan depth interop with Minecraft including translucent mixin injection (Section 19)
- Tracy instrumentation (`--tracy`) with per-pass GPU timing zones and baseline captures

**Phase 2 — Culling**
- Hi-Z pyramid build
- Frustum cull compute shader
- Hi-Z occlusion cull
- Indirect draw buffer with zero-count fallback (macOS compatible)
- Node graph + BFS traversal (start with fixed iterations like Voxy, upgrade later)

**Phase 3 — Quality**
- Weighted color averaging mipper
- TAA with velocity buffer + projection jitter
- Translucent sorting

**Phase 4 — Performance**
- Async compute overlap (Tier 2+)
- Persistent GPU thread traversal
- Render graph for automatic barrier management
- Bindless textures (Tier 2+)
- Enforce per-pass and frame-level budgets using Tracy GPU timings (p50/p95 targets per capability tier)

**Phase 5 — Bleeding Edge**
- Mesh shaders + meshlet clustering (Tier 3)
- GPU-driven meshing (Tier 3)
- Per-meshlet backface + occlusion culling (Tier 3)

---

## 24. Deferred Decisions

These decisions are explicitly deferred — not unresolved, but intentionally postponed until the prerequisite work is in place.

**Frame hook placement across Vanilla/Sodium/Iris**
Renderer records into host frame, so hook point must be after opaque/cutout depth is valid and before translucent/post. Exact injection points differ across Vanilla/Sodium/Iris variants. Defer final hook matrix until compatibility tests run on all supported pipelines.

**Apple Silicon reset budget tuning**
The 2,048-slot/frame reset budget (Section 14) is a conservative starting point. The debug counter added in Phase 1 will show real-world overflow frequency. Revisit the budget value — and whether prefix-sum compaction is warranted — once profiling data from macOS hardware is available.

**Raw RGB9E5 color path at LoD 4+**
Post-v1 optimization. The weighted color mipper (Section 7) is sufficient for v1. When implemented: LoD 4+ sections store pre-integrated RGB9E5 color instead of block state IDs, eliminating the atlas lookup at distance. The vertex format and shader for raw-color sections differ from block-state sections — this is one pipeline variant, not a foundational split. Implementation note: section data must be invalidated and re-mipped whenever biome color data changes (e.g. mods that alter biome colors at runtime).

**Draw buffer compaction via prefix sum**
Deferred until profiling shows need. The current indirect buffer strategy (Section 14) uses `instanceCount=0` for culled sections, which drivers skip cheaply. Compaction via prefix sum adds a GPU sync point before every draw; at typical visible section counts the sync bubble likely costs more than iterating the sparse buffer. Revisit if profiling at max render distance shows the sparse buffer causing measurable overhead.

**Buffer sizing (node graph, indirect draw, papaya cache)**
Deferred until the LoD selection function (screen-space size threshold) is defined. Loaded section count per LoD ring — and therefore all buffer sizes within the `MAX_LOD_LEVELS` allocation ceiling — depends on ring thickness, which is determined by the screen-space threshold. Buffers are allocated for `MAX_LOD_LEVELS` at init; exact sizing is a follow-on task.

---

## 25. Key Terminology Reference

**Arrow** — A functional programming library for Kotlin. Arrow 2.0 focuses on `Either<Error, Value>` for typed error handling and `Resource<T>` for safe acquire/release lifecycle management.

**Configuration cache** — A Gradle feature that serializes the task graph after the first build and skips the configuration phase on subsequent builds. 30–60% faster incremental builds.

**Context parameters** — A Kotlin 2.2 language feature that allows functions to declare implicit dependencies resolved from the call site's context, without adding them as explicit parameters.

**detekt** — A Kotlin static analysis tool that catches code smells, complexity violations, and potential bugs beyond what the compiler checks.

**FFM** — Foreign Function & Memory API. Java 22+ standard API for calling native code and managing off-heap memory. Replaces JNI. `MethodHandle` downcalls can be JIT-inlined; `MemorySegment` + `Arena` provide lifetime-scoped off-heap memory with no GC involvement.

**fjall** — A pure Rust embedded key-value storage engine using an LSM-tree. Functionally equivalent to RocksDB but with no C++ FFI dependency.

**foldhash** — A non-cryptographic hash algorithm adopted by `hashbrown` in October 2024 as its default hasher. ~2× faster than SipHash on integer keys.

**K2 compiler** — The rewritten Kotlin compiler frontend introduced in Kotlin 2.0. Up to 94% faster compilation, powers IntelliJ IDEA's analysis engine in K2 mode.

**kanal** — A Rust channel library consistently benchmarked as the fastest MPSC/MPMC channel implementation.

**Kotest** — A Kotlin-native test framework with first-class coroutines and property-based testing via `checkAll` + `Arb` generators.

**KSP** — Kotlin Symbol Processing. The modern replacement for `kapt`. Runs directly on Kotlin IR, 2× faster, supports incremental processing. `kapt` is in maintenance mode.

**ktlint** — Kotlin's de facto standard code formatter. Enforces official Kotlin coding conventions with zero configuration, analogous to `gofmt`.

**mimalloc** — Microsoft's general-purpose memory allocator. Uses thread-local free lists to eliminate lock contention. 2–4× faster than glibc malloc in multithreaded workloads.

**papaya** — A concurrent `HashMap` for Rust using hazard pointers for lock-free reads. Unlike `dashmap` (sharded `RwLock`), readers never acquire any lock.

**Property-based testing** — A testing technique where the framework generates hundreds of random inputs and verifies invariants hold across all of them. Kotest's `checkAll` + `Arb` implements this.

**Value class** — A Kotlin class annotated with `@JvmInline` that wraps a single value. Compiles to the raw primitive type at the JVM level — zero allocation, zero overhead.

**wide** — A Rust crate providing portable SIMD types (`u32x8`, `f32x8`, etc.) on stable Rust. `std::simd` is still nightly-only.

**ZGC** — Z Garbage Collector. A concurrent JVM GC that keeps pause times under 1ms regardless of heap size. G1GC (Minecraft's default) can pause for 50–200ms.

**AABB** — Axis-Aligned Bounding Box. A box defined by min/max XYZ coordinates, always aligned to world axes. Used for frustum and occlusion culling.

**Barrier** — A Vulkan synchronization primitive that tells the GPU "finish all writes of type X before any reads of type Y proceed."

**BFS** — Breadth-First Search. Traversal strategy that processes all nodes at depth N before any at depth N+1.

**Bindless** — A rendering technique where all textures are bound once in a large array and indexed dynamically in shaders.

**Descriptor** — Vulkan's term for a shader resource binding (texture, buffer, sampler). Descriptors are grouped into descriptor sets.

**Hi-Z / HZB** — Hierarchical Z-Buffer. A mip pyramid of the depth buffer used for occlusion culling.

**Indirect draw** — A draw call where parameters come from a GPU buffer rather than the CPU. Enables GPU-driven rendering.

**LSM-tree** — Log-Structured Merge-tree. Writes go to memory first, then are merged to disk in sorted runs. Avoids random writes.

**Meshlet** — A small cluster of triangles (64–128) with its own bounding volume. Used with mesh shaders for fine-grained GPU culling.

**MoltenVK** — A library that implements the Vulkan API on top of Apple's Metal API, enabling Vulkan on macOS and iOS.

**Persistent mapping** — Keeping a GPU buffer mapped to CPU memory permanently. Eliminates map/unmap overhead for staging buffers.

**Prefix sum** — Given [a, b, c, d], produces [0, a, a+b, a+b+c]. Used for GPU sorting and compaction without CPU readback.

**Render graph** — A DAG representing all render passes and their resource dependencies. Used to automatically insert barriers and schedule work across queues.

**Reverse-Z** — A depth buffer convention where near=1.0 and far=0.0, improving floating-point precision at distance.

**SPIR-V** — The binary shader format Vulkan uses. Compiled from GLSL at build time using shaderc.

**Staging buffer** — A CPU-visible GPU buffer used as an intermediate for uploading data to GPU-only memory.

**Subgroup** — A group of shader invocations that execute in lockstep (warp on NVIDIA = 32, wavefront on AMD = 64). Subgroup operations are faster than shared memory.

**TAA** — Temporal Anti-Aliasing. Accumulates multiple jittered frames to reconstruct sub-pixel detail. Requires a velocity buffer for correct reprojection.

**Timeline semaphore** — A Vulkan semaphore with a monotonically increasing counter. Enables fine-grained CPU-GPU and GPU-GPU synchronization.

**VMA** — Vulkan Memory Allocator. AMD's open-source library for GPU memory management. Replaced in this project by `gpu-allocator` (pure Rust).
