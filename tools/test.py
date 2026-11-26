#!/usr/bin/env python3
"""Check the LuxStride JAR against its sources and run the Java test suites."""

import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile

import env

JAVA_SOURCES, RESOURCES = (env.ROOT / directory for directory in env.SOURCE_DIRS)
TEST_SOURCES = env.ROOT / 'src/test/java'
TESTS = ('CoreTests', 'LightingEngineTests')
LANG = Path('assets/luxstride/lang')
LANGUAGES = ('en_us', 'nb_no', 'no_no')
ICON = 'assets/luxstride/icon.png'
MOD_FILE = 'fabric.mod.json'
MIXIN_FILE = 'luxstride.mixins.json'
PACKAGE = 'no.julian.luxstride.mixin'
PLUGIN = 'no.julian.luxstride.config.LuxStrideMixinPlugin'
INITIALIZER = 'no.julian.luxstride.LuxStrideMod'
MIXINS = {
    'DataLayerAccessor', 'PropagationStorageAccessor', 'LayerLightSectionStorageMixin',
    'SkyPropagationInvoker', 'SkyStorageInvoker',
    'ChunkSkyLightSourcesMixin', 'SkyLightEngineMixin', 'LightEngineQueueMixin', 'BlockLightEngineMixin',
}
CLIENT_REFERENCES = (b'net/minecraft/client/', b'net.minecraft.client.', b'net/fabricmc/fabric/api/client/')
TRANSLATION_KEY = re.compile(r'"(luxstride\.command\.[a-z_]+(?:\.[a-z_]+)*)"')
FORMAT_TOKEN = re.compile(r'%%|%(?:[1-9][0-9]*\$)?s|%')
# Keep the checked spellings out of the distributable source itself.
STALE = re.compile(rb'tick' rb'sight|all' rb'verk|lys' rb'vev|light' rb'bonks|\bcod' rb'ex\b', re.IGNORECASE)
PRIVATE = re.compile(
    rb'/ho' rb'me/|/run/me' rb'dia/|\b(?:clau' rb'de|gemi' rb'ni|(?:chat)?g' rb'pt|'
    rb'antigra' rb'vity|son' rb'net|open' rb'ai|anthro' rb'pic|ast' rb'ra|op' rb'us|hai' rb'ku)\b',
    re.IGNORECASE,
)


def read_json_object(jar, name):
    def object_with_unique_keys(pairs):
        obj = dict(pairs)
        if len(obj) != len(pairs):
            raise ValueError(f'{name} contains duplicate JSON keys')
        return obj

    def invalid_constant(constant):
        raise ValueError(f'{name} contains an invalid JSON value: {constant}')

    try:
        obj = json.loads(jar.read(name), object_pairs_hook=object_with_unique_keys, parse_constant=invalid_constant)
    except json.JSONDecodeError as error:
        raise ValueError(f'Invalid JSON in {name}: {error}') from error
    if not isinstance(obj, dict):
        raise ValueError(f'{name} must contain a JSON object')
    return obj


def check_metadata(jar, names):
    mod = read_json_object(jar, MOD_FILE)
    expected = {
        'schemaVersion': 1, 'id': 'luxstride', 'version': env.VERSION, 'name': 'LuxStride',
        'license': 'MIT', 'authors': ['Julian'], 'environment': '*', 'icon': ICON,
        'entrypoints': {'main': [INITIALIZER]}, 'mixins': [MIXIN_FILE],
        'depends': {
            'minecraft': f'={env.MINECRAFT_VERSION}',
            'fabricloader': f'>={env.LOADER_VERSION}', 'java': f'>={env.JAVA_RELEASE}',
            'fabric-api': '>=0.164.0',
        },
    }
    errors = [f'Unexpected {MOD_FILE} field {field}' for field, value in expected.items() if mod.get(field) != value]
    if type(mod.get('schemaVersion')) is not int:
        errors.append(f'{MOD_FILE} schemaVersion must be an integer')

    mixins = read_json_object(jar, MIXIN_FILE)
    expected = {
        'package': PACKAGE, 'plugin': PLUGIN, 'required': True, 'compatibilityLevel': 'JAVA_25',
        'injectors': {'defaultRequire': 1},
    }
    errors.extend(f'Unexpected {MIXIN_FILE} field {field}' for field, value in expected.items()
                  if mixins.get(field) != value)
    declared = mixins.get('mixins')
    if (not isinstance(declared, list) or any(not isinstance(name, str) for name in declared)
            or len(declared) != len(MIXINS) or set(declared) != MIXINS):
        errors.append(f'Expected exactly the declared common LuxStride mixins in {MIXIN_FILE}')
    if 'client' in mixins or 'server' in mixins:
        errors.append(f'{MIXIN_FILE} must declare mixins in its common list')

    required = {INITIALIZER, PLUGIN, *(f'{PACKAGE}.{name}' for name in MIXINS)}
    for classname in sorted(required):
        if classname.replace('.', '/') + '.class' not in names:
            errors.append(f'Missing JAR class: {classname}')
    return errors


