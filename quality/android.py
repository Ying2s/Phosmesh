"""Android gates used by the single root quality runner. No independent task graph."""
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import tempfile
import subprocess
import sys
import tomllib
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent.parent
TOOLS = Path.home() / '.local/share/dian/quality'
BASELINE = tomllib.loads((ROOT / 'quality/toolchain.toml').read_text())
ABIS = ('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64')
APK = ROOT / 'build/tasks/_app_buildAndroidDebug/gradle-project-debug.apk'


def run(*args):
    subprocess.run([str(arg) for arg in args], check=True, stdout=sys.stderr, stderr=sys.stderr)


def digest(path, algorithm='sha256'):
    result = hashlib.new(algorithm)
    with path.open('rb') as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b''):
            result.update(chunk)
    return result.hexdigest()


def kotlin_sources():
    sources = sorted(path for path in (ROOT / 'apps/android').rglob('*.kt')
                     if 'build' not in path.parts and 'native-bindings' not in path.parts)
    if not sources:
        raise ValueError('No handwritten Kotlin sources found')
    return sources


def tool(name, url, expected, algorithm='sha256'):
    TOOLS.mkdir(parents=True, exist_ok=True)
    path = TOOLS / name
    if not path.exists():
        temporary = path.with_suffix('.download')
        urllib.request.urlretrieve(url, temporary)
        if digest(temporary, algorithm) != expected:
            raise ValueError(f'Download hash mismatch: {name}')
        temporary.replace(path)
    if digest(path, algorithm) != expected:
        raise ValueError(f'Tool hash mismatch: {name}')
    return path


def kotlin_format():
    pin = BASELINE['quality']
    formatter = tool(f"ktfmt-{pin['ktfmt']}.jar",
                     f"https://github.com/Kotlin/ktfmt/releases/download/v{pin['ktfmt']}/ktfmt-{pin['ktfmt']}-with-dependencies.jar",
                     pin['ktfmt_sha256'])
    run('java', '-Xmx512m', '-jar', formatter, '--kotlinlang-style', '--dry-run', '--set-exit-if-changed', *kotlin_sources())


def kotlin_detekt():
    pin = BASELINE['quality']
    version = pin['detekt']
    cli = tool(f'detekt-cli-{version}-all.jar',
               f'https://repo.maven.apache.org/maven2/dev/detekt/detekt-cli/{version}/detekt-cli-{version}-all.jar',
               pin['detekt_cli_sha1'], 'sha1')
    coroutines = tool(f'detekt-rules-coroutines-{version}.jar',
                      f'https://repo.maven.apache.org/maven2/dev/detekt/detekt-rules-coroutines/{version}/detekt-rules-coroutines-{version}.jar',
                      pin['detekt_coroutines_sha1'], 'sha1')
    report = ROOT / 'target/quality/detekt.sarif'
    report.unlink(missing_ok=True)
    inputs = os.pathsep.join(str(ROOT / path) for path in ('apps/android/app/src', 'apps/android/data/src', 'apps/android/model/src', 'apps/android/model/test', 'apps/android/device-check/src'))
    run('java', '-Xmx768m', '-jar', cli, '--build-upon-default-config', '--config', ROOT / 'quality/detekt.yml', '--input', inputs,
        '--plugins', coroutines, '--report', f'sarif:{report}')
    findings = json.loads(report.read_text())['runs'][0]['results']
    if findings:
        raise ValueError(f'Detekt produced {len(findings)} findings')


def native_sources():
    paths = [ROOT / path for path in ('Cargo.toml', 'Cargo.lock', 'boltffi.toml', 'rust-toolchain.toml')]
    paths += sorted(path for path in (ROOT / 'crates').rglob('*')
                    if path.is_file() and ('src' in path.parts or path.name == 'Cargo.toml') and 'generated' not in path.parts)
    return {str(path.relative_to(ROOT)): digest(path) for path in paths}


def verify_boltffi():
    installed = Path(shutil.which('boltffi') or '')
    if not installed.is_file() or digest(installed) != BASELINE['ffi']['cli_sha256']:
        raise ValueError('BoltFFI CLI differs from the installed pinned-commit binary')


def native_android():
    verify_boltffi()
    report = ROOT / 'target/quality/native-artifacts.json'
    sources = native_sources()
    generated = ROOT / 'crates/native/generated/android/kotlin/com/dian/generated/DianNative.kt'
    binding = ROOT / 'apps/android/native-bindings/src/com/dian/generated/DianNative.kt'
    outputs = [generated, binding] + [ROOT / f'apps/android/app/jniLibs/{abi}/libdian_native.so' for abi in ABIS]
    if report.exists():
        previous = json.loads(report.read_text())
        if previous.get('sources') == sources and all(path.exists() and previous.get('outputs', {}).get(str(path.relative_to(ROOT))) == digest(path) for path in outputs):
            print('Verified current native source/artifact hashes for all four ABIs', file=sys.stderr)
            return
    report.unlink(missing_ok=True)
    run('boltffi', 'pack', 'android', '--deny-skipped', '--cargo-arg=--locked')
    binding.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(generated, binding)
    if sources != native_sources():
        raise ValueError('Native source changed while packaging')
    hashes = {str(path.relative_to(ROOT)): digest(path) for path in outputs}
    report.write_text(json.dumps({'sources': sources, 'outputs': hashes}, indent=2) + '\n')


