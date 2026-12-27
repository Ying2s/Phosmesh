"""Isolated, signed in-place upgrade acceptance. Never selects the user's device."""
import gzip
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile
import time
from uuid import uuid4

from android import ROOT, digest
from device_run import instrument
from release import RELEASE, sign_apk

IMAGE = 'redroid/redroid@sha256:81889852444606824d33eb0232fa5813bce3f0993afe871785120af0d7c991ad'
LABEL = 'com.phosmesh.acceptance'


def command(*args, **kwargs):
    return subprocess.check_output([str(arg) for arg in args], **kwargs)


def isolated_upgrade():
    try:
        _isolated_upgrade()
    except (ValueError, OSError, subprocess.SubprocessError) as failure:
        report_path = ROOT / 'target/quality/release-upgrade-acceptance.json'
        if report_path.exists():
            report = json.loads(report_path.read_text())
            if report.get('status') == 'running':
                report.update(status='failed', error=str(failure))
                report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
        raise


def _isolated_upgrade():
    identity = uuid4().hex
    name = 'dian-release-' + identity
    volume = name + '-data'
    folder = 'Acceptance-' + uuid4().hex
    area = 'Acceptance-' + uuid4().hex
    artifacts = RELEASE / ('upgrade-' + identity)
    artifacts.mkdir(parents=True)
    report_path = ROOT / 'target/quality/release-upgrade-acceptance.json'
    if report_path.exists():
        (artifacts / 'previous-report.json').write_bytes(report_path.read_bytes())
    report = {'schema': 1, 'status': 'running', 'container': name, 'volume': volume,
              'image': IMAGE, 'physical_device': False, 'phases': []}
    def save():
        report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
    save()
    baseline = RELEASE / 'baseline-v1-debug.apk'
    if digest(baseline) != 'd40047455fa58f276210900b11b5170cd086263ca211ad8aa7efb03ffa73411f':
        raise ValueError('Original archived version1 APK does not match its verified baseline')
    release = json.loads((ROOT / 'target/quality/release-apk.json').read_text())
    candidate = Path(release['apk'])
    if candidate.parent.resolve() != RELEASE.resolve():
        raise ValueError('Candidate must be in the owned release output directory')
    expected_version = release['version_code']
    # Resolve the artifact directly and bind it below; no debug rebuild may stand in for it.
    signed_baseline = artifacts / 'version1-acceptance.apk'
    signed_probe = artifacts / 'probe-acceptance.apk'
    signer = sign_apk(baseline, signed_baseline)
    if (release.get('status') != 'passed' or Path(release.get('apk', '')).resolve() != candidate.resolve()
            or release.get('apk_sha256') != digest(candidate) or release.get('certificate_sha256') != signer):
        raise ValueError('Candidate APK does not match the verified release report and signer')
    if any(digest(ROOT / path) != expected for path, expected in release['source_inputs'].items()):
        raise ValueError('Release source inputs changed after APK verification')
    if sign_apk(ROOT / 'build/tasks/_device-check_buildAndroidDebug/gradle-project-debug.apk', signed_probe) != signer:
        raise ValueError('Probe signer differs from upgrade signer')
    report.update(baseline_sha256=digest(signed_baseline), candidate_sha256=digest(candidate),
                  probe_sha256=digest(signed_probe), certificate_sha256=signer, release_report=release)
    fixture = artifacts / 'fixture'
    subprocess.run(['cargo', 'run', '--locked', '-p', 'dian-host-fs', '--example', 'device_fixture',
                    '--', str(fixture), 'backup'], check=True, stdout=sys.stderr, stderr=sys.stderr)
    created = False
    serial = None
    original_serial = os.environ.get('ANDROID_SERIAL')
    try:
        command('docker', 'volume', 'create', '--label', LABEL + '=' + identity, volume)
        command('docker', 'run', '-d', '--name', name, '--label', LABEL + '=' + identity,
                '--privileged', '-p', '127.0.0.1::5555', '-v', volume + ':/data', IMAGE,
                'androidboot.redroid_width=1080', 'androidboot.redroid_height=1920',
                'androidboot.redroid_dpi=420', 'androidboot.redroid_gpu_mode=guest', 'androidboot.use_memfd=true')
        created = True
        configuration = json.loads(command('docker', 'inspect', name, text=True))[0]
        port = configuration['NetworkSettings']['Ports']['5555/tcp'][0]
        if port['HostIp'] != '127.0.0.1' or configuration['Config']['Labels'].get(LABEL) != identity:
            raise ValueError('Isolated release device ownership or loopback binding mismatch')
        serial = '127.0.0.1:' + port['HostPort']
        report['serial'] = serial
        os.environ['ANDROID_SERIAL'] = serial
        wait_for_boot(serial)
        def adb(*args):
            return command('adb', '-s', serial, *args, text=True, timeout=180)
        report['version_before'] = install_version(adb, signed_baseline, 1)
        adb('install', '-r', str(signed_probe))
        instrument('launch')
        uid = re.search(r'uid:(\d+)', adb('shell', 'cmd', 'package', 'list', 'packages', '-U', 'com.dian.app'))
        if uid is None:
            raise ValueError('Isolated target UID unavailable')
        import_owned_fixture(name, fixture, folder, area, uid[1])
        extra = {'backup_area': area, 'isolated_release_device': 'true'}
        report['phases'].append(instrument('upgrade-prepare', folder, extra))
        save()
        adb('shell', 'am', 'force-stop', 'com.dian.app')
        report['version_after'] = install_version(adb, candidate, expected_version)
        report['phases'].append(instrument('upgrade-verify', folder, extra))
        report['status'] = 'passed'
    except (ValueError, OSError, subprocess.SubprocessError) as failure:
        report.update(status='failed', error=str(failure))
        raise
    finally:
        try:
            if created:
                current = json.loads(command('docker', 'inspect', name, text=True))[0]
                if current['Config']['Labels'].get(LABEL) != identity:
                    raise ValueError('Refusing to archive or stop an unowned container')
                if report['status'] != 'passed':
                    diagnostics = artifacts / 'logcat-failure.txt'
                    diagnostics.write_bytes(command('docker', 'exec', name, 'logcat', '-d', '-t', '2000', timeout=30))
                    report.update(failure_logcat=str(diagnostics), failure_logcat_sha256=digest(diagnostics))
                before_install = report['status'] == 'failed' and 'version_before' not in report
                files_missing = before_install and command(
                    'docker', 'exec', name, 'sh', '-c',
                    'if [ ! -e /data/user/0/com.dian.app/files ]; then printf absent; fi',
                    timeout=30,
                ) == b'absent'
                if files_missing:
                    report['archive_status'] = 'no_private_files_before_install'
                else:
                    raw = command('docker', 'exec', name, 'tar', '-cf', '-', '-C',
                                  '/data/user/0/com.dian.app', 'files', timeout=90)
                    archive = artifacts / 'application-files.tar.gz'
                    archive.write_bytes(gzip.compress(raw))
                    if gzip.decompress(archive.read_bytes()) != raw:
                        raise ValueError('Upgrade evidence archive readback mismatch')
                    report.update(archive=str(archive), archive_sha256=digest(archive))
                command('docker', 'stop', '--time', '10', name, timeout=30)
                report['isolated_container_stopped'] = True
        except (ValueError, OSError, subprocess.SubprocessError) as cleanup_failure:
            report.update(status='failed', evidence_cleanup_error=str(cleanup_failure))
            raise
        finally:
            if serial:
                command('adb', 'disconnect', serial, text=True)
            if original_serial is None:
                os.environ.pop('ANDROID_SERIAL', None)
            else:
                os.environ['ANDROID_SERIAL'] = original_serial
            save()


