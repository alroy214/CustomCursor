"""Drive MouseTrackingTest with a real emulator input device.

Requires Python grpcio + grpcio-tools, built debug/test APKs, and an emulator
started with -feature VirtioMouse -grpc-use-token. No Shizuku or root is used.
"""
import argparse
import atexit
import importlib
import getpass
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time

import grpc
import grpc_tools
from grpc_tools import protoc

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--serial', default=os.environ.get('ANDROID_SERIAL', 'emulator-5554'))
parser.add_argument('--grpc-config', type=Path, help='Emulator pid_*.ini file; auto-detected on Windows')
parser.add_argument('--lifecycle', action='store_true', help='Run ten hardware mouse capture/release cycles')
parser.add_argument('--tablet-check', action='store_true', help='Exercise the tablet lifecycle button and cancellation')
parser.add_argument('--watchdog-check', action='store_true', help='Verify service-side automatic capture release')
args = parser.parse_args()
repo = Path(__file__).resolve().parents[1]
evidence = repo / 'lifecycle-debug'
evidence.mkdir(exist_ok=True)
sdk = Path(os.environ.get('ANDROID_HOME', os.environ.get('ANDROID_SDK_ROOT', '')))
proto = sdk / 'emulator/lib/emulator_controller.proto'
if not proto.is_file():
    parser.error('Set ANDROID_HOME to the Android SDK containing emulator/lib/emulator_controller.proto')

scratch = tempfile.TemporaryDirectory(prefix='customcursor-mouse-test-')
scratch_path = Path(scratch.name)
if protoc.main(['protoc', '-I' + str(proto.parent), '-I' + str(Path(grpc_tools.__file__).parent / '_proto'),
                '--python_out=' + str(scratch_path), '--grpc_python_out=' + str(scratch_path), str(proto)]) != 0:
    raise RuntimeError('Could not generate emulator RPC bindings')
sys.path.insert(0, str(scratch_path))
messages = importlib.import_module('emulator_controller_pb2')
rpc = importlib.import_module('emulator_controller_pb2_grpc')

def adb(*arguments, check=True):
    return subprocess.run(['adb', '-s', args.serial, *arguments], capture_output=True, text=True, check=check).stdout.strip()

def capture_debug(label):
    for name, command in [('input', ['dumpsys', 'input']), ('window', ['dumpsys', 'window']),
                          ('accessibility', ['dumpsys', 'accessibility']), ('properties', ['getprop'])]:
        (evidence / f'{label}-{name}.txt').write_text(adb('shell', *command, check=False), encoding='utf-8')
    shot = subprocess.run(['adb', '-s', args.serial, 'exec-out', 'screencap', '-p'], capture_output=True)
    if shot.returncode == 0:
        (evidence / f'{label}-screen.png').write_bytes(shot.stdout)
    if label == 'failure':
        overlay = subprocess.run(['adb', '-s', args.serial, 'exec-out', 'run-as', 'com.customcursor.app',
                                  'cat', 'files/overlay-failure.png'], capture_output=True)
        if overlay.returncode == 0:
            (evidence / 'overlay-failure.png').write_bytes(overlay.stdout)

