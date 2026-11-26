#!/usr/bin/env python3
"""Run the LuxStride dedicated-server benchmark or compare two saved parity captures."""

import argparse
import csv
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import shutil
import signal
import statistics
import subprocess
import sys
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[1]
BENCH = ROOT / "bench"
sys.dont_write_bytecode = True
sys.path.insert(0, str(BENCH))
import parity
from parity import read_json, write_json

SCENES = ("l1-chunkgen", "l2-sky-flood", "l3-block-grid", "l4-adversarial-parity")
PROFILES = {"baseline": ("fabric-api",), "luxstride": ("fabric-api", "luxstride"),
            "stack": ("fabric-api", "luxstride", "lithium", "ticksight")}
OVERWORLD = "minecraft:overworld"
DIMENSIONS = (OVERWORLD, "minecraft:the_nether", "minecraft:the_end")
API_VERSION = "0.164.0+26.3"
NOISE = "data/minecraft/worldgen/noise_settings/overworld.json"
WARMUP = 4


class Mismatch(Exception):
    pass


def sha(path):
    with path.open("rb") as reader:
        return hashlib.file_digest(reader, "sha256").hexdigest()


def selection(value, choices):
    values = [v.strip() for v in value.split(",")]
    if not values or not set(values) <= set(choices) or len(set(values)) != len(values):
        raise argparse.ArgumentTypeError(f"Expected distinct comma-separated values from {', '.join(choices)}")
    return values


def positive(value):
    result = int(value)
    if result < 1:
        raise argparse.ArgumentTypeError("Expected a positive integer")
    return result


def arguments():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--scenes", type=lambda x: selection(x, SCENES), default=",".join(SCENES))
    p.add_argument("--profiles", type=lambda x: selection(x, PROFILES), default="baseline,luxstride",
                   help="A fresh baseline is included for every treatment")
    p.add_argument("--reps", type=positive, default=2)
    p.add_argument("--cycles", type=positive, default=16, help="Scored on/off cycles in L2/L3 (4 warm-ups)")
    p.add_argument("--verify-control", action="store_true", help="Require two fresh baseline parity controls")
    p.add_argument("--timeout-sec", type=positive, default=7200, help="Wall time limit per dedicated JVM launch")
    p.add_argument("--java-home", type=Path, default=os.environ.get("JAVA_HOME") or
                   Path.home()/".local/share/jdks/jdk-25.0.4.1+1")
    p.add_argument("--gradle-home", type=Path, default=os.environ.get("GRADLE_USER_HOME") or
                   Path.home()/".gradle")
    for mod in ("luxstride", "fabric-api", "lithium", "ticksight"):
        p.add_argument(f"--{mod}-jar", type=Path)
    p.add_argument("--out", type=Path, help="Empty output directory (default bench/build/runs/<UTC time>)")
    p.add_argument("--compare", nargs=2, type=Path, metavar=("EXPECTED", "ACTUAL"),
                   help="Compare two existing result.json files, snapshot indexes or vector directories offline")
    p.add_argument("--diff-limit", type=positive, default=32, help="Maximum detail rows per mismatched checkpoint")
    return p.parse_args()


def observer_hash():
    paths = sorted(p for p in (BENCH / "src/main").rglob("*") if p.is_file())
    paths += [BENCH / name for name in ("build.gradle", "settings.gradle", "gradle.properties")]
    digest = hashlib.sha256()
    for path in paths:
        digest.update(str(path.relative_to(BENCH)).encode() + b"\0" + bytes.fromhex(sha(path)))
    return digest.hexdigest()


