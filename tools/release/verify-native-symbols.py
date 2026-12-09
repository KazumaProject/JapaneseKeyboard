#!/usr/bin/env python3
"""Verify Play bundle native symbols and their ELF build IDs."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile


def verify(bundle, readelf, edition="full"):
    release_abis = {'arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'}
    with zipfile.ZipFile(bundle) as archive, tempfile.TemporaryDirectory() as directory:
        def build_id(name):
            path = Path(directory) / Path(name).name
            path.write_bytes(archive.read(name))
            output = subprocess.check_output([str(readelf), '--notes', str(path)], text=True)
            match = re.search(r'Build ID: ([0-9a-f]+)', output)
            if not match:
                raise ValueError(f'Missing ELF build ID: {name}')
            return match[1]

        names = set(archive.namelist())
        native_abis = {name.split('/')[2] for name in names
                       if name.startswith('base/lib/') and name.endswith('.so')}
        if native_abis != release_abis:
            raise ValueError(f'Unexpected {edition.capitalize()} bundle native ABIs: {sorted(native_abis)}')

        libraries = {Path(name).name for name in names
                          if re.fullmatch(r'base/lib/[^/]+/libzstd-jni-[^/]+\.so', name)}
        if len(libraries) != 1:
            raise ValueError(f'Expected one Zstandard JNI library version: {sorted(libraries)}')
        if edition == 'full':
            libraries.update(('libzenz.so', 'libomp.so'))
        required = {(abi, library) for abi in release_abis for library in libraries}
        for abi, library in sorted(required):
            binary = f'base/lib/{abi}/{library}'
            symbols = f'BUNDLE-METADATA/com.android.tools.build.debugsymbols/{abi}/{library}.sym'
            if binary not in names or symbols not in names:
                raise ValueError(f'Missing native library or symbol table: {abi}/{library}')
            if archive.getinfo(symbols).file_size == 0:
                raise ValueError(f'Empty symbol table: {symbols}')
            if build_id(binary) != build_id(symbols):
                raise ValueError(f'Build ID mismatch: {abi}/{library}')
            path = Path(directory) / Path(symbols).name
            sections = subprocess.check_output([str(readelf), '--sections', str(path)], text=True)
            if '.symtab' not in sections:
                raise ValueError(f'Missing ELF symbol table: {symbols}')
            print(f'Verified native symbols and build ID: {abi}/{library}')
        if edition == 'full':
            print('LiteRT-LM is distributed stripped; its private debug symbols are not available.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bundle', type=Path)
    parser.add_argument('--readelf', type=Path)
    parser.add_argument('--edition', choices=('full', 'lite'), default='full')
    args = parser.parse_args()
    sdk = Path(os.environ.get('ANDROID_SDK_ROOT') or os.environ.get('ANDROID_HOME') or
               str(Path.home() / 'Library/Android/sdk'))
    candidates = sorted((sdk / 'ndk/29.0.14206865/toolchains/llvm/prebuilt').glob('*/bin/llvm-readelf'))
    executable = args.readelf or (candidates[0] if candidates else shutil.which('llvm-readelf'))
    if not executable:
        parser.error('llvm-readelf not found; install NDK 29.0.14206865 or pass --readelf')
    verify(args.bundle, executable, args.edition)


if __name__ == '__main__':
    main()
