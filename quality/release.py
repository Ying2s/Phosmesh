"""Release gates delegated by scripts/quality.py; Kotlin CLI remains the build owner."""
from contextlib import ExitStack, contextmanager
import json
import hashlib
import os
import re
import secrets
import shutil
import struct
import tempfile
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
from jni_dex import verify_apk as verify_jni_dex

from android import verify_app_permissions, repackage_android, ABIS, BASELINE, ROOT, android_lint, digest, kotlin_sources, kotlin_tests, native_sources, run, tool, verify_boltffi, verify_kotlin_wrapper

Q = ROOT / 'target/quality'
RELEASE = ROOT / 'target/release-verification'
BINDINGS = Path('kotlin/com/dian/generated/DianNative.kt')
JNI_GLUE = Path('kotlin/jni/jni_glue.c')


def sdk():
    return Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or
                Path.home() / '.local/share/android-sdk')


def verify_elf(path, abi):
    data = Path(path).read_bytes()
    supported = {'arm64-v8a': (2, 183), 'armeabi-v7a': (1, 40),
                 'x86': (1, 3), 'x86_64': (2, 62)}
    if abi not in supported:
        raise ValueError(f'Unsupported release ABI: {abi}')
    expected = supported[abi]
    if len(data) < 64 or data[:4] != b'\x7fELF' or data[5:7] != b'\x01\x01':
        raise ValueError(f'Not a supported little-endian ELF: {path}')
    if struct.unpack_from('<H', data, 16)[0] != 3 or struct.unpack_from('<I', data, 20)[0] != 1:
        raise ValueError('Release library must be a current-version shared ELF')
    if (data[4], struct.unpack_from('<H', data, 18)[0]) != expected:
        raise ValueError(f'ELF ABI mismatch: {abi}')
    wide = data[4] == 2
    # Android's16KiB runtime requirement applies to64-bit ABIs;32-bit ABIs
    # retain their4KiB ABI alignment. Both remain subject to structural checks.
    minimum_alignment = 16384 if wide else 4096
    phoff = struct.unpack_from('<Q' if wide else '<I', data, 32 if wide else 28)[0]
    phsize, phnum = struct.unpack_from('<HH', data, 54 if wide else 42)
    shoff = struct.unpack_from('<Q' if wide else '<I', data, 40 if wide else 32)[0]
    shsize, shnum, strindex = struct.unpack_from('<HHH', data, 58 if wide else 46)
    if phsize != (56 if wide else 32) or shsize != (64 if wide else 40) or strindex >= shnum:
        raise ValueError('Malformed ELF tables')
    if phoff + phnum * phsize > len(data) or shoff + shnum * shsize > len(data):
        raise ValueError('Truncated ELF tables')
    loads = []
    for index in range(phnum):
        offset = phoff + index * phsize
        if struct.unpack_from('<I', data, offset)[0] == 1:
            alignment = struct.unpack_from('<Q' if wide else '<I', data, offset + (48 if wide else 28))[0]
            if alignment < minimum_alignment or alignment & (alignment - 1):
                raise ValueError(f'ELF load segment lacks {minimum_alignment}-byte alignment: {path}')
            file_offset, address = struct.unpack_from('<QQ' if wide else '<II', data, offset + (8 if wide else 4))
            file_size, memory_size = struct.unpack_from('<QQ' if wide else '<II', data, offset + (32 if wide else 16))
            if file_offset + file_size > len(data) or file_size > memory_size or file_offset % alignment != address % alignment:
                raise ValueError('ELF load segment has invalid bounds/alignment')
            loads.append(alignment)
    if not loads:
        raise ValueError('ELF has no load segments')
    strings = shoff + strindex * shsize
    start, length = struct.unpack_from('<QQ' if wide else '<II', data, strings + (24 if wide else 16))
    if start + length > len(data):
        raise ValueError('ELF section string table exceeds file')
    names = data[start:start + length]
    sections = []
    for index in range(shnum):
        name = struct.unpack_from('<I', data, shoff + index * shsize)[0]
        end = names.find(b'\0', name)
        if name >= len(names) or end < 0:
            raise ValueError('Malformed ELF section name')
        sections.append(names[name:end].decode('ascii'))
    if '.symtab' in sections or any(name.startswith('.debug') for name in sections):
        raise ValueError('Release ELF retains debug symbols')
    if not {'.dynsym', '.dynamic'}.issubset(sections):
        raise ValueError('Release ELF lacks dynamic loading metadata')
    return {'sha256': digest(Path(path)), 'load_alignments': loads,
            'minimum_alignment': minimum_alignment, 'stripped': True, 'bytes': len(data)}