def check_translations(jar, locale_paths):
    tables = [read_json_object(jar, name) for name in locale_paths]
    english = tables[0]
    errors = []
    for language, table in zip(LANGUAGES, tables, strict=True):
        if diff := sorted(set(table) ^ set(english)):
            errors.append(f'{language} keys differ from en_us: {diff}')
        for key, value in table.items():
            if not isinstance(value, str) or not value.strip():
                errors.append(f'{language} has an invalid translation for {key}')
                continue
            tokens = FORMAT_TOKEN.findall(value)
            if '%' in tokens:
                errors.append(f'{language} has an invalid placeholder for {key}')
            reference = english.get(key)
            if isinstance(reference, str):
                placeholders = Counter(token for token in tokens if token not in ('%%', '%'))
                expected = Counter(token for token in FORMAT_TOKEN.findall(reference) if token not in ('%%', '%'))
                if placeholders != expected:
                    errors.append(f'{language} placeholders differ from en_us for {key}')

    used_keys = set()
    for source in JAVA_SOURCES.rglob('*.java'):
        used_keys.update(TRANSLATION_KEY.findall(source.read_text(encoding='utf-8')))
    if missing := sorted(used_keys - set(english)):
        errors.append(f'Missing command translations: {missing}')
    if unused := sorted(set(english) - used_keys):
        errors.append(f'Unused command translations: {unused}')
    return errors


def check_source_fingerprint(jar):
    if env.SOURCE_FINGERPRINT not in jar.namelist():
        return ['JAR is missing source provenance. Run tools/build.py first.']
    if jar.read(env.SOURCE_FINGERPRINT) != env.source_fingerprint():
        return ['JAR was built from a different source tree. Run tools/build.py first.']
    return []


def check_compiled_classes(path, classes):
    expected = {file.relative_to(classes).as_posix(): file for file in classes.rglob('*.class')}
    with ZipFile(path) as jar:
        packaged = {name for name in jar.namelist() if name.endswith('.class')}
        errors = [f'Missing compiled production class: {name}' for name in sorted(expected.keys() - packaged)]
        errors.extend(f'Unexpected compiled class: {name}' for name in sorted(packaged - expected.keys()))
        errors.extend(f'Compiled production class differs: {name}' for name in sorted(packaged & expected.keys())
                      if expected[name].read_bytes() != jar.read(name))
    return errors


