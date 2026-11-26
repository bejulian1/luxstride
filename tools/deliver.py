#!/usr/bin/env python3
"""Validate and atomically publish a LuxStride JAR with its SHA-256 checksum."""

import argparse
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory

import env

MANIFEST = 'LUXSTRIDE-SHA256SUMS.txt'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--to', type=Path, default=env.ROOT / 'dist', help='parent directory for releases')
    parser.add_argument('--jar', type=Path, default=env.BUILD / env.JAR_NAME, help='JAR to validate and publish')
    args = parser.parse_args()
    target = args.to.expanduser().resolve()
    source = args.jar.expanduser().resolve()
    env.jdk()
    if not source.is_file():
        raise SystemExit(f'{source} is missing. Run tools/build.py first.')

    target.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=target, prefix='.luxstride-stage-') as temporary:
        staged = Path(temporary)
        jar = staged / env.JAR_NAME
        shutil.copyfile(source, jar)
        digest = env.sha256(jar)
        with TemporaryDirectory(prefix='luxstride-rebuild-') as rebuild:
            subprocess.run([
                sys.executable, str(env.ROOT / 'tools/build.py'), '--out-dir', rebuild,
            ], check=True)
            expected = env.sha256(Path(rebuild) / env.JAR_NAME)
            if digest != expected:
                raise SystemExit(f'Candidate JAR differs from an independent rebuild ({digest} != {expected}).')
        subprocess.run([
            sys.executable, str(env.ROOT / 'tools/test.py'), '--jar', str(jar), '--knot',
        ], check=True)

        checksum = f'{digest}  {jar.name}\n'.encode('ascii')
        (staged / MANIFEST).write_bytes(checksum)
        release = target / f'{jar.stem}-{digest}'
        staged.chmod(0o755)
        try:
            staged.rename(release)
        except OSError:
            if not release.is_dir():
                raise
            existing_jar = release / jar.name
            existing_manifest = release / MANIFEST
            if (not existing_jar.is_file() or not existing_manifest.is_file()
                    or env.sha256(existing_jar) != digest or existing_manifest.read_bytes() != checksum):
                raise SystemExit(f'Existing release files differ at {release}.')

    print(release / jar.name)
    print(release / MANIFEST)


if __name__ == '__main__':
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(error.returncode) from error