def native_release():
    verify_boltffi()
    RELEASE.mkdir(parents=True, exist_ok=True)
    sources = native_sources() | {'boltffi.release.toml': digest(ROOT / 'boltffi.release.toml')}
    report = Q / 'native-release-artifacts.json'
    generated = RELEASE / 'generated'
    outputs = [RELEASE / f'jniLibs/{abi}/libdian_native.so' for abi in ABIS]
    outputs.extend([generated / BINDINGS, generated / JNI_GLUE])
    cached = json.loads(report.read_text()) if report.exists() else {}
    if cached.get('sources') != sources or not all(
            p.is_file() and cached.get('outputs', {}).get(str(p)) == digest(p) for p in outputs):
        environment = os.environ.copy()
        environment['CARGO_BUILD_JOBS'] = '2'
        subprocess.run(['boltffi', 'pack', 'android', '--release', '--deny-skipped',
                        '--cargo-arg=--locked', '--overlay', 'boltffi.release.toml'],
                       check=True, env=environment, stdout=sys.stderr, stderr=sys.stderr)
    if sources != native_sources() | {'boltffi.release.toml': digest(ROOT / 'boltffi.release.toml')}:
        raise ValueError('Source changed during native release compilation')
    # BoltFFI links generated C after Cargo's strip step. Retain the original
    # wrapper-linked binaries separately, then strip the final shipped ELF.
    strip = sdk() / f"ndk/{BASELINE['android']['ndk']}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
    for abi in ABIS:
        path = RELEASE / f'jniLibs/{abi}/libdian_native.so'
        if cached.get('outputs', {}).get(str(path)) != digest(path):
            symbols = RELEASE / f'symbols/{abi}/libdian_native.so'
            symbols.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(path, symbols)
            run(strip, '--strip-unneeded', path)
    hashes = {str(p): digest(p) for p in outputs}
    elves = {abi: verify_elf(RELEASE / f'jniLibs/{abi}/libdian_native.so', abi) for abi in ABIS}
    readelf = sdk() / f"ndk/{BASELINE['android']['ndk']}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
    glue = generated / JNI_GLUE
    symbols = set(re.findall(r'JNICALL\s+(Java_\w+)\(', glue.read_text()))
    if not symbols:
        raise ValueError('Generated JNI source has no exported methods')
    for abi in ABIS:
        exports = subprocess.check_output([str(readelf), '--dyn-syms', '--wide',
            str(RELEASE / f'jniLibs/{abi}/libdian_native.so')], text=True)
        if not all(symbol in exports for symbol in symbols) or 'JNI_OnLoad' not in exports:
            raise ValueError(f'Missing generated JNI exports for {abi}')
    report.write_text(json.dumps({'sources': sources, 'outputs': hashes, 'abis': elves,
                                 'jni_exports': len(symbols)}, indent=2) + '\n')
    return elves


