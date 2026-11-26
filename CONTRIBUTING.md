# Contributing to LuxStride

Open an issue for a reproducible bug, compatibility problem or performance regression. Include Minecraft, Java, Fabric Loader, Fabric API and LuxStride versions, relevant mod versions, a minimal reproduction and `/luxstride modules` output. Attach the relevant log excerpt after removing credentials and personal details. [Issue forms](https://github.com/bejulian1/luxstride/issues/new/choose)

Keep pull requests focused. Explain the change, how to reproduce the behavior, and which test profiles you ran. Run the build and test commands before submitting. For lighting changes, compare the affected dedicated-server scenes with vanilla and include parity verdicts. For performance claims, include hardware, JVM settings, fixture and paired timings. [Build and test](README.md#build-and-test) · [Benchmark runner](bench/README.md)

The icon and banner are generated with Python and Pillow. The banner uses DejaVu Sans and DejaVu Sans Bold by default. To use local TrueType font files, pass `--sans-font` and `--bold-font` to the banner script.

```bash
python3 tools/icons.py
python3 tools/render_docs_images.py
```

Contributions are distributed under the project’s MIT license. Follow the code of conduct in issues, reviews and pull requests. [MIT License](LICENSE) · [Code of conduct](CODE_OF_CONDUCT.md)
