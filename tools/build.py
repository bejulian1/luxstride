#!/usr/bin/env python3
"""Build the reproducible LuxStride release JAR from a source snapshot."""

import argparse
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

import env


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--out-dir', type=Path, default=env.BUILD, help='directory for the built JAR')
    output = parser.parse_args().out_dir.expanduser().resolve()
    jdk = env.jdk()
    output.mkdir(parents=True, exist_ok=True)
    artifact = output / env.JAR_NAME

    with TemporaryDirectory(dir=output) as temporary:
        scratch = Path(temporary)
        for directory in env.SOURCE_DIRS:
            shutil.copytree(env.ROOT / directory, scratch / directory)
        shutil.copyfile(env.ROOT / env.LICENSE, scratch / env.LICENSE)
        resources = scratch / env.SOURCE_DIRS[1]
        fingerprint = env.source_fingerprint(scratch)
        classes = scratch / 'classes'
        env.compile_production(jdk, scratch, classes, env.classpath(scratch))

        entries = {env.LICENSE.as_posix(): (scratch / env.LICENSE).read_bytes(),
                   env.SOURCE_FINGERPRINT: fingerprint}
        for directory in (classes, resources):
            for path in directory.rglob('*'):
                if path.is_file():
                    name = path.relative_to(directory).as_posix()
                    if name in entries:
                        raise SystemExit(f'Duplicate JAR entry: {name}')
                    entries[name] = path.read_bytes()

        packaged = scratch / env.JAR_NAME
        with ZipFile(packaged, 'w') as archive:
            for name, contents in sorted(entries.items()):
                entry = ZipInfo(name)
                entry.create_system = 3
                entry.external_attr = 0o100644 << 16
                archive.writestr(entry, contents, compress_type=ZIP_DEFLATED)
        digest = env.sha256(packaged)
        packaged.replace(artifact)

    print(f'{artifact}  {digest}')


if __name__ == '__main__':
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode) from error
