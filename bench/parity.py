"""Decode LuxStride v1 canonical frames. All world coordinates use signed chunk keys."""

import gzip
import hashlib
import json
import re
import struct
from dataclasses import dataclass
from pathlib import Path


STREAMS = ("skyLightSha256", "blockLightSha256", "skySourcesSha256")
LAYERS = ("SKY", "BLOCK", "SOURCES")
SECTION = 4112
SHA = re.compile(r"[0-9a-f]{64}")
OPEN = -(1 << 31)


def read_json(path):
    with path.open(encoding="utf-8") as reader:
        return json.load(reader)


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False, allow_nan=False) + "\n", encoding="utf-8")


@dataclass(frozen=True)
class Index:
    path: Path
    hashes: dict


def indexes(path):
    if path.is_dir():
        path = path / ("result.json" if (path / "result.json").exists() else "vector.json")
    doc = read_json(path)
    if "header" in doc:
        parent_result = path.parent / "result.json"
        scene = read_json(parent_result)["scene"] if parent_result.exists() else doc.get("scene", "vector")
        return {(scene, doc["header"]["dimension"], doc["phase"]): Index(path, doc["hashes"])}
    found = {}
    for entry in doc["checkpoints"]:
        key = doc["scene"], entry["dimension"], entry["phase"]
        if key in found:
            raise ValueError(f"Duplicate checkpoint {key} in {path}")
        found[key] = Index(path.parent / entry["index"], entry["hashes"])
    return found


def frame(root, digest):
    if not SHA.fullmatch(digest):
        raise ValueError(f"Invalid frame digest {digest!r}")
    with gzip.open(root / "frames" / (digest + ".gz"), "rb") as reader:
        data = reader.read()
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f"Damaged frame {digest} in {root}")
    return data


class Palette:
    def __init__(self, data, header):
        self.min_y = header["min"] * 16
        self.max_y = header["max"] * 16
        padding = 16 if header["max"] - header["min"] > 2 else 0
        self.build_min, self.build_max = self.min_y + padding, self.max_y - padding
        count, = struct.unpack_from(">I", data)
        self.names = []
        offset = 4
        for _ in range(count):
            size, = struct.unpack_from(">I", data, offset)
            offset += 4
            self.names.append(data[offset:offset + size].decode("utf-8"))
            offset += size
        self.indices = memoryview(data)[offset:]
        if len(self.indices) != (self.max_y - self.min_y) * 512:
            raise ValueError("Invalid block-state palette length")

    def state(self, x, y, z):
        if not self.min_y <= y < self.max_y:
            return None
        index = ((y - self.min_y) << 8) | ((z & 15) << 4) | (x & 15)
        value, = struct.unpack_from(">H", self.indices, index * 2)
        return self.names[value]


def nibble(data, offset, i):
    return (data[offset + (i >> 1)] >> (4 * (i & 1))) & 15


def light_detail(data, i, palette, x, y, z):
    return dict(correct=bool(data[12]), enabled=bool(data[13]), sectionType=data[14], storageTag=data[15],
                raw=nibble(data, 16, i) if data[15] else "absent", brightness=nibble(data, 2064, i),
                outsideBuildHeight=not palette.build_min <= y < palette.build_max, state=palette.state(x, y, z))


def source_detail(height, palette, x, z):
    y = palette.build_min if height == OPEN else height
    return dict(height=height, boundary="open below world" if height == OPEN else "finite",
                y=y, state=palette.state(x, y, z), stateBelow=palette.state(x, y-1, z))


class Difference:
    def __init__(self, key, hashes, limit):
        self.limit = limit
        self.report = dict(scene=key[0], dimension=key[1], phase=key[2], hashes=hashes,
                           differingRecords=0, differingVoxels=0, differingSourceColumns=0, rows=[])

    def room(self):
        return len(self.report["rows"]) < self.limit

    def row(self, kind, **values):
        if self.room():
            self.report["rows"].append(dict(kind=kind, **values))

    def section(self, layer, key, sy, a, b, palettes):
        self.report["differingRecords"] += 1
        cx, cz = key
        base = dict(layer=layer, cx=cx, cz=cz, sy=sy)
        if a[:16] != b[:16]:
            x, y, z = 16*cx, 16*sy, 16*cz
            self.row("sectionMetadata", **base, x=x, y=y, z=z,
                     expected=light_detail(a, 0, palettes[0], x, y, z),
                     actual=light_detail(b, 0, palettes[1], x, y, z))
        # Skip equal byte pairs before expanding the two nibbles.
        for j in range(2048):
            if a[16+j] == b[16+j] and a[2064+j] == b[2064+j]:
                continue
            for i in (2*j, 2*j+1):
                if nibble(a,16,i) == nibble(b,16,i) and nibble(a,2064,i) == nibble(b,2064,i):
                    continue
                self.report["differingVoxels"] += 1
                if self.room():
                    x, y, z = cx*16+(i&15), sy*16+(i>>8), cz*16+((i>>4)&15)
                    self.row("voxel", **base, x=x, y=y, z=z,
                             expected=light_detail(a, i, palettes[0], x, y, z),
                             actual=light_detail(b, i, palettes[1], x, y, z))

    def sources(self, key, a, b, palettes):
        self.report["differingRecords"] += 1
        cx, cz = key
        for i, (left, right) in enumerate(zip(struct.unpack(">256i", a[8:]), struct.unpack(">256i", b[8:]))):
            if left != right:
                self.report["differingSourceColumns"] += 1
                x, z = cx*16+(i&15), cz*16+(i>>4)
                if self.room():
                    self.row("sourceColumn", layer="SOURCES", cx=cx, cz=cz, x=x, z=z,
                             expected=source_detail(left, palettes[0], x, z),
                             actual=source_detail(right, palettes[1], x, z))