def artifacts(args):
    result = {}
    gradle_cache = args.gradle_home / "caches/modules-2/files-2.1/net.fabricmc.fabric-api/fabric-api"
    for mod in sorted(set().union(*(PROFILES[p] for p in args.profiles))):
        path = getattr(args, mod.replace("-", "_")+"_jar")
        if path is None and mod == "luxstride":
            path = ROOT / "build/luxstride-0.1.0.jar"
        if path is None and mod == "fabric-api":
            candidates = [ROOT / "libs" / f"fabric-api-{API_VERSION}.jar",
                          *sorted((gradle_cache / API_VERSION).glob(f"*/fabric-api-{API_VERSION}.jar"))]
            path = next((p for p in candidates if p.is_file()), None)
        if path is None or not path.expanduser().is_file():
            raise ValueError(f"Missing {mod} artifact. Supply --{mod}-jar PATH.")
        path = path.expanduser().resolve()
        with ZipFile(path) as jar:
            meta = json.loads(jar.read("fabric.mod.json"))
        if meta["id"] != mod:
            raise ValueError(f"{path} has mod ID {meta['id']!r}, expected {mod!r}")
        if mod == "luxstride" and meta["version"] != "0.1.0":
            raise ValueError(f"Expected LuxStride 0.1.0 in {path}")
        result[mod] = dict(path=str(path), version=meta["version"], sha256=sha(path))
    return result


def datapack(game, cache):
    jar = cache / "caches/fabric-loom/26.3/minecraft-extracted_server.jar"
    with ZipFile(jar) as source:
        settings = json.loads(source.read(NOISE))
        version = json.loads(source.read("version.json"))
    if version["id"] != "26.3" or settings.get("disable_mob_generation") is not False:
        raise ValueError(f"Unexpected stock Overworld noise settings in {jar}")
    settings["disable_mob_generation"] = True
    pack = game / "world/datapacks/luxstride_bench_worldgen"
    path = pack / NOISE
    path.parent.mkdir(parents=True)
    write_json(path, settings)
    fmt = version["pack_version"]
    number = [fmt["data_major"], fmt["data_minor"]]
    meta = pack / "pack.mcmeta"
    write_json(meta, {"pack": {"description": "Mob-free stock Overworld for LuxStride L1",
                               "min_format": number, "max_format": number}})
    return {str(p.relative_to(pack)): sha(p) for p in (meta, path)}


def server_properties(scene):
    cold = scene == SCENES[0]
    values = {"server-ip": "127.0.0.1", "server-port": 0, "level-name": "world", "level-seed": 263,
              "online-mode": "false", "pause-when-empty-seconds": 0, "max-tick-time": -1,
              "simulation-distance": 4, "view-distance": 6, "spawn-protection": 0,
              "level-type": "minecraft:normal" if cold else "minecraft:flat",
              "generate-structures": "true" if cold else "false"}
    if cold:
        values["initial-enabled-packs"] = "vanilla,file/luxstride_bench_worldgen"
    else:
        values["generator-settings"] = json.dumps(dict(biome="minecraft:plains", structure_overrides=[],
            layers=[dict(block="minecraft:bedrock", height=1), dict(block="minecraft:stone", height=3)]),
            separators=(",", ":"))
    return values


def expected_phases(scene, cycles, mode):
    if scene == SCENES[0]:
        return {OVERWORLD: ["cold"]}
    if scene in SCENES[1:3]:
        phases = [f"{action}-{i}" for i in range(1, cycles+1) for action in ("on", "off")]
        return {OVERWORLD: ["initial", *phases] if mode == "parity" else phases[-1:]}
    faces = [f"faces-{i}-{action}" for i in range(8) for action in ("insert","remove","reverse","extinguish")]
    snow = [f"snow-grow-{i}" for i in range(1,9)] + [f"snow-remove-{i}" for i in reversed(range(8))]
    power = ["power-on","power-settled","power-off","power-retracted","lamp-off-settled"]
    common = ["add","lower","compete","remove-one","remove-last","readd","shaft-cap","shaft-filter",
              "shaft-open","side-entry","section-empty","section-recreate","packet"]
    reload_phases = ["reload-before","reload-after","reload-remove","reload-readd"]
    return {d: ["initial", *(faces+snow+power if d == OVERWORLD else []), *common,
                *(reload_phases if d == OVERWORLD else [])] for d in DIMENSIONS}


