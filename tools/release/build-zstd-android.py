#!/usr/bin/env python3
"""Build the Android libraries for the Maven zstd-jni bindings with real ELF symbols."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
from urllib.request import urlopen


# luben/zstd-jni v1.5.7-29, matching the Java bindings used by :app.
REVISION = "0c2f35694321a68c790f1d7f45a2a61304e9823e"
SOURCE_SHA256 = "81c83be1aeeaff550edc99b967e5904fd285211fed6504a67b61d657a0134306"
ABIS = ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")


def build_libraries(version, ndk, cmake_dir, output):
    extension = ".exe" if os.name == "nt" else ""
    cmake = cmake_dir / "bin" / ("cmake" + extension)
    ninja = cmake_dir / "bin" / ("ninja" + extension)
    with tempfile.TemporaryDirectory() as directory:
        work = Path(directory)
        archive = work / "zstd-jni.tar.gz"
        url = f"https://codeload.github.com/luben/zstd-jni/tar.gz/{REVISION}"
        with urlopen(url, timeout=45) as response, archive.open("wb") as destination:
            shutil.copyfileobj(response, destination)
        if hashlib.sha256(archive.read_bytes()).hexdigest() != SOURCE_SHA256:
            raise ValueError("zstd-jni source archive SHA-256 mismatch")

        with tarfile.open(archive) as source:
            source.extractall(work, filter="data")
        source_dir = work / f"zstd-jni-{REVISION}"
        if (source_dir / "version").read_text().strip() != version:
            raise ValueError("zstd-jni source version does not match the Android AAR")

        linker_options = work / "build-id.cmake"
        linker_options.write_text('add_link_options("-Wl,--build-id=sha1")\n')
        for abi in ABIS:
            build_dir = work / abi
            subprocess.run([
                str(cmake), "-S", str(source_dir), "-B", str(build_dir), "-G", "Ninja",
                f"-DCMAKE_MAKE_PROGRAM={ninja}",
                f"-DCMAKE_TOOLCHAIN_FILE={ndk / 'build/cmake/android.toolchain.cmake'}",
                f"-DANDROID_ABI={abi}", "-DANDROID_PLATFORM=android-21",
                "-DCMAKE_BUILD_TYPE=RelWithDebInfo", f"-DCMAKE_PROJECT_INCLUDE={linker_options}",
            ], check=True)
            subprocess.run([str(cmake), "--build", str(build_dir), "--parallel", "4"], check=True)
            target = output / abi
            target.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(build_dir / f"libzstd-jni-{version}.so", target / f"libzstd-jni-{version}.so")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version", required=True)
    parser.add_argument("--ndk", required=True, type=Path)
    parser.add_argument("--cmake", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    build_libraries(args.version, args.ndk, args.cmake, args.output)


if __name__ == "__main__":
    main()
