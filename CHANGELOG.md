# Changelog

## [0.1.0](https://github.com/bejulian1/luxstride/releases/tag/v0.1.0)

First MIT release for Minecraft 26.3, Fabric Loader 0.19.5 and Java 25.

- Batch sky and block light propagation using paired queues, local section lookups, direct nibble access and empty-shape shortcuts.
- Jump through air sections when finding skylight sources, seed open columns in bulk and skip block-light scans for palettes without emitters.
- Configure six modules independently where supported and inspect them with `/luxstride`. ScalableLux and Starlight disable the optimization mixins automatically. Lithium retains its chunk-state lookup path.
- Verified all three lighting streams at every dedicated-server checkpoint, including 99/99 adversarial checkpoints with LuxStride alone and with Lithium 0.26.2 and TickSight 0.1.0.