def kotlin_tests(jvm_args=None):
    report_dir = ROOT / 'build/reports/model/jvm'
    for path in report_dir.glob('TEST-*.xml'):
        path.unlink()
    arguments = ['--jvm-args=' + jvm_args] if jvm_args else []
    run(ROOT / 'kotlin', 'test', '-m', 'model', '-p', 'jvm', *arguments)
    reports = list(report_dir.glob('TEST-*.xml'))
    totals = {'tests': 0, 'failures': 0, 'errors': 0, 'skipped': 0}
    for path in reports:
        suite = ET.parse(path).getroot()
        for name in totals:
            totals[name] += int(suite.attrib.get(name, 0))
    if not reports or not totals['tests'] or any(totals[name] for name in ('failures', 'errors', 'skipped')):
        raise ValueError(f'Kotlin tests missing, failed or skipped: {totals}')
    print(f'Kotlin test totals: {totals}', file=sys.stderr)


# Review permissions on the packaged app, including transitive Android manifests.
APP_PERMISSIONS = {
    'android.permission.RECORD_AUDIO', 'android.permission.VIBRATE',
    'android.permission.SYSTEM_ALERT_WINDOW', 'android.permission.ACCESS_NETWORK_STATE',
    'android.permission.WAKE_LOCK', 'com.dian.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION',
}


def checked_app_permissions(output):
    lines = output.strip().splitlines()
    if not lines or lines[0] != 'package: com.dian.app':
        raise ValueError('Unexpected APK package or missing permission report')
    requested = set()
    for line in lines[1:]:
        if line == 'permission: com.dian.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION':
            continue
        match = re.fullmatch(r"uses-permission: name='([^']+)'", line)
        if not match or match[1] not in APP_PERMISSIONS:
            raise ValueError(f'Unreviewed APK permission or unknown aapt2 output: {line}')
        requested.add(match[1])
    if not requested:
        raise ValueError('Empty APK permission report')
    return sorted(requested)


def verify_app_permissions(apk, tools):
    output = subprocess.check_output([str(tools / 'aapt2'), 'dump', 'permissions', str(apk)], text=True)
    return checked_app_permissions(output)


def verify_debug_owners(apk, module):
    owners = ('app', 'data', 'model', 'native-bindings') if module == 'app' else ('device-check',)
    expected = set()
    jars = {}
    for owner in owners:
        jar = ROOT / f'build/tasks/_{owner}_jarAndroidDebug/{owner}-jvm.jar'
        jars[owner] = digest(jar)
        with zipfile.ZipFile(jar) as archive:
            expected.update(name[:-6].replace('/', '.') for name in archive.namelist()
                            if name.startswith('com/dian/') and name.endswith('.class') and '$' not in name)
    classes = set()
    sdk = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or Path.home() / '.local/share/android-sdk')
    dexdump = sdk / f"build-tools/{BASELINE['android']['build_tools']}/dexdump"
    if module == 'app':
        verify_app_permissions(apk, dexdump.parent)
    with tempfile.TemporaryDirectory(prefix='phosmesh-debug-dex-') as temporary, zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if not name.endswith('.dex'):
                continue
            source = Path(temporary) / name
            source.write_bytes(archive.read(name))
            root = ET.fromstring(subprocess.check_output([str(dexdump), '-l', 'xml', source]))
            classes.update('.'.join(filter(None, (package.get('name'), cls.get('name'))))
                           for package in root.findall('package') for cls in package.findall('class'))
    if module == 'device-check' and any(name.startswith('androidx.') for name in classes):
        raise ValueError('Instrumentation APK bundles AndroidX classes and can shadow the target app; keep the probe on platform APIs')
    if not expected or not expected.issubset(classes):
        raise ValueError('APK lacks current compiled owners: ' + repr(sorted(expected - classes)))
    report = ROOT / f'target/quality/debug-{module}-dex.json'
    report.write_text(json.dumps({'apk_sha256': digest(apk), 'jars': jars, 'classes': sorted(expected)}, indent=2) + '\n')


def repackage_android(module, variant='debug'):
    """Assemble current AARs explicitly; the CLI's nested Gradle cache may reuse an old APK."""
    if module not in ('app', 'device-check') or variant not in ('debug', 'release'):
        raise ValueError('Unsupported Android packaging target')
    installations = list((Path.home() / '.cache/JetBrains/Kotlin/extract.cache').glob('*/bin/gradle'))
    if len(installations) != 1:
        raise ValueError('Expected one Kotlin-managed Gradle installation')
    directory = ROOT / f'build/tasks/_{module}_buildAndroid{variant.title()}'
    run(installations[0], '--no-daemon', '--max-workers=2', '-Dorg.gradle.jvmargs=-Xmx1536m',
        '-p', directory / 'gradle-project', '--rerun-tasks', '--no-build-cache',
        f':apps:android:{module}:assemble{variant.title()}')
    candidates = list((directory / f'gradle-project/build/_apps_android_{module}/outputs/apk/{variant}').glob('*.apk'))
    if len(candidates) != 1:
        raise ValueError(f'Expected one freshly assembled APK: {candidates}')
    destination = directory / candidates[0].name
    shutil.copyfile(candidates[0], destination)
    if digest(candidates[0]) != digest(destination):
        raise ValueError('Assembled APK copy readback failed')
    if variant == 'debug':
        verify_debug_owners(destination, module)
    return destination


