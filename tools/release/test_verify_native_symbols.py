"""Regression cases for the release bundle guard; no Android SDK is needed."""
import contextlib
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

spec = importlib.util.spec_from_file_location('symbols', Path(__file__).with_name('verify-native-symbols.py'))
symbols = importlib.util.module_from_spec(spec)
spec.loader.exec_module(symbols)


class NativeSymbolsTest(unittest.TestCase):
    zstd = 'libzstd-jni-1.5.7-29.so'

    def bundle(self, directory, remove=None, mismatch=False, omit_abi=None, edition='full'):
        path = Path(directory)/'app.aab'
        libraries = (self.zstd, 'libzenz.so', 'libomp.so') if edition == 'full' else (self.zstd,)
        with zipfile.ZipFile(path, 'w') as archive:
            for abi in ('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64'):
                if abi == omit_abi:
                    continue
                for library in libraries:
                    binary = f'base/lib/{abi}/{library}'
                    metadata = f'BUNDLE-METADATA/com.android.tools.build.debugsymbols/{abi}/{library}.sym'
                    archive.writestr(binary, 'abc123')
                    if metadata != remove:
                        archive.writestr(metadata, 'def456' if mismatch else 'abc123')
        return path

    @staticmethod
    def readelf(command, **kwargs):
        return '.symtab' if '--sections' in command else 'Build ID: ' + Path(command[-1]).read_text()

    def test_matching_symbol_tables_pass(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(symbols.subprocess, 'check_output', side_effect=self.readelf), contextlib.redirect_stdout(io.StringIO()):
            symbols.verify(self.bundle(directory), 'llvm-readelf')

    def test_missing_32_bit_abi_fails(self):
        for abi in ('armeabi-v7a', 'x86'):
            with self.subTest(abi=abi), tempfile.TemporaryDirectory() as directory:
                path = self.bundle(directory, omit_abi=abi)
                with self.assertRaisesRegex(ValueError, 'Unexpected Full bundle native ABIs'):
                    symbols.verify(path, 'llvm-readelf')

    def test_missing_abi_symbol_table_fails(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(symbols.subprocess, 'check_output', side_effect=self.readelf):
            path = self.bundle(directory, remove='BUNDLE-METADATA/com.android.tools.build.debugsymbols/x86_64/libzenz.so.sym')
            with contextlib.redirect_stdout(io.StringIO()), self.assertRaisesRegex(ValueError, 'Missing native library or symbol table'):
                symbols.verify(path, 'llvm-readelf')

    def test_lite_passes_with_matching_zstd_symbols_on_all_abis(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(symbols.subprocess, 'check_output', side_effect=self.readelf), contextlib.redirect_stdout(io.StringIO()):
            symbols.verify(self.bundle(directory, edition='lite'), 'llvm-readelf', 'lite')

    def test_lite_fails_if_the_zstd_symbol_table_is_missing(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(symbols.subprocess, 'check_output', side_effect=self.readelf), contextlib.redirect_stdout(io.StringIO()):
            missing = f'BUNDLE-METADATA/com.android.tools.build.debugsymbols/arm64-v8a/{self.zstd}.sym'
            path = self.bundle(directory, edition='lite', remove=missing)
            with self.assertRaisesRegex(ValueError, 'arm64-v8a/libzstd-jni'):
                symbols.verify(path, 'llvm-readelf', 'lite')

    def test_unrelated_symbols_fail_build_id_check(self):
        with tempfile.TemporaryDirectory() as directory, patch.object(symbols.subprocess, 'check_output', side_effect=self.readelf):
            with self.assertRaisesRegex(ValueError, 'Build ID mismatch'):
                symbols.verify(self.bundle(directory, mismatch=True), 'llvm-readelf')


if __name__ == '__main__':
    unittest.main()