def wait_for_boot(serial):
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        try:
            command('adb', 'connect', serial, text=True, timeout=10)
            ready = subprocess.run(['adb', '-s', serial, 'shell', 'getprop', 'sys.boot_completed'],
                                   capture_output=True, text=True, timeout=10)
            if ready.returncode == 0 and ready.stdout.strip() == '1':
                sdk = command('adb', '-s', serial, 'shell', 'getprop', 'ro.build.version.sdk',
                              text=True, timeout=10).strip()
                if sdk != '35':
                    raise ValueError('Isolated release acceptance requires Android15')
                return
        except subprocess.TimeoutExpired:
            # A slow ADB handshake may stall one probe while the owned device is still booting.
            pass
        time.sleep(1)
    raise ValueError('Isolated Android device did not boot')


def import_owned_fixture(container, source, folder, area, uid):
    payload = io.BytesIO()
    with tarfile.open(fileobj=payload, mode='w') as archive:
        for path in source.iterdir():
            archive.add(path, arcname=path.name)
    base = '/data/user/0/com.dian.app/files'
    target = base + '/workspace/' + folder
    outputs = base + '/restored-workspaces/' + area
    command('docker', 'exec', container, 'mkdir', '-p', target, outputs)
    subprocess.run(['docker', 'exec', '-i', container, 'tar', '-xf', '-', '-C', target],
                   input=payload.getvalue(), check=True)
    subprocess.run(['docker', 'exec', '-i', container, 'tee', outputs + '/fixture-mode.txt'],
                   input=b'backup-area\n', check=True, stdout=subprocess.DEVNULL)
    command('docker', 'exec', container, 'chown', '-R', uid + ':' + uid, base + '/workspace', base + '/restored-workspaces')


def install_version(adb, apk, expected):
    output = adb('install', '-r', str(apk))
    if 'Success' not in output:
        raise ValueError('Signed in-place installation was not acknowledged: ' + output)
    package = adb('shell', 'dumpsys', 'package', 'com.dian.app')
    codes = set(re.findall(r'\bversionCode=(\d+)\b', package))
    if codes != {str(expected)}:
        raise ValueError('Installed package version mismatch: ' + repr(codes))
    return expected
