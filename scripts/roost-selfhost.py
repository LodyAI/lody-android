"""Drive the Android instrumentation client against Lody's mobile-selfhost-server."""
import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import sqlite3
import ssl
import subprocess as sp
import tempfile
import time
import urllib.request
from urllib.parse import urlparse
import uuid

APP = 'ai.lody.android'
CASE = 'app.lody.android.runtime.rust.EncryptedRoostTest'
ROOT = Path(__file__).resolve().parents[1]


def require(value, message):
    if not value:
        raise RuntimeError(message)
    return value


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--ready', required=True, type=Path)
    parser.add_argument('--lody-root', required=True, type=Path)
    parser.add_argument('--sdk', required=True, type=Path)
    parser.add_argument('--no-build', action='store_true')
    args = parser.parse_args()
    require(args.serial.startswith('emulator-'), 'Select a disposable test emulator')
    ready = json.loads(args.ready.read_text())
    control, site, worker = [ready[k] for k in ('convexUrl', 'siteUrl', 'workerUrl')]
    ports = [urlparse(url).port for url in (control, site, worker)]
    require(len(set(ports)) == 3 and all(url == f'https://127.0.0.1:{port}'
            for url, port in zip((control, site, worker), ports)), 'Use --split-origins on loopback')
    ca = ready['caCertPath']
    sandbox = Path(ready['daemonControl']['workdir']).resolve()
    require(sandbox.name.startswith('le2-') and sandbox.parent == Path('/tmp').resolve(),
            'Expected an isolated mobile self-host sandbox')
    root = args.lody_root.resolve()
    binaries = Path(os.environ.get('CARGO_TARGET_DIR', root / 'apps/cli-rs/target')).resolve() / 'debug'
    for tool in ('lody', 'lody-scripted-acp'):
        require((binaries / tool).is_file(), 'Build the Rust daemon and scripted ACP first')
    adb = ['adb', '-s', args.serial]

    def device(*command, data=None, check=True):
        return sp.run([*adb, *command], input=data, capture_output=True, text=True, check=check, timeout=60).stdout

    def read(name):
        return device('exec-out', 'run-as', APP, 'cat', 'cache/roost-test/' + name,
                      check=False).strip()

    def request(url, body=None):
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}),
            urllib.request.HTTPSHandler(context=ssl.create_default_context(cafile=ca)))
        req = urllib.request.Request(url, data=json.dumps(body).encode() if body else None,
                                     headers={'Content-Type': 'application/json'})
        with opener.open(req, timeout=10) as response:
            return json.load(response)

    if not args.no_build:
        sp.run(['./gradlew', f'-Plody.debugRustSdk={args.sdk.resolve()}',
                ':app:assembleDebug', ':app:assembleDebugAndroidTest'], cwd=ROOT, check=True,
               env=dict(os.environ, CONVEX_URL=control, CONVEX_SITE_URL=site, CF_WORKER_URL=worker))
    for variant in ['debug/app-debug', 'androidTest/debug/app-debug-androidTest']:
        sp.run([*adb, 'install', '-r', ROOT / f'app/build/outputs/apk/{variant}.apk'], check=True)
    account = ready['testAccount']
    token = request(site + '/api/auth/sign-in/email', {k: account[k] for k in ['email', 'password']})['token']
    instance = request(site + '/.well-known/lody-configuration')['instanceId']
    machine, marker = str(uuid.uuid4()), uuid.uuid4().hex
    require(request(control + '/__audit/canaries', {'label': 'android-' + marker[:10], 'text': marker})['ok'], 'No audit')
    config = dict(site=site, control=control, worker=worker, user=account['userId'], token=token, instance=instance, machine=machine, marker=marker)
    package = ['shell', 'run-as', APP]
    peer = client = None
    with tempfile.TemporaryDirectory(dir='/tmp', prefix='ar-') as tmp:
        home = Path(tmp)
        data = home / 'd'
        data.mkdir()
        credentials = json.loads((sandbox / 'd/credentials.json').read_text())
        require(credentials['user']['id'] == account['userId'], 'Synthetic account mismatch')
        credentials['machine'] = dict(machineId=machine, machineName='Android Roost')
        (data / 'credentials.json').write_text(json.dumps(credentials))
        env = dict(PATH=os.environ['PATH'], HOME=tmp, LODY_DATA_DIR=str(data), LODY_E2E='1',
                   LODY_MACHINE_ID=machine, LODY_PLATFORM='cloud', LODY_AUTH_URL=control,
                   LODY_AUTH_SITE_URL=site, LODY_SERVER_URL=worker, LODY_LORO_STREAMS_BASE_URL=worker,
                   SSL_CERT_FILE=ca, NODE_EXTRA_CA_CERTS=ca, LODY_PARITY_RUST_BIN=str(binaries / 'lody'),
                   LODY_SCRIPTED_ACP_BIN=str(binaries / 'lody-scripted-acp'))
        try:
            for port in ports:
                device('reverse', f'tcp:{port}', f'tcp:{port}')
            device(*package, 'mkdir', '-p', 'cache/roost-test')
            device(*package, 'rm', '-f', *['cache/roost-test/' + f for f in ('offer','result','project')])
            def write(name, value):
                device('shell', '-T', 'run-as', APP, 'sh', '-c', f"'cat > cache/roost-test/{name}'", data=value)
            write('config', json.dumps(config))
            client = sp.Popen([*adb, 'shell', 'am', 'instrument', '-w', '-e', 'roost', '1', '-e',
                               'class', CASE, APP + '.test/androidx.test.runner.AndroidJUnitRunner'],
                              stdout=sp.PIPE, text=True)
            deadline = time.monotonic() + 180
            def wait(predicate, label):
                while time.monotonic() < deadline:
                    if client.poll() is not None:
                        raise RuntimeError('Instrumentation stopped before ' + label + ': ' + client.stdout.read())
                    if peer and peer.poll() is not None:
                        raise RuntimeError('Rust daemon stopped before ' + label)
                    if predicate():
                        return
                    try:
                        client.wait(timeout=0.25)
                    except sp.TimeoutExpired:
                        pass
                raise RuntimeError('Timed out waiting for ' + label)
            wait(lambda: device(*package, 'ls', 'cache/roost-test').split().count('offer'), 'offer')
            peer = sp.Popen(['node', '--no-use-env-proxy', '--import', './apps/electron/scripts/node-test-ts-resolve.mjs',
                             'apps/cli-rs/parity-e2e/mobile-roost-daemon.mts'], cwd=root, env=env,
                            stdin=sp.PIPE, text=True)
            peer.stdin.write(read('offer') + '\n')
            peer.stdin.flush()
            project = home / 'project-id'
            wait(lambda: project.exists() and project.stat().st_size, 'project')
            write('project', project.read_text())
            result, _ = client.communicate(timeout=120)
            require('OK (1 test)' in result and client.returncode == 0, result)
            workspace, sid = read('result').split(':')
            with closing(sqlite3.connect((sandbox / 'riverrun.sqlite').as_uri() + '?mode=ro', uri=True)) as db:
                offset = db.execute("SELECT next_offset FROM streams WHERE bucket_id='lody-ec' AND stream_id=?",
                                    (f'{workspace}:sh:{sid}',)).fetchone()
                require(offset and offset[0] > 0, 'No encrypted Roost history')
                require(not db.execute("SELECT 1 FROM streams WHERE bucket_id='lody' AND instr(stream_id,?)=1",
                                       (workspace + ':',)).fetchone(), 'Plaintext stream')
            events = [json.loads(line) for line in (home / 'events.jsonl').read_text().splitlines()]
            require(sum(e.get('event') == 'prompt-start' and e.get('mode') == 'reply' and
                        e.get('marker') == marker for e in events) == 1, 'Expected one scripted ACP turn')
            state = request(control + '/__state')
            require(state['canaryViolationCount'] == 0 and state['canaryViolations'] == [], 'Canary violation')
            print('Android Rust Daemon E2EE Roost passed, history offset', offset[0])
        finally:
            if client and client.poll() is None:
                client.kill()
                client.wait()
            if peer:
                peer.stdin.close()
                try:
                    peer.wait(timeout=20)
                except sp.TimeoutExpired:
                    peer.kill()
                    peer.wait()
            device(*package, 'rm', '-rf', 'cache/roost-test', check=False)
            for port in ports:
                device('reverse', '--remove', f'tcp:{port}', check=False)


if __name__ == '__main__':
    main()
