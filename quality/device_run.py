"""Android acceptance orchestration for the root quality task graph."""
import io
import os
import gzip
import hashlib
import re
import shlex
import json
import selectors
import sys
import time
from pathlib import Path
import subprocess
import tarfile
from uuid import uuid4

ROOT = Path(__file__).resolve().parent.parent
APP_APK = ROOT / 'build/tasks/_app_buildAndroidDebug/gradle-project-debug.apk'
PROBE_APK = ROOT / 'build/tasks/_device-check_buildAndroidDebug/gradle-project-debug.apk'
DEVICE_PHASES = ('canvas-gestures', 'drag-release', 'canvas-tools', 'canvas-controls', 'canvas-reopen', 'structure', 'geometry', 'timeline', 'conflict', 'recovery', 'recycle', 'recycle-prefix', 'recycle-restore', 'recycle-choice', 'recycle-undo', 'recycle-resolved', 'recycle-active', 'backup', 'media', 'tags', 'links', 'study', 'observation', 'permission', 'draft', 'creation', 'scale')
FIXTURE_MODES = {phase: phase if phase in ('recovery', 'backup', 'media', 'tags', 'links', 'creation', 'scale') or (phase.startswith('recycle') and phase != 'recycle-active') else 'small' for phase in DEVICE_PHASES}

FIXTURE_MODES.update({"canvas-gestures": "quick", "drag-release": "quick", "canvas-tools": "quick", "study": "quick"})

def selected_phases(requested):
    selected = DEVICE_PHASES if requested is None else tuple(requested)
    if not selected or len(selected) != len(set(selected)) or any(phase not in DEVICE_PHASES for phase in selected):
        raise ValueError('Focused Android phases must be nonempty, supported and unique')
    return selected


def select_serial(devices, requested):
    if requested:
        if requested in devices:
            return requested
    elif len(devices) == 1:
        return devices[0]
    raise ValueError('Select a connected device using ANDROID_SERIAL')


def adb(*args, timeout=60):
    arguments = [str(value) for value in args]
    if arguments and arguments[0] in ('shell', 'exec-out'):
        arguments = [arguments[0], shlex.join(arguments[1:])]
    return subprocess.check_output(['adb', *arguments], text=True, timeout=timeout)


def import_fixture(source, container='workspace'):
    if container not in ('workspace', 'restored-workspaces'):
        raise ValueError('Unsupported fixture container')
    folder = 'Acceptance-' + uuid4().hex
    destination = 'files/' + container + '/' + folder
    adb('shell', 'run-as', 'com.dian.app', 'mkdir', '-p', 'files/' + container)
    adb('shell', 'run-as', 'com.dian.app', 'mkdir', destination)
    ledger_path = ROOT / 'target/quality/device-fixtures.json'
    ledger = json.loads(ledger_path.read_text()) if ledger_path.exists() else {}
    ledger[folder] = {'source': str(source), 'status': 'importing', 'container': container}
    ledger_path.write_text(json.dumps(ledger, indent=2) + '\n')
    payload = io.BytesIO()
    with tarfile.open(fileobj=payload, mode='w') as archive:
        for path in source.iterdir():
            archive.add(path, arcname=path.name)
    completed = subprocess.run(['adb', 'shell', '-T', 'run-as', 'com.dian.app', 'tar', '-xf', '-', '-C', destination], input=payload.getvalue(), capture_output=True)
    if completed.returncode:
        raise ValueError('Fixture import failed: ' + completed.stderr.decode(errors='replace'))
    ledger[folder]['status'] = 'imported'
    ledger_path.write_text(json.dumps(ledger, indent=2) + '\n')
    return folder