def check_archive(path):
    errors = []
    with ZipFile(path) as jar:
        names = set(jar.namelist())
        if len(names) != len(jar.namelist()):
            errors.append('JAR contains duplicate entries')
        errors.extend(check_source_fingerprint(jar))

        locale_paths = tuple((LANG / f'{language}.json').as_posix() for language in LANGUAGES)
        for name in (MOD_FILE, MIXIN_FILE, env.LICENSE.as_posix(), ICON, *locale_paths):
            if name not in names:
                errors.append(f'{name} is missing from the JAR')
                continue
            source = env.ROOT / env.LICENSE if name == env.LICENSE.as_posix() else RESOURCES / name
            if not source.is_file() or jar.read(name) != source.read_bytes():
                errors.append(f'{name} in the JAR differs from the source')

        if ICON in names:
            header = jar.read(ICON)[:24]
            png_ihdr = b'\x89PNG\r\n\x1a\n\x00\x00\x00\x0dIHDR'
            if len(header) != 24 or not header.startswith(png_ihdr):
                errors.append(f'{ICON} in the JAR is missing a valid PNG header')
            elif struct.unpack('>II', header[16:]) != (512, 512):
                errors.append(f'{ICON} in the JAR must be 512×512 pixels')

        if env.LICENSE.as_posix() in names:
            license_text = jar.read(env.LICENSE.as_posix())
            if not license_text.startswith(b'MIT License\n\nCopyright (c) 2026 Julian\n'):
                errors.append('The JAR license does not identify MIT and the 2026 Julian copyright')
        if set(locale_paths) <= names:
            errors.extend(check_translations(jar, locale_paths))
        if {MOD_FILE, MIXIN_FILE} <= names:
            errors.extend(check_metadata(jar, names))

        for name in sorted(names):
            encoded_name = name.encode('utf-8')
            contents = jar.read(name)
            if any(pattern.search(value) for pattern in (STALE, PRIVATE) for value in (encoded_name, contents)):
                errors.append(f'Stale or private name in JAR entry {name}')
            if name.endswith('.class') and any(reference in contents for reference in CLIENT_REFERENCES):
                errors.append(f'Client class reference in {name}')
    return errors


def check_source_names():
    paths = [
        env.ROOT / env.LICENSE,
        env.ROOT / 'README.md',
        env.ROOT / 'CHANGELOG.md',
        env.ROOT / 'CONTRIBUTING.md',
        env.ROOT / 'CODE_OF_CONDUCT.md',
        env.ROOT / 'SECURITY.md',
        env.ROOT / 'docs/ARCHITECTURE.md',
        env.ROOT / 'bench/README.md',
        env.ROOT / 'bench/parity.py',
    ]
    paths.extend((env.ROOT / 'tools').glob('*.py'))
    paths.extend(path for path in (env.ROOT / 'src').rglob('*') if path.is_file())
    if (env.ROOT / '.github').is_dir():
        paths.extend(path for path in (env.ROOT / '.github').rglob('*') if path.is_file())
    if (env.ROOT / 'bench/src').is_dir():
        paths.extend(path for path in (env.ROOT / 'bench/src').rglob('*') if path.is_file())
    errors = []
    for path in sorted(set(paths)):
        if not path.is_file():
            continue
        name = path.relative_to(env.ROOT).as_posix()
        contents = path.read_bytes()
        encoded_name = name.encode('utf-8')
        names_to_check = contents
        if name == 'tools/run_bench.py':
            # Allow the quoted compatibility ID only in the stack and JAR argument declarations.
            for declaration in (
                b'"stack": ("fabric-api", "luxstride", "lithium", "tick' rb'sight")}',
                b'for mod in ("luxstride", "fabric-api", "lithium", "tick' rb'sight"):',
            ):
                names_to_check = names_to_check.replace(declaration, declaration.replace(b'tick' rb'sight', b''), 1)
        elif name in ('README.md', 'bench/README.md', 'CHANGELOG.md'):
            # Compatibility tables and stack benchmark commands legitimately name companion mods.
            names_to_check = re.sub(rb'(?i)tick' rb'sight', b'', names_to_check)
        if (STALE.search(encoded_name) or STALE.search(names_to_check)
                or PRIVATE.search(encoded_name) or PRIVATE.search(contents)):
            errors.append(f'Stale or private name in {name}')
    return errors