def verify_kotlin_wrapper():
    if digest(ROOT / 'kotlin') != BASELINE['language']['kotlin_wrapper_sha256'] or digest(ROOT / 'kotlin.bat') != BASELINE['language']['kotlin_bat_sha256']:
        raise ValueError('Kotlin wrapper hash differs from pinned upstream wrapper')
    wrapper = (ROOT / 'kotlin').read_text()
    if f"kotlin_cli_sha256={BASELINE['language']['kotlin_cli_sha256']}" not in wrapper or f"kotlin_cli_version={BASELINE['language']['kotlin_cli']}" not in wrapper:
        raise ValueError('Wrapper does not provision the pinned CLI distribution')


def android_build():
    verify_kotlin_wrapper()
    APK.unlink(missing_ok=True)
    run(ROOT / 'kotlin', 'build', '-m', 'app', '-p', 'android')
    repackage_android('app')
    with zipfile.ZipFile(APK) as apk:
        for abi in ABIS:
            name = f'lib/{abi}/libdian_native.so'
            if name not in apk.namelist() or apk.getinfo(name).file_size == 0:
                raise ValueError(f'APK is missing native ABI: {abi}')
            expected = ROOT / f'apps/android/app/jniLibs/{abi}/libdian_native.so'
            if hashlib.sha256(apk.read(name)).hexdigest() != digest(expected):
                raise ValueError(f'APK contains a stale native ABI: {abi}')
        if 'AndroidManifest.xml' not in apk.namelist() or 'classes.dex' not in apk.namelist():
            raise ValueError('APK is missing application manifest or bytecode')
    print(f'Built Phosmesh APK: {APK}, sha256={digest(APK)}', file=sys.stderr)


def android_lint(report_name='android-lint', force=False):
    installations = list((Path.home() / '.cache/JetBrains/Kotlin/extract.cache').glob('*/bin/gradle'))
    if len(installations) != 1:
        raise ValueError('Expected one Kotlin-managed Gradle installation for Android Lint')
    report = ROOT / f'target/quality/{report_name}.xml'
    report.unlink(missing_ok=True)
    run(installations[0], '--no-daemon', '--max-workers=2', '-Dorg.gradle.jvmargs=-Xmx1536m', '-p',
        ROOT / 'build/tasks/_app_buildAndroidDebug/gradle-project', '-I', ROOT / 'quality/android-lint.init.gradle',
        f'-PdianRoot={ROOT}', f'-PdianLintReport={report}',
        *(['--rerun-tasks'] if force else []), ':apps:android:app:lintDebug')
    models = list((ROOT / 'build/tasks/_app_buildAndroidDebug/gradle-project/build').glob('*/intermediates/lint_report_lint_model/debug/generateDebugLintReportModel/debug.xml'))
    if len(models) != 1:
        raise ValueError('Missing app Lint source model')
    providers = ET.parse(models[0]).getroot().findall('.//sourceProvider')
    directories = {item for provider in providers for item in provider.attrib.get('javaDirectories', '').split(os.pathsep)}
    expected = {'src', str(ROOT / 'apps/android/data/src'), str(ROOT / 'apps/android/model/src')}
    if not expected.issubset(directories):
        raise ValueError(f'Lint did not receive all handwritten source owners: {directories}')
    issues = ET.parse(report).getroot().findall('issue')
    if issues:
        raise ValueError(f'Android Lint produced {len(issues)} issues')


def shell_contracts():
    run('bash', '-n', ROOT / 'kotlin')
    for directory, subdirectories, files in os.walk(ROOT):
        subdirectories[:] = sorted(name for name in subdirectories if name not in {'.git', 'build', 'target'})
        for name in sorted(files):
            if name.endswith('.sh'):
                run('bash', '-n', Path(directory) / name)


def android_ownership():
    for path in kotlin_sources():
        source = path.read_text()
        if 'com.dian.generated' in source and path.name != 'NativeBridge.kt':
            raise ValueError(f'Generated FFI consumer outside NativeBridge: {path}')
        if '/model/' in str(path) and any(word in source for word in ('import android.', 'com.dian.generated', 'com.dian.data')):
            raise ValueError(f'Platform dependency in Kotlin model: {path}')
    if (ROOT / 'apps/android/app/src/AndroidManifest.xml').read_text().find('MANAGE_EXTERNAL_STORAGE') != -1:
        raise ValueError('App must use granted SAF resources, not all-files permission')