def archive_and_remove_fixture(folder):
    if not re.fullmatch(r'Acceptance-[0-9a-f]{32}', folder):
        raise ValueError('Not an acceptance fixture identity')
    ledger_path = ROOT / 'target/quality/device-fixtures.json'
    ledger = json.loads(ledger_path.read_text())
    if folder not in ledger:
        raise ValueError('Fixture was not created by this acceptance runner')
    container = ledger[folder].get('container', 'workspace')
    if container not in ('workspace', 'restored-workspaces'):
        raise ValueError('Invalid recorded fixture container')
    archive = subprocess.check_output(['adb', 'exec-out', 'run-as', 'com.dian.app', 'tar', '-cf', '-', '-C', 'files/' + container, folder], timeout=90)
    artifacts = ROOT / 'target/quality/device-artifacts'
    artifacts.mkdir(parents=True, exist_ok=True)
    path = artifacts / (folder + '.tar.gz')
    path.write_bytes(gzip.compress(archive))
    # Read back before deleting only this exclusively-created debug fixture.
    if gzip.decompress(path.read_bytes()) != archive:
        raise ValueError('Device fixture archive readback mismatch')
    archive_fixture_drafts(folder, ledger[folder], artifacts)
    adb('shell', 'run-as', 'com.dian.app', 'rm', '-r', 'files/' + container + '/' + folder)
    ledger[folder].update(status='archived_and_removed', archive=str(path), sha256=hashlib.sha256(path.read_bytes()).hexdigest())
    ledger_path.write_text(json.dumps(ledger, indent=2) + '\n')
    return str(path)


def archive_fixture_drafts(folder, entry, artifacts):
    """Remove only the namespace of this runner's exclusive fixture, after readback."""
    source = Path(entry['source']) / '.dian/workspace.json'
    if not source.exists():  # The exclusive backup-destination container has no workspace.
        return
    workspace = json.loads(source.read_text())['id']
    if not re.fullmatch(r'[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}', workspace):
        raise ValueError('Invalid fixture workspace identity')
    roots = adb('shell', 'run-as', 'com.dian.app', 'sh', '-c', 'if [ -d files ]; then ls -A files; fi').splitlines()
    if 'editor-drafts' not in roots:
        return
    names = adb('shell', 'run-as', 'com.dian.app', 'ls', '-A', 'files/editor-drafts').splitlines()
    if workspace not in names:
        return
    archive = subprocess.check_output(['adb', 'exec-out', 'run-as', 'com.dian.app', 'tar', '-cf', '-', '-C', 'files/editor-drafts', workspace], timeout=90)
    path = artifacts / (folder + '-editor-drafts.tar.gz')
    path.write_bytes(gzip.compress(archive))
    if gzip.decompress(path.read_bytes()) != archive:
        raise ValueError('Private fixture draft archive readback mismatch')
    adb('shell', 'run-as', 'com.dian.app', 'rm', '-r', 'files/editor-drafts/' + workspace)
    entry.update(draft_archive=str(path), draft_sha256=hashlib.sha256(path.read_bytes()).hexdigest())


def force_stop_app():
    adb('shell', 'am', 'force-stop', 'com.dian.app')
    if adb('shell', 'sh', '-c', 'pidof com.dian.app || true').strip():
        raise ValueError('App process was not stopped')