def run_java_tests(jar, scratch, jdk, dependencies, knot, benchmark):
    sources = sorted(TEST_SOURCES.rglob('*.java'))
    tests = {}
    for name in TESTS:
        matches = [source for source in sources if source.stem == name]
        if len(matches) != 1:
            raise SystemExit(f'Expected one test entry point named {name}, found {len(matches)}.')
        package = re.search(r'^\s*package\s+([\w.]+)\s*;', matches[0].read_text(encoding='utf-8'), re.MULTILINE)
        if not package:
            raise SystemExit(f'Missing test package declaration in {matches[0]}.')
        tests[name] = matches[0], f'{package[1]}.{name}'

    classes = scratch / 'tests'
    classes.mkdir()
    classpath = os.pathsep.join((str(jar), dependencies))
    runtime = os.pathsep.join((str(classes), classpath))
    core, core_class = tests['CoreTests']
    compiler = [str(env.executable(jdk, 'javac')), *env.JAVAC_FLAGS]
    subprocess.run([
        *compiler, '-cp', classpath, '-d', str(classes), *map(str, (source for source in sources if source != core)),
    ], check=True)

    # Command registration requires the Minecraft registries in this standalone JVM.
    launcher = scratch / 'RunCoreTests.java'
    launcher.write_text(f'''
public class RunCoreTests {{
    public static void main(String[] args) throws Exception {{
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        {core_class}.main(args);
    }}
}}
''', encoding='utf-8')
    # The command fixture uses the deprecated LevelBasedPermissionSet.ALL constant in 26.3.
    subprocess.run([
        *compiler, '-Xlint:-deprecation', '-cp', runtime, '-d', str(classes), str(core), str(launcher),
    ], check=True)

    java = [str(env.executable(jdk, 'java')), '-ea', '-cp', runtime]
    subprocess.run([*java, launcher.stem], cwd=scratch, check=True)
    print(f'Passed {core_class}', flush=True)
    entrypoint = tests['LightingEngineTests'][1]
    vanilla = lighting_snapshot([*java, entrypoint, '--print-snapshot'], scratch)
    if knot:
        run_knot_tests(jar, scratch, jdk, dependencies, classes, entrypoint, vanilla, benchmark)


def lighting_snapshot(command, directory):
    result = subprocess.run(command, cwd=directory, text=True, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, check=False)
    print(result.stdout, end='', flush=True)
    result.check_returncode()
    matches = re.findall(r'^Lighting propagation snapshot ([0-9a-f]{64})$', result.stdout, re.MULTILINE)
    if len(matches) != 1:
        raise SystemExit('Expected one lighting snapshot digest.')
    return matches[0]


def run_knot_tests(jar, scratch, jdk, dependencies, classes, entrypoint, vanilla, benchmark):
    launcher = scratch / 'RunKnotTests.java'
    launcher.write_text("""
import java.nio.file.Path;
import java.util.Arrays;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.knot.Knot;

public class RunKnotTests {
    public static void main(String[] args) throws Exception {
        Knot knot = new Knot(EnvType.CLIENT);
        ClassLoader loader = knot.init(new String[0]);
        if (!FabricLoader.getInstance().isModLoaded("luxstride")) {
            throw new AssertionError("Staged LuxStride JAR was not loaded");
        }
        knot.addToClassPath(Path.of(args[0]));
        Class.forName(args[1], true, loader).getMethod("main", String[].class)
            .invoke(null, (Object) Arrays.copyOfRange(args, 2, args.length));
    }
}
""", encoding='utf-8')
    launcher_classes = scratch / 'launcher'
    launcher_classes.mkdir()
    subprocess.run([
        str(env.executable(jdk, 'javac')), *env.JAVAC_FLAGS,
        '-cp', dependencies, '-d', str(launcher_classes), str(launcher),
    ], check=True)

    cache = env.prism_cache()
    game_jar = cache / env.GAME_JAR
    mods = os.pathsep.join(map(str, (env.fabric_api(cache), jar)))
    runtime = os.pathsep.join((str(launcher_classes), dependencies))
    profiles = {
        'enabled': {},
        'disabled': {'enabled': False},
        'no-fast-access': {'section_lookup': False, 'state_opacity': False, 'nibble_access': False},
        'vanilla-queues': {'queues': False},
        'vanilla-sky-sources': {'sky_columns': False},
    }
    commands = {}
    for profile, settings in profiles.items():
        game = scratch / f'knot-{profile}'
        (game / 'config').mkdir(parents=True)
        (game / 'config/luxstride.json').write_text(json.dumps(settings), encoding='utf-8')
        queues = str(settings.get('enabled', True) and settings.get('queues', True)).lower()
        command = [
            str(env.executable(jdk, 'java')), '-ea', f'-Dfabric.gameJarPath={game_jar}',
            f'-Dfabric.addMods={mods}', f'-Dluxstride.test.queues={queues}',
            '-XX:ActiveProcessorCount=4', '-Xms512m', '-Xmx2g',
            '-cp', runtime, launcher.stem, str(classes), entrypoint,
        ]
        commands[profile] = (command, game)
        actual = lighting_snapshot([*command, '--print-snapshot'], game)
        if actual != vanilla:
            raise SystemExit(f'Lighting parity failed for {profile}: {actual} != {vanilla}')
        print(f'Passed {entrypoint} under Fabric Knot ({profile}, exact vanilla parity)', flush=True)


    if benchmark:
        run_propagation_benchmark(commands)


