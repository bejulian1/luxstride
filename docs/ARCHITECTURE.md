# LuxStride architecture

LuxStride hooks Minecraft 26.3’s common lighting code on dedicated and integrated servers and in the client. Minecraft still schedules lighting work, owns the layer storage and publishes light changes. LuxStride batches the work inside those operations while preserving queue ordering, light values, storage representation and notifications.

## Propagation drains

`LightEngineQueueMixin` routes increases and decreases to `FastLightPropagation` and enters it once per drain. Its two `PairedLightQueue` ring buffers keep each packed block position and vanilla queue-entry word together in primitive arrays. FIFO order, work appended during a drain, decrease-before-increase scheduling and the processed-entry count are preserved.

- `PropagationSections` resolves updating light layers and optionally caches those lookups for the drain. With `nibble_access`, it reads and writes the packed 4-bit values of supported `DataLayer` objects. Writes preserve copy-on-write and materialize lazy layers when vanilla would. After callbacks that publish a light layer, propagation invalidates its section cache and reloads held sections before reusing them.
- `PropagationChunks` reuses local section references for eligible vanilla chunks. It rechecks whether a section contains only air on lookup. Custom chunk classes and debug worlds use normal chunk dispatch, and Lithium selects that lookup throughout propagation. Drain cleanup clears both LuxStride lookup caches.
- Neighbor steps inside a section reuse the current layer and compute the packed position and nibble index from precomputed offsets. At section boundaries, propagation looks up the neighbor section and follows vanilla’s sky-gap rules where applicable.
- For an interior voxel write, the affected-section set only needs the current section. The first write to each boundary pattern uses vanilla `SectionPos.aroundAndAtBlockPos` to preserve the section insertion order. Later writes with the same pattern reuse the recorded coverage until the next publication.
- The `state_opacity` shortcut checks `canOcclude()` and `useShapeForLightOcclusion()` inline. Two empty occlusion faces skip the shape comparison. Other pairs use vanilla’s directional face shapes and occlusion test.

## Light sources

`ChunkSkyLightSourcesMixin` wraps the column scan inside `ChunkSkyLightSources.fillFrom`. For supported chunks, `SkySectionIndex` checks each section’s current air count as it scans a column. It skips whole air-only sections and checks occlusion at the boundary when it reaches the next occupied section. Other chunk classes use the original scan.

`SkySourceSeeder` fills the writable sky layer with value 15 along exposed column stretches. It reads current and neighboring source heights as it visits each column and enqueues the same boundary work in the same order as vanilla. It materializes the layer on its first write, including an already-uniform 15 layer. `SkySourceUpdates` handles changes to cached source columns through the paired queues when both `sky_columns` and `queues` are active.

`BlockSourceScanner` asks each section palette whether it might contain an emitting state. It skips impossible sections and visits candidate voxels in the original section, Y, Z, X order. The scanner reuses a mutable emitter position and the last emitter state’s empty-shape result. `BlockLightEngineMixin` uses the scanner on supported vanilla chunk classes and delegates other chunks to the original source operation.

## Startup gating

`LuxStrideMixinPlugin` reads the config and Fabric mod IDs before applying mixins. `enabled` controls all optimization mixins. `section_lookup`, `state_opacity` and `nibble_access` depend on `queues`. `sky_columns` and `block_sources` can run independently of the batched drains. If Fabric detects `scalablelux` or `starlight`, the plugin disables the optimization mixins and records the reason for `/luxstride modules`. Lithium selects the normal chunk-state lookup while retaining the rest of the configured propagation path.

## Live parity oracle

The development observer runs deterministic scenarios through real dedicated-server APIs. It fences generation, dispatch and light-worker tasks before capturing a checkpoint. Each SHA-256 digest covers one uncompressed canonical stream with a versioned header, dimension, skylight flag, section bounds and chunk count. Chunks are serialized in signed X/Z order, with sections in ascending Y including the light padding sections.

| Stream | What contributes to its digest |
| --- | --- |
| SKY | Section status, layer storage form, raw skylight nibbles and resolved brightness. |
| BLOCK | Section status, layer storage form, raw block-light nibbles and resolved brightness. |
| Sky sources | All 256 signed sky-source heights per chunk in a fixed column order. |

The paired runner requires all three digests and checkpoint identities to match. Gzip frames and block-state palettes support coordinate-level diffs when they differ. The adversarial gallery also exercises the light-update packet codec and save/unload/reload behavior. The performance run’s final capture is checked against its corresponding parity replay. [Benchmark runner and methodology](../bench/README.md)