def creation_acceptance(folder):
    prepared = instrument('creation', folder, {'step': 'prepare', 'keep_grants': 'true'})
    force_stop_app()
    reopened = instrument('creation', folder, {'step': 'auto_reopen', 'keep_grants': 'true'})
    if reopened['app_pid'] == prepared['app_pid']:
        raise ValueError('Creation auto reopen did not launch a new process')
    force_stop_app()
    workspace_dir = 'files/workspace/' + folder + '/日记'
    adb('shell', 'run-as', 'com.dian.app', 'rm', '-r', workspace_dir)
    adb('shell', 'run-as', 'com.dian.app', 'mkdir', '-p', workspace_dir + '/.dian')
    workspace_b_id = str(uuid4())
    part_path = workspace_dir + '/.dian/workspace.json.part'
    part_bytes = json.dumps({'schema': 1, 'id': workspace_b_id}, separators=(',', ':')).encode()
    command = ['adb', 'shell', '-T', 'run-as', 'com.dian.app', 'sh', '-c', shlex.quote('cat > ' + shlex.quote(part_path))]
    subprocess.run(command, input=part_bytes, check=True, capture_output=True)
    part_readback = subprocess.check_output(
        ['adb', 'exec-out', shlex.join(['run-as', 'com.dian.app', 'cat', part_path])], timeout=30
    )
    if part_readback != part_bytes:
        raise ValueError('Swapped Workspace B staged manifest readback mismatch')
    prefs_bytes = subprocess.check_output(
        ['adb', 'exec-out', shlex.join(['run-as', 'com.dian.app', 'cat', 'shared_prefs/phosmesh_workspace_startup.xml'])],
        timeout=30,
    )
    mismatch = instrument(
        'creation',
        folder,
        {
            'step': 'mismatch_fail_closed',
            'expected_part_sha256': hashlib.sha256(part_bytes).hexdigest(),
            'expected_prefs_sha256': hashlib.sha256(prefs_bytes).hexdigest(),
            'expected_workspace_b_id': workspace_b_id,
        },
    )
    return {
        **mismatch,
        'checks': prepared['checks'] + reopened['checks'] + mismatch['checks'],
        'processes': [prepared['app_pid'], reopened['app_pid'], mismatch['app_pid']],
        'remembered_workspace_id': prepared['remembered_workspace_id'],
        'swapped_workspace_b_id': workspace_b_id,
        'host_force_stop_verified': True,
    }


def draft_acceptance(folder):
    prepared = instrument('draft', folder, {'step': 'prepare'})
    original_pid = prepared['app_pid']
    adb('shell', 'am', 'force-stop', 'com.dian.app')
    if adb('shell', 'sh', '-c', 'pidof com.dian.app || true').strip():
        raise ValueError('Draft process was not stopped')
    # This writes only an explicitly imported fixture, after the old process is dead.
    # A second process must merge against the pre-kill editor baseline.
    source = 'files/restored-workspaces/' + folder
    child = adb('shell', 'run-as', 'com.dian.app', 'cat', source + '/.dian/graph.json')
    graph = json.loads(child)
    owner = next(c['owner'] for c in graph['canvases'].values() if c['title'] == 'DeviceChild')
    module = graph['occurrences'][owner]['module']
    if not re.fullmatch(r'[0-9a-f-]{36}', module):
        raise ValueError('Invalid fixture module')
    path = source + '/' + module + '.md'
    original = adb('shell', 'run-as', 'com.dian.app', 'cat', path)
    head, separator, _ = original.partition('\n---\n')
    if not separator:
        raise ValueError('Missing checked fixture front matter')
    external = (head + separator + 'DraftExternalWhileProcessDead\n').encode()
    command = ['adb', 'shell', '-T', 'run-as', 'com.dian.app', 'sh', '-c', shlex.quote('cat > ' + shlex.quote(path))]
    subprocess.run(command, input=external, check=True, capture_output=True)
    if adb('shell', 'run-as', 'com.dian.app', 'cat', path).encode() != external:
        raise ValueError('External fixture edit readback mismatch')
    recovered = instrument('draft', folder, {'step': 'recover'})
    if recovered['app_pid'] == original_pid or recovered['workspace'] != prepared['workspace']:
        raise ValueError('Draft recovery did not reopen the same fixture in a new process')
    return {**recovered, 'checks': prepared['checks'] + recovered['checks'],
            'processes': [original_pid, recovered['app_pid']], 'host_force_stop_verified': True}


