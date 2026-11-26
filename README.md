![LuxStride prism logo with 1.66× cold chunk lighting, 1.65× sky flood and 100% vanilla parity at tested checkpoints](docs/images/banner.png)

# LuxStride

![Minecraft 26.3](https://img.shields.io/badge/Minecraft-26.3-4d854a)
![Fabric Loader 0.19.5 or later](https://img.shields.io/badge/Fabric_Loader-0.19.5%2B-c6bba5)
![Java 25](https://img.shields.io/badge/Java-25-e88b44)
[![MIT License](https://img.shields.io/badge/License-MIT-68afd4)](LICENSE)
![Client and server](https://img.shields.io/badge/Environment-Client_%26_Server-687fba)

LuxStride is a Fabric mod for Minecraft 26.3 that reduces the cost of vanilla sky and block lighting during chunk generation and block updates. It batches propagation, reuses local lookups, and speeds up finding and seeding light sources. Live dedicated-server tests matched vanilla lighting bit for bit at every recorded checkpoint.

## Installation

Install **Minecraft 26.3**, **Java 25** or newer, **Fabric Loader 0.19.5** or newer, and **Fabric API 0.164.0** or newer for Minecraft 26.3. Place `luxstride-0.1.0.jar` and Fabric API in the instance’s `mods/` directory. LuxStride runs on dedicated servers and in client instances, including single-player’s integrated server. [GitHub Releases](https://github.com/bejulian1/luxstride/releases)

## Dedicated-server benchmarks

Measured on an AMD Ryzen 7 2700X with Java 25.0.4.1+1, Fabric Loader 0.19.5, Fabric API 0.164.0+26.3, G1 GC, a 2–4 GiB heap, and four active processors per JVM. Each profile ran in a fresh server JVM and world with the same observer and settings. L1 generated 169 cold chunks after a disjoint 25-chunk warm-up. L2 opened and closed a 64×64 roof, and L3 switched 1,024 light sources. L2 and L3 used four warm-up and 16 scored on/off cycles.

Each cell gives **Fabric baseline → treatment** and preserves the CSV precision. `runLightUpdatesWallMs` is cumulative propagation wall time. `lightingWorkWallMs` also includes the worker time for initializing and lighting chunks. MSPT is milliseconds per tick. L1 records one tick covering the generation fixture, so its mean and p95 are identical. L2 and L3 record 32 ticks and use nearest-rank percentiles.

### LuxStride 0.1.0

The two repetitions ran in opposite orders. Repetition 1 ran the baseline first, and repetition 2 ran LuxStride first.

| Scene | Rep | `runLightUpdatesWallMs` | `lightingWorkWallMs` | `meanMspt` | `p95Mspt` |
| --- | ---: | ---: | ---: | ---: | ---: |
| L1 · Cold chunk generation | 1 | 489.903472 → 293.636159 | 568.726121 → 372.391635 | 11505.957407 → 11389.25566 | 11505.957407 → 11389.25566 |
| L1 · Cold chunk generation | 2 | 543.06331 → 327.077902 | 631.228049 → 398.993181 | 12166.538044 → 11166.188492 | 12166.538044 → 11166.188492 |
| L2 · Sky flood | 1 | 2499.598998 → 1557.631351 | 2499.598998 → 1557.631351 | 97.0889876875 → 68.02267028125 | 158.760324 → 104.893224 |
| L2 · Sky flood | 2 | 2576.834706 → 1511.176426 | 2576.834706 → 1511.176426 | 101.70424140625 → 69.151640875 | 162.595248 → 103.749424 |
| L3 · Block-light grid | 1 | 1007.910465 → 659.078701 | 1007.910465 → 659.078701 | 36.041038375 → 25.227461125 | 47.680347 → 31.778811 |
| L3 · Block-light grid | 2 | 1001.229693 → 838.022106 | 1001.229693 → 838.022106 | 35.74286803125 → 30.1323461875 | 47.3026 → 41.372292 |

The banner’s **1.66× cold chunk lighting** and **1.65× sky flood** figures divide the baseline mean by the LuxStride mean for `runLightUpdatesWallMs` across the two pairs. Source timings are from `bench/build/runs/r45-server/paired.csv`.

### LuxStride 0.1.0 with Lithium 0.26.2 and TickSight 0.1.0

The full dedicated-server stack ran once per scene, with the Fabric-only baseline first. The timings reflect the combined stack.

| Scene | Rep | `runLightUpdatesWallMs` | `lightingWorkWallMs` | `meanMspt` | `p95Mspt` |
| --- | ---: | ---: | ---: | ---: | ---: |
| L1 · Cold chunk generation | 1 | 559.138917 → 393.859975 | 661.498902 → 491.37771 | 11923.573432 → 11285.887602 | 11923.573432 → 11285.887602 |
| L2 · Sky flood | 1 | 2766.170505 → 1580.477553 | 2766.170505 → 1580.477553 | 106.98268515625 → 66.5495106875 | 189.329887 → 102.980396 |
| L3 · Block-light grid | 1 | 997.619042 → 715.12233 | 997.619042 → 715.12233 | 34.66132621875 → 26.43184671875 | 46.661333 → 36.299331 |

Source timings are from `bench/build/runs/r45-stack/paired.csv`.

### Bit-exact vanilla parity

All three SHA-256 streams (sky light, block light, and sky-source heights) matched vanilla **at 100% of recorded checkpoints**. Each cell counts matches per repetition.

| Scene | LuxStride rep 1 | LuxStride rep 2 | Full stack rep 1 |
| --- | ---: | ---: | ---: |
| L1 · Cold chunk generation | 1/1 | 1/1 | 1/1 |
| L2 · Sky flood | 33/33 | 33/33 | 33/33 |
| L3 · Block-light grid | 33/33 | 33/33 | 33/33 |
| L4 · Adversarial gallery | **99/99** | **99/99** | **99/99** |

The gallery covered 71 Overworld, 14 Nether, and 14 End checkpoints, including occluding shapes, source changes, section boundaries, packet encoding, and an Overworld save/unload/reload sequence. L4 was the correctness run. Each L1–L3 performance replay also matched its profile’s final parity snapshot. The verdicts are recorded in `comparisons.json` beside each paired CSV. [Benchmark runner and methodology](bench/README.md)

## Configuration

LuxStride creates `config/luxstride.json` on first launch. Edit it in the instance or server directory and restart to apply changes. The master `enabled` setting and all six modules default to `true`, including omitted keys. Set `enabled` to `false` to turn off the optimizations. Use JSON booleans. Invalid configuration falls back to vanilla lighting and logs the reason.

| Key | What it controls |
| --- | --- |
| `queues` | Batched propagation and paired decrease/increase queues. |
| `section_lookup` | Reuses light-section lookups within a propagation batch. Requires `queues`. |
| `state_opacity` | Optimizes block-state lookups where supported and skips shape work for two empty occlusion faces. Requires `queues`. |
| `nibble_access` | Uses direct packed 4-bit light reads and writes in supported data layers. Requires `queues`. |
| `sky_columns` | Jumps over empty sections when finding sky-source heights and seeds open skylight columns in bulk. |
| `block_sources` | Skips section palettes with no emitters and queues emitting blocks in vanilla order. |

### Commands

| Command | Effect |
| --- | --- |
| `/luxstride status` | Report the active module count. |
| `/luxstride modules` | Show module states, automatic disable reasons, and the Lithium lookup fallback. |
| `/luxstride stats` | Show optimization counters. |
| `/luxstride reset` | Clear the counters. Requires game master permissions. |

## Compatibility

| Mod | Version | Behavior and verification |
| --- | --- | --- |
| Lithium | 0.26.2 | Dedicated-server stack passed exact lighting parity. LuxStride uses the normal chunk-state lookup with Lithium and keeps the empty-shape shortcut. |
| TickSight | 0.1.0 | Dedicated-server stack passed exact lighting parity. |
| FerriteCore | 9.0.0 | Coexistence smoke-tested on a dedicated server. |
| Sodium | 0.9.3-beta.1 | Client coexistence smoke-tested. |
| Lightshade | 0.0.1 | Client coexistence smoke-tested. LuxStride operates in the lighting engine. |
| SwiftDraw | 0.1.0 | Client coexistence smoke-tested. |
| ScalableLux or Starlight | Detected by mod ID | LuxStride automatically disables all optimization mixins at startup. Diagnostics report the detected conflict. |

## Build and test

Use Python 3.11+ and a Java 25 JDK. Launch a Minecraft 26.3 Fabric Loader 0.19.5 instance in Prism Launcher to populate its Minecraft and Fabric libraries. Place `fabric-api-0.164.0+26.3.jar` in `libs/` or install it in the Prism instance. Use `JAVA_HOME` to select a JDK, `LUXSTRIDE_PRISM_CACHE` for a custom Prism data directory, or `LUXSTRIDE_MODS` for a custom Fabric API directory.

```bash
python3 tools/build.py
python3 tools/test.py
```

The build writes `build/luxstride-0.1.0.jar`. Tests check the packaged metadata, icon and bytecode, then compare vanilla lighting against default and selectively disabled configurations under Fabric Knot. [Architecture](docs/ARCHITECTURE.md) · [Contributing](CONTRIBUTING.md) · [Changelog](CHANGELOG.md)

## License

LuxStride is released under the [MIT License](LICENSE).
