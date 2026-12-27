"""Signing must reject incomplete or mixed-architecture APK payloads."""
import io
import unittest
import zipfile

from sign_release import payload


class SigningPayloadTest(unittest.TestCase):
    def test_arm64_payload(self):
        abi = 'arm64-v8a'
        library = f'lib/{abi}/libdian_native.so'
        with zipfile.ZipFile(io.BytesIO(), 'w') as apk:
            apk.writestr('AndroidManifest.xml', b'manifest')
            apk.writestr('classes.dex', b'dex')
            with self.assertRaisesRegex(ValueError, 'Missing'):
                payload(apk, (abi,))
            apk.writestr(library, b'library')
            apk.writestr('META-INF/SIGNER.RSA', b'old signature')
            apk.writestr('META-INF/NOTICE', b'license')
            self.assertEqual(set(payload(apk, (abi,))),
                             {'AndroidManifest.xml', 'classes.dex', library, 'META-INF/NOTICE'})
            apk.writestr('lib/x86/libdian_native.so', b'wrong ABI')
            with self.assertRaisesRegex(ValueError, 'Unexpected ABI'):
                payload(apk, (abi,))