def run_propagation_benchmark(commands):
    sample = re.compile(r'^Propagation benchmark (sky-flood|block-grid) ([\d.]+) ms .*?, (\d+) updates, ([0-9a-f]{64})$',
                        re.MULTILINE)
    for scenario in ('sky-flood', 'block-grid'):
        reference = None
        for order in (('disabled', 'enabled'), ('enabled', 'disabled')):
            times = {}
            for profile in order:
                command, game = commands[profile]
                result = subprocess.run([*command, '--benchmark', scenario], cwd=game, text=True,
                                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, check=False)
                matches = sample.findall(result.stdout)
                if result.returncode or len(matches) != 1:
                    print(result.stdout, end='', flush=True)
                    result.check_returncode()
                    raise SystemExit(f'Missing {scenario} benchmark result for {profile}.')
                _, milliseconds, updates, digest = matches[0]
                parity = (updates, digest)
                if reference is None:
                    reference = parity
                if parity != reference:
                    raise SystemExit(f'{scenario} benchmark parity failed for {profile}: {parity} != {reference}')
                times[profile] = float(milliseconds)
                print(f'{profile}: {sample.search(result.stdout).group(0)}', flush=True)
            print(f'{scenario}: {times["disabled"] / times["enabled"]:.3f}x, 0 differences', flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, default=env.BUILD / env.JAR_NAME, help='JAR to validate')
    parser.add_argument('--knot', action=argparse.BooleanOptionalAction, default=True,
                        help='run lighting parity tests under Fabric Knot (default: enabled)')
    parser.add_argument('--benchmark', action='store_true', help='compare warmed sky and block drains under Fabric Knot')
    args = parser.parse_args()
    if args.benchmark and not args.knot:
        parser.error('--benchmark requires Knot')
    path = args.jar.expanduser().resolve()
    jdk = env.jdk()
    if not path.is_file():
        raise SystemExit(f'{path} is missing. Run tools/build.py first.')

    with TemporaryDirectory() as temporary:
        scratch = Path(temporary)
        snapshot = scratch / env.JAR_NAME
        shutil.copyfile(path, snapshot)
        errors = [*check_archive(snapshot), *check_source_names()]
        if errors:
            raise SystemExit('\n'.join(errors))
        dependencies = env.classpath(scratch)
        production = scratch / 'production'
        env.compile_production(jdk, env.ROOT, production, dependencies)
        if errors := check_compiled_classes(snapshot, production):
            raise SystemExit('\n'.join(errors))
        run_java_tests(snapshot, scratch, jdk, dependencies, args.knot, args.benchmark)
        with ZipFile(snapshot) as jar:
            if errors := check_source_fingerprint(jar):
                raise SystemExit('\n'.join(errors))
    print('Source provenance, metadata, icon, license, translations, compiled production classes, common bytecode and naming checks passed.')


if __name__ == '__main__':
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode) from error
    except (BadZipFile, OSError, ValueError) as error:
        raise SystemExit(str(error)) from error