def launch(command, env, directory, timeout):
    with (directory / "server.log").open("wb") as log:
        proc = subprocess.Popen(command, cwd=BENCH, env=env, stdout=log, stderr=subprocess.STDOUT,
                                stdin=subprocess.DEVNULL, start_new_session=True)
        try:
            status = proc.wait(timeout)
        except BaseException:
            # A single-use Gradle daemon can create its own session. The doFirst hook
            # identifies this run's owner even if Minecraft stalls before its first tick.
            groups = {proc.pid}
            owner_file = directory / "launch-owner.pid"
            if owner_file.is_file():
                owner = int(owner_file.read_text())
                try:
                    if owner == os.getpgid(owner):
                        groups.add(owner)
                except ProcessLookupError:
                    pass
            for sig in (signal.SIGTERM, signal.SIGKILL):
                for group in groups:
                    try:
                        os.killpg(group, sig)
                    except ProcessLookupError:
                        pass
                if sig == signal.SIGTERM:
                    try:
                        proc.wait(10)
                    except subprocess.TimeoutExpired:
                        pass
            proc.wait()
            raise
    if status:
        raise ValueError(f"Server launch exited {status}. See {directory/'server.log'}")


def validate(directory, scene, profile, mode, cycles, files):
    doc = read_json(directory / "result.json")
    required = dict(schema=1, scene=scene, profile=profile, mode=mode, cycles=cycles, warmup=WARMUP, seed=263)
    for field, value in required.items():
        if doc.get(field) != value:
            raise ValueError(f"{directory}: expected {field}={value!r}, got {doc.get(field)!r}")
    loaded = doc["mods"]
    for mod in set().union(*PROFILES.values()):
        wanted = mod in PROFILES[profile]
        if wanted != (mod in loaded) or (wanted and loaded[mod] != files[mod]["version"]):
            raise ValueError(f"{directory}: loaded {mod}={loaded.get(mod)!r} for {profile}")
    for mod, version in (("minecraft","26.3"),("fabricloader","0.19.5"),("luxstride_bench","0.1.0")):
        if loaded.get(mod) != version:
            raise ValueError(f"{directory}: expected {mod} {version}")
    if scene == SCENES[0] and "file/luxstride_bench_worldgen" not in doc["dataPacks"]:
        raise ValueError(f"{directory}: mob-free pack missing")
    phases = expected_phases(scene, cycles, mode)
    expected = {(scene,d,p) for d, names in phases.items() for p in names}
    captured = parity.indexes(directory)
    if expected != captured.keys():
        issue = dict(kind="checkpointCoverage", missing=sorted(expected-captured.keys()),
                     extra=sorted(captured.keys()-expected), run=str(directory))
        write_json(directory/"coverage.json", issue)
        raise Mismatch(issue)
    seen_frames = set()
    for key, index in captured.items():
        if any(not parity.SHA.fullmatch(index.hashes.get(name) or "") for name in parity.STREAMS):
            raise Mismatch(dict(kind="missingHash", checkpoint=key, hashes=index.hashes, run=str(directory)))
        header, columns = parity.inspect_index(index, key)
        sections = header["max"] - header["min"]
        for col in columns.values():
            if len(col["frames"]) != 3 or [len(records) for records in col["records"]] != [sections, sections, 1]:
                raise ValueError(f"{index.path}: incomplete section index at {col['cx']}, {col['cz']}")
            for digest in (*col["frames"], col["states"]):
                if digest not in seen_frames:
                    if not parity.SHA.fullmatch(digest) or not (directory/"frames"/(digest+".gz")).is_file():
                        raise ValueError(f"{index.path}: missing frame {digest}")
                    seen_frames.add(digest)
        if scene == SCENES[0] and (header["min"],header["max"],set(columns)) != (
                -5,21,{(x,z) for x in range(1024,1037) for z in range(1024,1037)}):
            raise ValueError(f"{directory}: invalid cold grid")
    metrics = doc["measurements"]
    expected_ticks = (1 if scene == SCENES[0] else
                      sum(len(p)-1 for p in phases.values()) if scene == SCENES[3] else 2*cycles)
    with (directory/"ticks.csv").open(encoding="utf-8", newline="") as reader:
        if len(list(csv.DictReader(reader))) != expected_ticks or metrics["sampleCount"] != expected_ticks:
            raise ValueError(f"{directory}: expected {expected_ticks} scored ticks")
    with (directory/"gc.jfr").open("rb") as reader:
        if reader.read(4) != b"FLR\0":
            raise ValueError(f"{directory}: invalid flight recording")
    return captured, metrics