def acceptance_key():
    folder = Path.home() / '.local/share/phosmesh/signing'
    folder.mkdir(parents=True, exist_ok=True, mode=0o700)
    folder.chmod(0o700)
    password = folder / 'acceptance.password'
    key = folder / 'acceptance.p12'
    if not password.exists():
        with password.open('x') as stream:
            password.chmod(0o600)
            stream.write(secrets.token_urlsafe(32))
    environment = os.environ.copy()
    environment['PHOSMESH_ACCEPTANCE_PASSWORD'] = password.read_text().strip()
    if not key.exists():
        subprocess.run(['keytool', '-genkeypair', '-keystore', str(key), '-storetype', 'PKCS12',
            '-storepass:env', 'PHOSMESH_ACCEPTANCE_PASSWORD', '-keypass:env', 'PHOSMESH_ACCEPTANCE_PASSWORD',
            '-alias', 'phosmesh-acceptance', '-keyalg', 'RSA', '-keysize', '3072', '-validity', '3650',
            '-dname', 'CN=Phosmesh Local Acceptance'], check=True, env=environment,
            stdout=sys.stderr, stderr=sys.stderr)
        key.chmod(0o600)
    return key, environment


def sign_apk(source, destination):
    key, environment = acceptance_key()
    tools = sdk() / f"build-tools/{BASELINE['android']['build_tools']}"
    with tempfile.TemporaryDirectory(prefix='phosmesh-align-', dir=Path(destination).parent) as temporary:
        aligned = Path(temporary) / 'aligned.apk'
        run(tools / 'zipalign', '-f', '-P', '16', '4', source, aligned)
        subprocess.run([str(tools / 'apksigner'), 'sign', '--ks', str(key),
            '--ks-key-alias', 'phosmesh-acceptance', '--ks-pass', 'env:PHOSMESH_ACCEPTANCE_PASSWORD',
            '--key-pass', 'env:PHOSMESH_ACCEPTANCE_PASSWORD', '--out', str(destination), str(aligned)],
            check=True, env=environment, stdout=sys.stderr, stderr=sys.stderr)
    run(tools / 'zipalign', '-c', '-P', '16', '4', destination)
    verified = subprocess.check_output([str(tools / 'apksigner'), 'verify', '--verbose',
        '--print-certs', str(destination)], text=True)
    certificates = set(re.findall(r'^.*Signer[^:\n]*: certificate SHA-256 digest: ([a-fA-F0-9]{64})$', verified, re.MULTILINE))
    if len(certificates) != 1 or 'Number of signers: 1' not in verified or 'Verified using v2 scheme (APK Signature Scheme v2): true' not in verified:
        raise ValueError('APK has no verified v2 acceptance signature')
    actual = certificates.pop().lower()
    certificate = subprocess.check_output(['keytool', '-exportcert', '-keystore', str(key),
        '-alias', 'phosmesh-acceptance', '-storepass:env', 'PHOSMESH_ACCEPTANCE_PASSWORD'], env=environment)
    if hashlib.sha256(certificate).hexdigest() != actual:
        raise ValueError('APK signer does not match the selected acceptance key')
    return actual


@contextmanager
def stage_release_native(generated):
    artifacts = [(generated, ROOT / 'apps/android/native-bindings/src/com/dian/generated/DianNative.kt')]
    for abi in ABIS:
        library = Path(f'jniLibs/{abi}/libdian_native.so')
        artifacts.append((RELEASE / library, ROOT / 'apps/android/app' / library))
    with tempfile.TemporaryDirectory(prefix='phosmesh-native-staging-', dir=RELEASE) as temporary, ExitStack() as restores:
        for index, (source, destination) in enumerate(artifacts):
            if destination.exists():
                backup = Path(temporary) / str(index)
                destination.replace(backup)
                restores.callback(backup.replace, destination)
            else:
                destination.parent.mkdir(parents=True, exist_ok=True)
                restores.callback(destination.unlink, missing_ok=True)
            shutil.copy2(source, destination)
        yield