adb('install', '-r', str(repo / 'app/build/outputs/apk/debug/app-debug.apk'))
adb('install', '-r', str(repo / 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk'))
adb('shell', 'run-as', 'com.customcursor.app', 'rm', '-f', 'files/mouse-test-phase', check=False)
adb('shell', 'run-as', 'com.customcursor.app', 'rm', '-f', 'files/overlay-failure.png', check=False)
ini = args.grpc_config
if ini is None:
    roots = [Path(tempfile.gettempdir()), Path('/tmp') / ('android-' + getpass.getuser()), Path.home() / 'Library/Caches/TemporaryItems']
    for name in ('XDG_RUNTIME_DIR', 'ANDROID_EMULATOR_HOME'):
        if os.environ.get(name): roots.append(Path(os.environ[name]))
    if hasattr(os, 'getuid'):
        roots.append(Path('/run/user') / str(os.getuid()))
    candidates = [p for root in roots for p in (root / 'avd/running').glob('pid_*.ini') if 'grpc.token=' in p.read_text()]
    candidates += [p for root in roots for p in root.glob('avd/running/pid_*_info.ini') if 'grpc.token=' in p.read_text()]
    candidates = [p for p in candidates if dict(line.strip().split('=', 1) for line in p.read_text().splitlines() if '=' in line).get('port.serial') == args.serial.removeprefix('emulator-')]
    if not candidates:
        parser.error('Specify --grpc-config with the running emulator pid_*.ini path')
    ini = max(candidates, key=lambda path: path.stat().st_mtime)
config = dict(line.strip().split('=', 1) for line in ini.read_text().splitlines() if '=' in line)
if config.get('port.serial') != args.serial.removeprefix('emulator-'):
    parser.error('The gRPC configuration belongs to a different emulator serial')
channel = grpc.insecure_channel('localhost:' + config['grpc.port'])
grpc.channel_ready_future(channel).result(timeout=15)
client = rpc.EmulatorControllerStub(channel)
metadata = [('authorization', 'Bearer ' + config['grpc.token'])]

def mouse(dx, dy, buttons=0):
    # VirtioMouse interprets these as relative motion, not absolute coordinates.
    client.sendMouse(messages.MouseEvent(x=dx, y=dy, buttons=buttons), metadata=metadata, timeout=5)
    time.sleep(.2)

log_path = scratch_path / 'instrumentation.log'
with log_path.open('w') as output:
    process = subprocess.Popen(['adb', '-s', args.serial, 'shell', 'am', 'instrument', '-w', '-r',
                                '-e', 'hardwareMouse', 'true', '-e', 'class',
                                ('com.customcursor.app.TabletLifecycleControlTest#watchdogReleasesWithoutActivityCleanup' if args.watchdog_check else
                                 'com.customcursor.app.TabletLifecycleControlTest#buttonCompletesAndReleasesOnCancelAndLeave' if args.tablet_check else
                                 'com.customcursor.app.CaptureLifecycleTest' if args.lifecycle else 'com.customcursor.app.MouseTrackingTest'),
                                'com.customcursor.app.test/androidx.test.runner.AndroidJUnitRunner'],
                               stdout=output, stderr=subprocess.STDOUT)
    def stop_unfinished_test():
        if process.poll() is None:
            # A driver error must not leave instrumentation or capture running.
            adb('shell', 'am', 'force-stop', 'com.customcursor.app', check=False)
            process.terminate()
            process.wait(timeout=10)
    atexit.register(stop_unfinished_test)
    seen = set()
    deadline = time.time() + (650 if args.lifecycle else 160)
    while process.poll() is None and time.time() < deadline:
        phase = adb('shell', 'run-as', 'com.customcursor.app', 'cat', 'files/mouse-test-phase', check=False)
        if phase == 'TABLET_RUN':
            mouse(-2000, -3000)
            mouse(150, 250)
            mouse(20, 20)
        if phase and phase not in seen:
            seen.add(phase)
            print('Test phase:', phase, flush=True)
            if phase == 'NATIVE_PRECHECK':
                capture_debug('preflight')
                mouse(-2000, -3000)
                mouse(150, 250)
                mouse(40, 40)
            elif phase.startswith(('CAPTURE_', 'RELEASE_')):
                # Fresh physical hover events, including a guaranteed move off the edge.
                mouse(-2000, -3000)
                mouse(150, 250)
                mouse(40, 40)
            elif phase == 'MOVE':
                mouse(-2000, -3000)
                mouse(100, 200)
            elif phase == 'CLICK':
                mouse(0, 0, 1); mouse(0, 0, 0)
            elif phase == 'DRAG':
                mouse(0, 0, 1); mouse(20, 40, 1)
                mouse(20, 40, 1); mouse(0, 0, 0)
            elif phase == 'SCROLL':
                client.injectWheel(iter([messages.WheelEvent(dy=-120)]), metadata=metadata)
            elif phase == 'HSCROLL':
                client.injectWheel(iter([messages.WheelEvent(dx=120)]), metadata=metadata)
            elif phase == 'RIGHT':
                mouse(0, 0, 2); mouse(0, 0, 0)
            elif phase == 'CANCEL_DRAG':
                mouse(0, 0, 1); mouse(20, 40, 1)
            elif phase == 'STOP':
                time.sleep(.4)
                mouse(0, 0, 0); mouse(0, 0, 1); mouse(0, 0, 0)
        time.sleep(.15)
    if process.poll() is None:
        process.terminate()
        raise RuntimeError('Mouse test exceeded its deadline')

result = log_path.read_text()
print(result)
channel.close()
required_phases = {f'{phase}_{cycle}' for phase in ('CAPTURE', 'RELEASE') for cycle in range(1, 11)}
if (process.returncode != 0 or 'OK (1 test)' not in result or
        'INSTRUMENTATION_STATUS_CODE: -3' in result or
        (args.lifecycle and not required_phases.issubset(seen))):
    capture_debug('failure')
    sys.exit(1)
scratch.cleanup()
