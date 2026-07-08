# 20/20 Vision

A **blazingly fast level-of-detail (LoD) rendering mod for Minecraft**, built on **Vulkan** and **Rust** — engineered to render the world at massive view distances by replacing the game's per-chunk draw path with a modern, GPU-driven renderer.

> **Status:** in active development.

## The idea

Instead of one draw call per chunk, 20/20 Vision drives the entire world from the GPU: a compute-shader pipeline builds indirect draw commands, traverses a hierarchical LoD node graph, and culls aggressively — so the CPU issues a tiny, near-constant number of API calls no matter how far you can see.

Design goals (see [`ARCHITECTURE.md`](ARCHITECTURE.md) for the full report) include:

- **Vulkan-first** rendering (mesh shaders, async compute queues, timeline semaphores) rather than OpenGL
- **GPU-side meshing** to remove the CPU meshing bottleneck
- **Adaptive GPU traversal** of the LoD graph instead of fixed-iteration BFS
- **Hi-Z occlusion + per-meshlet backface culling**, reverse-Z depth for precision at distance
- First-class **TAA** with a dedicated velocity buffer

## Tech stack

**Kotlin** (mod logic) · **Rust** + **Vulkan** (renderer) · **Fabric** *and* **NeoForge** from a single source tree

## Multi-loader build

Built for both loaders using custom Gradle **convention plugins** (`build-logic`) and a version catalog, with a Nix-flake dev shell, commitlint/husky hooks, `git-cliff` changelogs, and Renovate automation.

```sh
./gradlew build            # build all loaders
```

---

Built by [Anshul Noori](https://github.com/anshulnoori).