def inspect_index(index, key):
    doc = read_json(index.path)
    header = doc["header"]
    if (header["dimension"], doc["phase"]) != key[1:] or doc["hashes"] != index.hashes:
        raise ValueError(f"Checkpoint descriptor disagrees with {index.path}")
    columns = {(col["cx"], col["cz"]): col for col in doc["columns"]}
    if len(columns) != len(doc["columns"]) or len(columns) != header["chunkCount"] or not columns:
        raise ValueError(f"Invalid column membership in {index.path}")
    return header, columns


def diagnose(diff, indexes_pair, key, changed):
    (ha, ca), (hb, cb) = [inspect_index(index, key) for index in indexes_pair]
    if ha != hb:
        diff.row("header", expected=ha, actual=hb)
    for coord in sorted(ca.keys() ^ cb.keys()):
        diff.row("columnMembership", cx=coord[0], cz=coord[1], expected=coord in ca, actual=coord in cb)
    for stream in changed:
        for coord in sorted(ca.keys() & cb.keys()):
            cols = ca[coord], cb[coord]
            if cols[0]["frames"][stream] == cols[1]["frames"][stream]:
                continue
            data = [frame(idx.path.parent, col["frames"][stream]) for idx, col in zip(indexes_pair, cols)]
            palettes = [Palette(frame(idx.path.parent, col["states"]), h)
                        for idx, col, h in zip(indexes_pair, cols, (ha, hb))]
            if stream == 2:
                if any(len(buf) != 1032 or struct.unpack_from(">ii", buf) != coord for buf in data):
                    raise ValueError(f"Invalid source frame at {coord}")
                diff.sources(coord, *data, palettes)
                continue
            for buf, h in zip(data, (ha, hb)):
                if len(buf) != (h["max"] - h["min"])*SECTION:
                    raise ValueError(f"Invalid light frame at {coord}")
            for sy in range(max(ha["min"], hb["min"]), min(ha["max"], hb["max"])):
                a, b = [memoryview(buf)[(sy-h["min"])*SECTION:(sy-h["min"]+1)*SECTION]
                        for buf, h in zip(data, (ha, hb))]
                if any(struct.unpack_from(">iii", rec) != (*coord, sy) for rec in (a,b)):
                    raise ValueError(f"Invalid section key at {coord}, {sy}")
                if a != b:
                    diff.section(LAYERS[stream], coord, sy, a, b, palettes)


def compare(expected, actual, limit=32):
    problems = []
    if not expected and not actual:
        return [{"kind": "emptyCheckpointSets"}]
    for key in sorted(expected.keys() | actual.keys()):
        a, b = expected.get(key), actual.get(key)
        if not a or not b:
            diff = Difference(key, {}, limit)
            diff.row("checkpointMembership", expected=a is not None, actual=b is not None)
        else:
            changed = [i for i, name in enumerate(STREAMS)
                       if a.hashes.get(name) != b.hashes.get(name) or not SHA.fullmatch(a.hashes.get(name) or "")]
            if not changed:
                continue
            hashes = {STREAMS[i]: dict(expected=a.hashes.get(STREAMS[i]), actual=b.hashes.get(STREAMS[i]))
                      for i in changed}
            diff = Difference(key, hashes, limit)
            try:
                diagnose(diff, (a, b), key, changed)
            except (OSError, EOFError, ValueError, IndexError, KeyError, struct.error) as error:
                diff.row("invalidFrameOrIndex", detail=str(error))
            if not diff.report["rows"]:
                diff.row("digestWithoutRecordDifference")
        problems.append(diff.report)
    return problems


def print_diff(problems):
    for problem in problems:
        where = " ".join(problem.get(k, "") for k in ("scene", "dimension", "phase"))
        for row in problem.get("rows", [problem]):
            if "x" in row:
                coords = ",".join(str(row[k]) for k in ("x", "y", "z") if k in row)
                print(f"{where} {row['layer']} ({coords}) {row['expected']} -> {row['actual']}", flush=True)
            else:
                print(f"{where} {row}", flush=True)