def release_apk():
    report = Q / 'release-apk.json'
    report.unlink(missing_ok=True)
    verify_kotlin_wrapper()

    def inputs():
        paths = kotlin_sources() + [ROOT / 'project.yaml', ROOT / 'kotlin', ROOT / 'kotlin.bat',
                                    ROOT / 'boltffi.release.toml']
        paths += [p for p in (ROOT / 'apps/android').rglob('*')
                  if p.is_file() and 'build' not in p.parts
                  and (p.suffix in ('.yaml', '.xml', '.pro') or 'res' in p.relative_to(ROOT).parts)]
        return native_sources() | {str(p.relative_to(ROOT)): digest(p) for p in paths}
    source_inputs = inputs()
    elves = native_release()
    generated = RELEASE / 'generated' / BINDINGS
    glue = RELEASE / 'generated' / JNI_GLUE
    generated_inputs = {str(path.relative_to(ROOT)): digest(path) for path in (generated, glue)}
    with stage_release_native(generated):
        run(ROOT / 'kotlin', 'build', '-m', 'app', '-p', 'android', '-v', 'release')
        unsigned = repackage_android('app', 'release')
    module = (ROOT / 'apps/android/app/module.yaml').read_text()
    version = re.findall(r'^\s+versionName:\s*([0-9A-Za-z.+-]+)\s*$', module, re.MULTILINE)
    code = re.findall(r'^\s+versionCode:\s*([0-9]+)\s*$', module, re.MULTILINE)
    if len(version) != 1 or len(code) != 1 or not 0 < int(code[0]) < 2**31:
        raise ValueError('App must declare exactly one checked versionName/versionCode')
    candidate = RELEASE / f'phosmesh-{version[0]}.apk'
    certificate = sign_apk(unsigned, candidate)
    tools = sdk() / f"build-tools/{BASELINE['android']['build_tools']}"
    permissions = verify_app_permissions(candidate, tools)
    badging = subprocess.check_output([str(tools / 'aapt2'), 'dump', 'badging', str(candidate)], text=True)
    if 'application-debuggable' in badging or "name='com.dian.app'" not in badging:
        raise ValueError('Release APK package/debuggable mismatch')
    if f"versionCode='{code[0]}'" not in badging or f"versionName='{version[0]}'" not in badging:
        raise ValueError('Packaged version differs from module manifest')
    with zipfile.ZipFile(candidate) as archive:
        if not {'AndroidManifest.xml', 'classes.dex'}.issubset(archive.namelist()):
            raise ValueError('Release APK lacks executable contents')
        for abi in ABIS:
            data = archive.read(f'lib/{abi}/libdian_native.so')
            if hashlib.sha256(data).hexdigest() != elves[abi]['sha256']:
                raise ValueError(f'Release APK does not contain the checked {abi} library')
    jni_dex = verify_jni_dex(candidate, glue, generated, tools / 'dexdump', Q)
    if source_inputs != inputs() or any(digest(ROOT / path) != expected for path, expected in generated_inputs.items()):
        raise ValueError('Source changed during Android release compilation/signing')
    report.write_text(json.dumps({'status': 'passed', 'apk': str(candidate),
        'apk_sha256': digest(candidate), 'apk_bytes': candidate.stat().st_size, 'certificate_sha256': certificate,
        'source_inputs': source_inputs | generated_inputs,
        'signing_scope': 'persistent local acceptance key, not a store publishing identity',
        'permissions': permissions, 'debuggable': False, 'version_code': int(code[0]), 'version_name': version[0], 'abis': elves, 'jni_dex': jni_dex}, indent=2) + '\n')


