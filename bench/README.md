# LuxStride dedicated-server lighting benchmark

The development-only Fabric observer runs on Minecraft 26.3, Fabric Loader 0.19.5 and Java 25. The runner gives every JVM a new world, binds it to `127.0.0.1` on port 0, sets seed 263 and keeps empty servers ticking. Each comparison uses the same observer, Fabric API, fixture and server configuration in both profiles.

## Run a suite

From the LuxStride project root, with a populated offline Loom cache and a built LuxStride JAR, run

```bash
python3 tools/run_bench.py --verify-control --out bench/build/round-2c
```

The defaults are all four scenes, `baseline,luxstride`, two repetitions and 16 scored cycles. The runner alternates the profile order AB/BA. With `--verify-control`, it compares an extra fresh vanilla parity run with repetition one's vanilla parity run before starting treatment. The first vanilla capture is also the reference for subsequent repetitions. The output directory must be empty.

| Scene | Fixture and checkpoints |
|---|---|
| `l1-chunkgen` | Generate 169 cold FULL chunks after a disjoint 25-chunk warm-up. A local datapack copies the cached 26.3 Overworld noise settings and sets `disable_mob_generation=true`. Structures are enabled. The timed interval includes ordered decoration, both cold lighting stages and the final fence. The checkpoint covers the entire 13×13 grid and both light padding sections. |
| `l2-sky-flood` | Close and reopen a 64×64 stone roof over a tiled fixture. Check the central sky receiver, capture the initial state and every scored half-cycle. |
| `l3-block-grid` | Switch 1,024 block-light sources on and off around fixed occluders. Capture the initial state and every scored half-cycle. |
| `l4-adversarial-parity` | Run the Overworld face, snow, power, filtering, source, section and packet phases. Save and release an isolated seam fixture, observe actual chunk unloads, reload it and remove/re-add the source. Repeat the room, shaft, section and packet phases in the Nether and End. Each dimension has its own snapshots. |

In L1 and the L4 Nether fixture, vanilla features can change blocks in neighboring chunks. The observer requests the FEATURES stage one chunk at a time in signed (chunk X, chunk Z) order across the footprint and its forced-ticket dependency ring. It then requests FULL chunks with the normal worker pool. This fixes the order of overlapping decorations and keeps terrain, structures and light sources in the generated world.

The L4 Overworld reload fixture opens a skylight shaft through the four flat-world layers in each sampled chunk. Light reaching the bottom padding gives vanilla a skylight array to save and reload while the block-light source tests the chunk seam above it.

L2–L4 use a plains flat Overworld with one bedrock layer and three stone layers. L2 and L3 warm up for four on/off cycles. One half-cycle runs per normal server tick. L1–L3 run separate parity and performance JVMs. The performance JVM saves its final snapshot after timing, and that snapshot must match its own parity replay. L4 runs correctness checkpoints only. To select a smaller run or the compatibility profile, use commands such as

```bash
python3 tools/run_bench.py --scenes l2-sky-flood --cycles 2 --reps 1 --out bench/build/flood
python3 tools/run_bench.py --profiles stack --scenes l4-adversarial-parity --reps 1 \
  --luxstride-jar /path/to/luxstride-0.1.0.jar \
  --lithium-jar /path/to/lithium.jar --ticksight-jar /path/to/ticksight.jar \
  --out bench/build/stack
```

Treatment-only selections automatically include vanilla as their reference. The runner discovers LuxStride in `build/` and Fabric API 0.164.0+26.3 in `libs/` or the Gradle cache. Override them with `--luxstride-jar` and `--fabric-api-jar`. Select the JDK and cache with `--java-home` and `--gradle-home`. The runner honors `JAVA_HOME` and `GRADLE_USER_HOME` and uses `~/.gradle` when no Gradle cache is specified. `--timeout-sec` controls the wall limit per launch and defaults to 7,200 seconds.

## Results

Each run directory contains the input manifest, staged JAR versions and hashes, server properties, logs, fixture descriptions, `result.json`, chronological `ticks.csv`, `gc.jfr`, and snapshot indexes. The indexes refer to deduplicated gzip frames in the adjacent `frames/` directory. Successful runs discard their temporary world. A failed launch retains its game directory.

The observer fences generation, dispatch and light-worker tasks before capture. Each snapshot hashes the uncompressed canonical SKY, BLOCK and sky-source streams. The layer streams include storage form, raw nibbles, resolved brightness and section metadata. The sources stream includes all 256 signed heights per chunk. The companion block-state palette supports coordinate-level diagnosis. The server packet phase exercises Minecraft's light-update codec directly.

Tick durations include fixture input, the light-work wait and the normal server tick. Setup, warm-up and snapshot writes are outside scored ticks. Allocation rates use HotSpot's server-thread byte counter divided by the sum of scored tick durations. GC counts include root `jdk.GCPhasePause` events intersecting these tick windows. Pause duration sums only their overlap. Percentiles use nearest rank. `lightingWorkWallMs` sums propagation and worker callback time. `lightingUnionWallMs` measures the union of those intervals and synchronous submission intervals.

- `summary.csv` has one row per JVM, including the mode and raw metrics.
- `paired.csv` has one row per metric, treatment and performance repetition. Delta is treatment minus baseline. Percent delta divides this by baseline and multiplies by 100.
- `comparisons.json` records the parity verdicts and median absolute-unit and percentage deltas across successful pairs, with percentage ranges. A zero baseline leaves the percentage empty.
- A mismatch exits **2** and produces `diff.json` with counts and the first 32 differences per checkpoint. Use `--diff-limit` to change that limit. Voxel rows identify both world coordinates and block states. Section metadata, source heights, missing chunks and missing checkpoints have distinct diagnostics. Failed comparisons stop the suite.

## Verify without starting Minecraft

The following commands compile the observer, check the Python entry point, write the three Java vectors and exercise the same comparator used by the suite. Run from the LuxStride project root. Use a fresh output directory for each comparison.

```bash
export JAVA_HOME="/path/to/jdk-25"
export GRADLE_USER_HOME="$HOME/.gradle"
(cd bench && ./gradlew compileJava --offline && \
  ./gradlew oracleSelfCheck --offline -PvectorDirectory="$PWD/build/vectors")
PYTHONPYCACHEPREFIX="$PWD/bench/build/pycache" python3 -m py_compile tools/run_bench.py bench/parity.py
python3 tools/run_bench.py --compare bench/build/vectors/baseline bench/build/vectors/baseline \
  --out bench/build/vector-match
python3 tools/run_bench.py --compare bench/build/vectors/baseline bench/build/vectors/changed \
  --out bench/build/vector-mismatch
```

The identical pair exits 0. The changed pair exits 2 and reports exactly one SKY brightness change, from 15 to 14 at world `(-13, 4, 37)`. Supply two existing run directories or snapshot index files to `--compare` to diagnose saved runs independently of Gradle.

| Stream | Published SHA-256 |
|---|---|
| SKY | `c6fb962054d8edd8c8ccb0b883dfbf656a475cafa7f4a7469509bc5bb5602d57` |
| BLOCK | `216dec8a5bad91d3e5418e132a428813670d301cd5aba34b9e24c0dd61d91b92` |
| Sky sources | `bcfb82d8cdbeb7733c0c4b96e1e8f0c556a9f93961c8f4b99c7ff8b967f3fc4b` |