def instrument(phase, folder=None, extra=None):
    arguments = ['shell', 'am', 'instrument', '-w', '-e', 'phase', phase]
    if folder is not None:
        arguments += ['-e', 'folder', folder]
    for key, value in (extra or {}).items():
        arguments += ['-e', key, value]
    arguments += ['com.dian.devicecheck/com.dian.devicecheck.DianInstrumentation']
    # Stream named steps so a timeout retains its precise failure boundary.
    command = ['adb', 'shell', shlex.join(arguments[1:])]
    lines = []
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1) as process:
        assert process.stdout is not None
        with selectors.DefaultSelector() as reader:
            reader.register(process.stdout, selectors.EVENT_READ)
            deadline = time.monotonic() + 240
            while reader.get_map():
                if time.monotonic() >= deadline:
                    process.kill()
                    process.wait()
                    raise ValueError('Instrumentation timed out after 240s:\n' + ''.join(lines))
                for key, _ in reader.select(timeout=1):
                    line = key.fileobj.readline()
                    if not line:
                        reader.unregister(key.fileobj)
                        continue
                    lines.append(line)
                    print(line.rstrip(), file=sys.stderr, flush=True)
            if process.wait():
                raise ValueError('Instrumentation adb failed:\n' + ''.join(lines))
    output = ''.join(lines)
    prefix = 'INSTRUMENTATION_RESULT: report='
    reports = [json.loads(line[len(prefix):]) for line in output.splitlines() if line.startswith(prefix)]
    if len(reports) != 1 or reports[0].get('schema') != 1 or reports[0].get('phase') != phase or reports[0].get('status') != 'passed' or not reports[0].get('checks') or 'INSTRUMENTATION_CODE: -1' not in output:
        raise ValueError('Android instrumentation failed:\n' + output)
    return reports[0]


def user_workspace_hashes():
    roots = adb('shell', 'run-as', 'com.dian.app', 'sh', '-c', 'if [ -d files ]; then ls -A files; fi').splitlines()
    result = {}
    for container in ('workspace', 'restored-workspaces', 'editor-drafts'):
        if container not in roots:
            continue
        directory = 'files/' + container
        names = adb('shell', 'run-as', 'com.dian.app', 'ls', '-A', directory).splitlines()
        if any(name.startswith('Acceptance-') for name in names):
            raise ValueError('An acceptance fixture remains; archive it before starting another full run')
        if not names:
            continue
        command = ['run-as', 'com.dian.app', 'tar', '-cf', '-', '-C', directory, '--', *names]
        archive = subprocess.check_output(['adb', 'exec-out', shlex.join(command)], timeout=90)
        with tarfile.open(fileobj=io.BytesIO(archive)) as source:
            for member in source.getmembers():
                key = container + '/' + member.name
                if member.isfile():
                    stream = source.extractfile(member)
                    if stream is None:
                        raise ValueError('Missing user file in readback archive')
                    result[key] = hashlib.sha256(stream.read()).hexdigest()
                elif member.issym():
                    result[key] = 'symlink:' + member.linkname
    return result


def build_probe():
    from android import run, repackage_android
    PROBE_APK.unlink(missing_ok=True)
    run(ROOT / 'kotlin', 'build', '-m', 'device-check', '-p', 'android')
    repackage_android('device-check')
    if not PROBE_APK.is_file():
        raise ValueError('Instrumentation APK missing after compilation')


def verify_cached_study_apks():
    from android import digest
    for apk, module in ((APP_APK, 'app'), (PROBE_APK, 'device-check')):
        evidence = ROOT / f'target/quality/debug-{module}-dex.json'
        expected = json.loads(evidence.read_text()).get('apk_sha256')
        if digest(apk) != expected:
            raise ValueError(f'Debug APK differs from its build evidence: {apk}')


def study_device_acceptance(*, wide=False):
    if not wide:
        device_acceptance(('study', 'links', 'backup', 'recycle-active'),
                          report_name='study-device-default')
        return

    if adb('shell', 'getprop', 'ro.hardware').strip() != 'redroid':
        raise ValueError('Wide-window acceptance requires a Redroid device')
    density = adb('shell', 'wm', 'density')
    override = next((line.removeprefix('Override density:').strip()
                     for line in density.splitlines() if line.startswith('Override density:')),
                    'reset')
    adb('shell', 'wm', 'density', '240')
    try:
        device_acceptance(('study',), report_name='study-device-wide')
    finally:
        adb('shell', 'wm', 'density', override)