def compose_static():
    # A deliberate invalid Composable proves that the dependency-supplied Compose
    # detector runs against actual Kotlin sources rather than an empty AGP shell.
    probe = ROOT / 'apps/android/app/src/com/dian/app/PhosmeshCiComposeProbe.kt'
    source = '''package com.dian.app
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Text
@Composable
fun PhosmeshCiComposeProbe() {
    val state = mutableStateOf(0)
    Text(state.value.toString())
}
'''
    expected_hash = hashlib.sha256(source.encode()).hexdigest()
    with probe.open('x') as stream:
        stream.write(source)
    try:
        try:
            android_lint('compose-negative-control', force=True)
        except subprocess.CalledProcessError:
            pass
        else:
            raise ValueError('Compose negative control was accepted; detector not verified')
        report = Q / 'compose-negative-control.xml'
        issues = ET.parse(report).getroot().findall('issue')
        detected = any(issue.attrib.get('id') == 'UnrememberedMutableState' and
                       any(Path(location.attrib['file']) == probe for location in issue.findall('location'))
                       for issue in issues)
        if not detected:
            raise ValueError('Compose negative control failed without the required source diagnostic')
    finally:
        if digest(probe) != expected_hash:
            raise ValueError('Compose control file changed externally; retaining it for review')
        probe.unlink()
    android_lint('compose-static', force=True)
    (Q / 'compose-static.json').write_text(json.dumps({
        'status': 'passed', 'engine': 'AndroidX dependency-supplied Compose Lint',
        'negative_control': 'UnrememberedMutableState',
        'negative_report_sha256': digest(Q / 'compose-negative-control.xml'),
        'positive_report_sha256': digest(Q / 'compose-static.xml'),
    }, indent=2) + '\n')


def kotlin_coverage():
    summary = Q / 'kotlin-coverage.json'
    summary.unlink(missing_ok=True)
    pin = BASELINE['quality']
    version = pin['jacoco']
    base = 'https://repo.maven.apache.org/maven2/org/jacoco'
    agent = tool(f'org.jacoco.agent-{version}-runtime.jar',
                 f'{base}/org.jacoco.agent/{version}/org.jacoco.agent-{version}-runtime.jar',
                 pin['jacoco_agent_sha256'])
    cli = tool(f'org.jacoco.cli-{version}-nodeps.jar',
               f'{base}/org.jacoco.cli/{version}/org.jacoco.cli-{version}-nodeps.jar',
               pin['jacoco_cli_sha256'])
    execution = Q / 'kotlin-model.exec'
    report = Q / 'kotlin-coverage.xml'
    execution.unlink(missing_ok=True)
    report.unlink(missing_ok=True)
    kotlin_tests(f'-javaagent:{agent}=destfile={execution},append=false,includes=com.dian.model.*')
    if not execution.is_file() or not execution.stat().st_size:
        raise ValueError('Kotlin coverage has no actual execution data')
    classes = ROOT / 'build/artifacts/CompiledJvmArtifact/modeljvm/kotlin-output'
    sources = ROOT / 'apps/android/model/src'
    command = ['java', '-jar', str(cli), 'report', str(execution), '--classfiles', str(classes),
               '--sourcefiles', str(sources), '--xml', str(report), '--html', str(Q / 'kotlin-coverage')]
    output = subprocess.check_output(command, text=True, stderr=subprocess.STDOUT)
    print(output, file=sys.stderr)
    if '[WARN]' in output:
        raise ValueError('JaCoCo class/record mismatch or report warning')
    root = ET.parse(report).getroot()
    reported = {e.attrib['name'] for e in root.findall('.//sourcefile')}
    expected = {p.name for p in sources.rglob('*.kt')}
    if reported != expected:
        raise ValueError(f'Kotlin coverage source drift: missing={expected-reported}, extra={reported-expected}')
    counter = root.find("counter[@type='LINE']")
    if counter is None:
        raise ValueError('Kotlin coverage has no line counter')
    covered, missed = int(counter.attrib['covered']), int(counter.attrib['missed'])
    if covered <= 0 or covered + missed <= 0:
        raise ValueError('Kotlin coverage has no covered production lines')
    percent = covered * 100 / (covered + missed)
    result = {'scope': 'handwritten Kotlin model; excludes tests and generated bindings',
              'covered': covered, 'missed': missed, 'line_percent': percent,
              'floor': pin['kotlin_model_line_floor'], 'sources': len(expected),
              'execution_sha256': digest(execution), 'xml_sha256': digest(report)}
    summary.write_text(json.dumps(result, indent=2) + '\n')
    if percent < result['floor']:
        raise ValueError(f'Kotlin model line coverage {percent:.2f}% below {result["floor"]}%')
    print(f'Kotlin model coverage: {percent:.2f}%, {len(expected)} production files', file=sys.stderr)