def run_one(args, files, observer, scene, profile, mode, rep, directory):
    directory.mkdir(parents=True)
    game = directory / "game"
    mods = game / "mods"
    mods.mkdir(parents=True)
    for mod in PROFILES[profile]:
        target = mods / (mod+".jar")
        shutil.copyfile(files[mod]["path"], target)
        if sha(target) != files[mod]["sha256"]:
            raise ValueError(f"{mod} changed after validation")
    pack = datapack(game, args.gradle_home) if scene == SCENES[0] else {}
    properties = server_properties(scene)
    (game/"eula.txt").write_text("eula=true\n", encoding="utf-8")
    (game/"server.properties").write_text("".join(f"{k}={v}\n" for k,v in properties.items()), encoding="utf-8")
    settings = dict(scene=scene, profile=profile, mode=mode, cycles=args.cycles, warmup=WARMUP,
                    gameDir=os.path.relpath(game, BENCH), out=directory, launchOwnerFile=directory/"launch-owner.pid")
    command = ["./gradlew", "--offline", "--no-daemon", *(f"-P{k}={v}" for k,v in settings.items()), "runServer"]
    if observer_hash() != observer:
        raise ValueError("Observer changed during this suite")
    write_json(directory/"manifest.json", dict(repetition=rep, scene=scene, profile=profile, mode=mode,
               observerSourceSha256=observer, mods={m: files[m] for m in PROFILES[profile]},
               packFiles=pack, serverProperties=properties, javaHome=str(args.java_home),
               gradleHome=str(args.gradle_home), command=command))
    print(f"Running {scene} {profile} {mode} repetition {rep}", flush=True)
    launch(command, dict(os.environ, JAVA_HOME=str(args.java_home), GRADLE_USER_HOME=str(args.gradle_home)),
           directory, args.timeout_sec)
    captures, metrics = validate(directory, scene, profile, mode, args.cycles, files)
    if (game/"logs").is_dir():
        shutil.copytree(game/"logs", directory/"logs")
    shutil.rmtree(game)  # Only the newly created, verified run's disposable server world.
    return captures, metrics


def table(path, rows, first):
    columns = list(dict.fromkeys([*first, *(key for row in rows for key in row)]))
    with path.open("w", encoding="utf-8", newline="") as writer:
        csv_writer = csv.DictWriter(writer, fieldnames=columns)
        csv_writer.writeheader()
        csv_writer.writerows(rows)


def medians(pairs):
    groups = {}
    for row in pairs:
        key = row["scene"], row["profile"], row["metric"]
        groups.setdefault(key, []).append(row)
    rows = []
    for (scene, profile, metric), group in sorted(groups.items()):
        values = [r["percentDelta"] for r in group if r["percentDelta"] is not None]
        rows.append(dict(scene=scene, profile=profile, metric=metric, pairs=len(group),
                         medianDelta=statistics.median(r["delta"] for r in group),
                         medianPercentDelta=statistics.median(values) if values else None,
                         minPercentDelta=min(values, default=None), maxPercentDelta=max(values, default=None)))
    return rows


