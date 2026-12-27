"""Re-sign a verified release on the isolated signer and derive an ARM64 APK."""
import argparse
import hashlib
import copy
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

from android import ABIS, BASELINE, ROOT, digest, verify_app_permissions
from release import sdk, sign_apk

CERTIFICATE = 'c178747ebc767b7ca89ced09682a9f214d0ee833efcdeb5f0550a3965908d3d9'
SIGNATURE = re.compile(r'META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))', re.I)


def manifest_version():
    module = (ROOT / 'apps/android/app/module.yaml').read_text()
    version, = re.findall(r'^ +versionName: ([0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?)$', module, re.M)
    code, = re.findall(r'^ +versionCode: ([1-9][0-9]*)$', module, re.M)
    return version, code


def check_manifest(apk, tools, abis):
    version, code = manifest_version()
    verify_app_permissions(apk, tools)
    info = subprocess.check_output([tools / 'aapt2', 'dump', 'badging', apk], text=True)
    package = info.splitlines()[0]
    abi_line, = re.findall(r'^native-code: (.+)$', info, re.M)
    if ('application-debuggable' in info or "name='com.dian.app'" not in package
            or f"versionName='{version}'" not in package or f"versionCode='{code}'" not in package
            or set(abi_line.split()) != {f"'{abi}'" for abi in abis}):
        raise ValueError(f'Unexpected release manifest or ABIs in {apk}')


def payload(archive, abis):
    entries = {}
    for item in archive.infolist():
        name = item.filename
        if SIGNATURE.fullmatch(name):
            continue
        if name in entries:
            raise ValueError(f'Duplicate APK entry: {name}')
        if name.startswith('lib/') and name.split('/')[1] not in abis:
            raise ValueError(f'Unexpected ABI: {name}')
        entries[name] = hashlib.sha256(archive.read(item)).digest()
    required = {'AndroidManifest.xml', 'classes.dex'} | {f'lib/{abi}/libdian_native.so' for abi in abis}
    if not required.issubset(entries):
        raise ValueError('Missing manifest, DEX or native library')
    return entries


def sign_release(candidate, output):
    tools = sdk() / 'build-tools' / BASELINE['android']['build_tools']
    key_dir = Path.home() / '.local/share/phosmesh/signing'
    if not all((key_dir / name).is_file() for name in ('acceptance.p12', 'acceptance.password')):
        raise ValueError('Release signing requires an existing key and password')
    subprocess.run([tools / 'apksigner', 'verify', candidate], check=True)
    check_manifest(candidate, tools, ABIS)
    version, _ = manifest_version()
    output.mkdir()
    sums = []
    with zipfile.ZipFile(candidate) as source, tempfile.TemporaryDirectory(dir=output) as temp:
        original = payload(source, ABIS)
        for suffix, abis in [('', ABIS), ('-arm64-v8a', ('arm64-v8a',))]:
            unsigned = Path(temp) / 'unsigned.apk'
            expected = {name: sha for name, sha in original.items()
                        if not name.startswith('lib/') or name.split('/')[1] in abis}
            with zipfile.ZipFile(unsigned, 'w') as target:
                for name in expected:
                    item = copy.copy(source.getinfo(name))
                    data = source.read(item)
                    item.extra = b''
                    target.writestr(item, data)
            apk = output / f'phosmesh-{version}{suffix}.apk'
            if sign_apk(unsigned, apk) != CERTIFICATE:
                raise ValueError('Unexpected Phosmesh signing certificate')
            check_manifest(apk, tools, abis)
            with zipfile.ZipFile(apk) as signed:
                if payload(signed, abis) != expected:
                    raise ValueError('Signed APK contents changed')
            sums.append(f'{digest(apk)}  {apk.name}\n')
    (output / 'SHA256SUMS').write_text(''.join(sums))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('candidate', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    sign_release(args.candidate, args.output)