def device_acceptance(phases=None, *, report_name=None):
    from datetime import datetime, timezone
    from android import run, digest
    import sys
    selected = selected_phases(phases)
    devices = [line.split()[0] for line in adb('devices').splitlines()[1:] if len(line.split()) >= 2 and line.split()[1] == 'device']
    requested = os.environ.get('ANDROID_SERIAL')
    selected_device = select_serial(devices, requested)
    if selected_device is None or adb('shell', 'getprop', 'ro.build.version.sdk').strip() != '35':
        raise ValueError('Device gate requires an explicitly selected connected Android 15 device or exactly one connected device')
    report_name = report_name or ('device-acceptance' if phases is None else 'device-focused-acceptance')
    report_path = ROOT / 'target/quality' / (report_name + '.json')
    if report_path.exists():
        history = ROOT / 'target/quality/device-artifacts/reports'
        history.mkdir(parents=True, exist_ok=True)
        with (history / (uuid4().hex + '.json')).open('xb') as previous:
            previous.write(report_path.read_bytes())
    report = {'status': 'running', 'started_at': datetime.now(timezone.utc).isoformat(), 'serial': selected_device,
              'scope': 'full' if phases is None else 'focused', 'selected_phases': list(selected),
              'sdk': 35, 'model': adb('shell', 'getprop', 'ro.product.model').strip(),
              'hardware': adb('shell', 'getprop', 'ro.hardware').strip(),
              'app_sha256': digest(APP_APK), 'probe_sha256': digest(PROBE_APK), 'phases': []}
    def save():
        temporary = report_path.with_suffix('.tmp')
        temporary.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        temporary.replace(report_path)
    save()
    print(adb('install', '-r', APP_APK), file=sys.stderr)
    print(adb('install', '-r', PROBE_APK), file=sys.stderr)
    before = user_workspace_hashes()
    sources = ROOT / 'target/quality/device-fixtures-src' / uuid4().hex
    sources.mkdir(parents=True)
    backup_area_source = sources / 'backup-area'
    backup_area_source.mkdir()
    (backup_area_source / 'fixture-mode.txt').write_text('backup-area\n')
    for mode in dict.fromkeys(FIXTURE_MODES[phase] for phase in selected):
        if mode == 'creation':
            (sources / mode).mkdir()
            (sources / mode / 'fixture-mode.txt').write_text('creation\n')
        else:
            run('cargo', 'run', '--locked', '-p', 'dian-host-fs', '--example', 'device_fixture', '--', sources / mode, mode)
    for phase in selected:
        mode = FIXTURE_MODES[phase]
        folder = import_fixture(sources / mode, 'restored-workspaces' if phase in ('permission', 'draft') else 'workspace')
        backup_area = import_fixture(backup_area_source, 'restored-workspaces') if phase in ('backup', 'study') else None
        print(f'Running Android device phase: {phase} ({folder})', file=sys.stderr, flush=True)
        result = {'phase': phase, 'status': 'running'}
        report['phases'].append(result)
        save()
        try:
            if phase == 'draft':
                result.update(draft_acceptance(folder))
            elif phase == 'creation':
                result.update(creation_acceptance(folder))
            else:
                result.update(instrument(phase, folder, {'backup_area': backup_area} if backup_area else None))
        except (ValueError, OSError, subprocess.SubprocessError) as failure:
            result.update(status='failed', error=str(failure))
        finally:
            adb('shell', 'am', 'force-stop', 'com.dian.app')
            result['fixture_archive'] = archive_and_remove_fixture(folder)
            if backup_area:
                result['backup_fixture_archive'] = archive_and_remove_fixture(backup_area)
            save()
    after = user_workspace_hashes()
    report['user_workspace_unchanged'] = before == after
    report['preserved_user_files'] = len(before)
    report['power_measurement'] = {'status': 'unavailable', 'reason': 'Redroid virtual battery cannot establish physical power consumption'}
    report['finished_at'] = datetime.now(timezone.utc).isoformat()
    report['status'] = 'passed' if before == after and all(p['status'] == 'passed' for p in report['phases']) else 'failed'
    save()
    if report['status'] != 'passed':
        raise ValueError('Android acceptance failed; inspect ' + str(report_path) + ' and archived fixtures')
