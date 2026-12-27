"""Reject mislabeled, truncated, unaligned and unstripped release libraries."""
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from release import stage_release_native, verify_elf
from release_device import wait_for_boot


def elf(wide=True):
    data = bytearray(512)
    data[:7] = b'\x7fELF' + bytes([2 if wide else 1, 1, 1])
    struct.pack_into('<HHI', data, 16, 3, 183 if wide else 40, 1)
    names = b'\0.shstrtab\0.dynsym\0.dynamic\0'
    data[128:128 + len(names)] = names
    if wide:
        struct.pack_into('<QQ', data, 32, 64, 256)
        struct.pack_into('<HHHHHH', data, 52, 64, 56, 1, 64, 4, 1)
        struct.pack_into('<IIQQQQQQ', data, 64, 1, 5, 0, 0, 0, len(data), len(data), 16384)
        struct.pack_into('<II', data, 320, 1, 3)
        struct.pack_into('<QQ', data, 344, 128, len(names))
        struct.pack_into('<II', data, 384, names.index(b'.dynsym'), 11)
        struct.pack_into('<II', data, 448, names.index(b'.dynamic'), 6)
    else:
        struct.pack_into('<II', data, 28, 52, 256)
        struct.pack_into('<HHHHHH', data, 40, 52, 32, 1, 40, 4, 1)
        struct.pack_into('<IIIIIIII', data, 52, 1, 0, 0, 0, len(data), len(data), 5, 4096)
        struct.pack_into('<II', data, 296, 1, 3)
        struct.pack_into('<II', data, 312, 128, len(names))
        struct.pack_into('<II', data, 336, names.index(b'.dynsym'), 11)
        struct.pack_into('<II', data, 376, names.index(b'.dynamic'), 6)
    return data


class ReleaseArtifactTests(unittest.TestCase):
    def verify(self, data, abi='arm64-v8a'):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'library.so'
            path.write_bytes(data)
            return verify_elf(path, abi)

    def test_exact_load_alignment_is_admitted(self):
        self.assertEqual(self.verify(elf())['load_alignments'], [16384])

    def test_32bit_uses_its_own_page_alignment_and_rejects_smaller_segments(self):
        self.assertEqual(self.verify(elf(False), 'armeabi-v7a')['load_alignments'], [4096])
        data = elf(False)
        struct.pack_into('<I', data, 80, 2048)
        with self.assertRaisesRegex(ValueError, 'alignment'):
            self.verify(data, 'armeabi-v7a')

    def test_invalid_load_bounds_and_unknown_abis_are_rejected(self):
        data = elf()
        struct.pack_into('<Q', data, 72, 1)
        with self.assertRaisesRegex(ValueError, 'bounds/alignment'):
            self.verify(data)
        with self.assertRaisesRegex(ValueError, 'Unsupported'):
            self.verify(elf(), 'unknown')

    def test_truncation_and_wrong_abi_are_rejected(self):
        for data, abi in [(b'not elf', 'arm64-v8a'), (elf()[:400], 'arm64-v8a'), (elf(), 'x86_64')]:
            with self.subTest(abi=abi, length=len(data)), self.assertRaises(ValueError):
                self.verify(data, abi)

    def test_smaller_page_alignment_and_debug_symbols_are_rejected(self):
        data = elf()
        struct.pack_into('<Q', data, 112, 4096)
        with self.assertRaisesRegex(ValueError, 'alignment'):
            self.verify(data)
        data = elf().replace(b'.dynsym', b'.symtab')
        with self.assertRaisesRegex(ValueError, 'debug symbols'):
            self.verify(data)

    def test_out_of_range_names_cannot_masquerade_as_valid_sections(self):
        data = elf()
        struct.pack_into('<I', data, 448, 10000)
        with self.assertRaisesRegex(ValueError, 'section name'):
            self.verify(data)

    def test_release_staging_restores_existing_and_absent_debug_inputs_on_failure(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / 'release'
            library = Path('jniLibs/arm64-v8a/libdian_native.so')
            generated = output / 'DianNative.kt'
            (output / library).parent.mkdir(parents=True)
            (output / library).write_bytes(b'release library')
            generated.write_bytes(b'release bindings')
            existing = root / 'apps/android/app' / library
            existing.parent.mkdir(parents=True)
            existing.write_bytes(b'debug library')
            binding = root / 'apps/android/native-bindings/src/com/dian/generated/DianNative.kt'
            with patch.multiple('release', ROOT=root, RELEASE=output, ABIS=('arm64-v8a',)):
                with self.assertRaisesRegex(RuntimeError, 'compilation failure'):
                    with stage_release_native(generated):
                        self.assertEqual(existing.read_bytes(), b'release library')
                        self.assertEqual(binding.read_bytes(), b'release bindings')
                        raise RuntimeError('compilation failure')
            self.assertEqual(existing.read_bytes(), b'debug library')
            self.assertFalse(binding.exists())


class IsolatedBootTests(unittest.TestCase):
    def test_boot_query_timeout_retries_on_the_same_serial(self):
        ready = subprocess.CompletedProcess([], 0, stdout='1\n')
        timeout = subprocess.TimeoutExpired('adb getprop', 10)
        with patch('release_device.command', side_effect=['', '', '35\n']) as adb, \
                patch('release_device.subprocess.run', side_effect=[timeout, ready]) as probe, \
                patch('release_device.time.sleep'):
            wait_for_boot('127.0.0.1:45678')
        self.assertEqual(probe.call_count, 2)
        for attempt in probe.call_args_list:
            self.assertEqual(attempt.args[0][1:3], ['-s', '127.0.0.1:45678'])
        self.assertEqual(adb.call_count, 3)

    def test_repeated_timeout_keeps_the_startup_failure(self):
        with patch('release_device.command', return_value=''), \
                patch('release_device.subprocess.run', side_effect=subprocess.TimeoutExpired('adb getprop', 10)), \
                patch('release_device.time.sleep'), \
                patch('release_device.time.monotonic', side_effect=[0, 0, 180]):
            with self.assertRaisesRegex(ValueError, 'did not boot'):
                wait_for_boot('127.0.0.1:45678')