def run_suite(args):
    args.profiles = ["baseline", *(p for p in args.profiles if p != "baseline")]
    args.java_home = args.java_home.expanduser().resolve()
    args.gradle_home = args.gradle_home.expanduser().resolve()
    if not (args.java_home/"bin/java").is_file() or not (args.gradle_home/"caches").is_dir():
        raise ValueError("Expected a JDK and populated offline cache. Check --java-home and --gradle-home.")
    files, observer = artifacts(args), observer_hash()
    summaries, pairs, checks = [], [], []
    verdict = "error"

    def check(reason, expected, actual):
        problems = parity.compare(expected, actual, args.diff_limit)
        checks.append(dict(check=reason, checkpoints=len(expected), passed=not problems))
        if problems:
            parity.print_diff(problems)
            raise Mismatch(dict(check=reason, differences=problems))

    def one(scene, profile, mode, rep):
        path = args.out/scene/f"rep-{rep}"/profile/mode
        indexes, metrics = run_one(args, files, observer, scene, profile, mode, rep, path)
        summaries.append(dict(scene=scene, rep=rep, profile=profile, mode=mode, **metrics))
        return indexes, metrics

    try:
        for scene in args.scenes:
            reference = None
            if args.verify_control:
                reference, _ = one(scene, "baseline", "parity", 0)
            for rep in range(1, args.reps+1):
                order = args.profiles if rep%2 else list(reversed(args.profiles))
                parity_runs = {}
                for profile in order:
                    captured, _ = one(scene, profile, "parity", rep)
                    parity_runs[profile] = captured
                    if reference is None:
                        reference = captured  # First repetition starts with baseline.
                    else:
                        check(f"{scene} reference vs {profile} parity rep {rep}", reference, captured)
                if scene == SCENES[3]:
                    continue
                scores = {}
                for profile in order:
                    final, metrics = one(scene, profile, "performance", rep)
                    replay = {key: parity_runs[profile][key] for key in final}
                    check(f"{scene} {profile} performance vs parity rep {rep}", replay, final)
                    scores[profile] = metrics
                for profile in args.profiles[1:]:
                    for metric, baseline in scores["baseline"].items():
                        treatment = scores[profile][metric]
                        delta = treatment-baseline
                        pairs.append(dict(scene=scene, rep=rep, order=",".join(order), profile=profile, metric=metric,
                                          baseline=baseline, treatment=treatment, delta=delta,
                                          percentDelta=100*delta/baseline if baseline else None))
        verdict = "pass"
    except Mismatch as failure:
        verdict = "mismatch"
        write_json(args.out/"diff.json", failure.args[0])
        if "differences" not in failure.args[0]:
            print(failure.args[0], file=sys.stderr)
        print(f"Parity mismatch. See {args.out/'diff.json'}", file=sys.stderr)
        return 2
    finally:
        table(args.out/"summary.csv", summaries, ["scene","rep","profile","mode"])
        table(args.out/"paired.csv", pairs, ["scene","rep","order","profile","metric","baseline","treatment","delta","percentDelta"])
        write_json(args.out/"comparisons.json", dict(verdict=verdict, checks=checks, pairs=pairs, medians=medians(pairs)))
    return 0


def main():
    args = arguments()
    timestamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S.%fZ")
    args.out = (args.out or BENCH/"build/runs"/timestamp).expanduser().resolve()
    args.out.mkdir(parents=True, exist_ok=True)
    if any(args.out.iterdir()):
        raise ValueError(f"Output directory must be empty: {args.out}")
    if args.compare:
        a, b = [parity.indexes(p.expanduser().resolve()) for p in args.compare]
        issues = parity.compare(a, b, args.diff_limit)
        write_json(args.out/"comparisons.json", dict(verdict="mismatch" if issues else "pass",
                   expectedCheckpoints=len(a), actualCheckpoints=len(b)))
        if issues:
            write_json(args.out/"diff.json", dict(differences=issues))
            parity.print_diff(issues)
            return 2
        print(f"{len(a)} checkpoints match across all three streams")
        return 0
    return run_suite(args)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (OSError, ValueError, KeyError, BadZipFile, subprocess.TimeoutExpired) as error:
        sys.exit(f"Benchmark failed: {error}")
