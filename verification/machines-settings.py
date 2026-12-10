#!/usr/bin/env python3
"""Settings › Machines v2 acceptance on the disposable emulator (debug MachinesProbeActivity fixture).

Covers: load failure + Try Again, headerless mine/teammates grouping with cloud machines hidden,
own detail (Ping, Folders drill-down, More › Rename with unsaved guard, Revoke), teammate read-only,
offline Remove, dark list + detail, E2EE, member (no admin remove), cloud-only empty state and the
search field past eight machines. Screenshots land in verification/evidence/machines-settings/.
"""
import json, os, re, subprocess, time, xml.etree.ElementTree as ET
from pathlib import Path

ADB = os.environ.get('ADB', str(Path.home() / 'Library/Android/sdk/platform-tools/adb'))
SERIAL = os.environ.get('ANDROID_SERIAL', 'emulator-5554')
OUT = Path(__file__).resolve().parent / 'evidence/machines-settings'
OUT.mkdir(parents=True, exist_ok=True)
for old in OUT.glob('*.png'):
    old.unlink()

CLOUD_WORDS = ['Lody Cloud Machine', 'Cloud Runner', 'Add Cloud Machine', 'Cloud Compute', 'Wake Machine']
CHROME_WORDS = ['Workspace Machines', 'Your Private Machines', 'All (', 'Online (', 'Mine (', 'Read-only',
                'Overview', 'Danger Zone', 'Connected Folders']


def adb(*args):
    return subprocess.check_output([ADB, '-s', SERIAL, *args])


def dump():
    for _ in range(10):
        try:
            output = adb('shell', 'uiautomator', 'dump', '/sdcard/lody-machines.xml')
            if b'dumped to' in output:
                return ET.fromstring(adb('shell', 'cat', '/sdcard/lody-machines.xml'))
        except Exception:
            pass
        time.sleep(0.5)
    raise AssertionError('Accessibility root unavailable')


def labels(node):
    return [(node.get('text') or ''), (node.get('content-desc') or '')]


def matches(node, label, partial):
    for value in labels(node):
        if not value:
            continue
        if partial and label in value:
            return True
        if not partial and (value == label or label in value.split(', ')):
            return True
    return False


def find_nodes(label, partial=False, tree=None):
    tree = tree if tree is not None else dump()
    return [n for n in tree.iter('node') if matches(n, label, partial)]


def bounds(node):
    return tuple(map(int, re.findall(r'\d+', node.get('bounds'))))


def wait(label, partial=False, timeout=25):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        found = find_nodes(label, partial=partial)
        if found:
            return found[0]
        time.sleep(0.4)
    raise AssertionError(f'Missing UI: {label}')


def gone(label, partial=False, timeout=15):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if not find_nodes(label, partial=partial):
            return
        time.sleep(0.4)
    raise AssertionError(f'UI did not disappear: {label}')


def absent(label, partial=False, why=''):
    assert not find_nodes(label, partial=partial), f'Unexpected UI: {label} {why}'


def tap_node(n):
    x1, y1, x2, y2 = bounds(n)
    adb('shell', 'input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))
    time.sleep(0.6)


def tap(label, partial=False):
    tap_node(wait(label, partial=partial))


def tap_dialog_button(label, title):
    """Taps the dialog button below the dialog title (the page behind may have a row with the same text)."""
    tree = dump()
    head = find_nodes(title, tree=tree)
    assert head, f'Missing dialog: {title}'
    top = bounds(head[0])[1]
    candidates = [n for n in find_nodes(label, tree=tree) if bounds(n)[1] > top]
    assert candidates, f'Missing dialog button: {label}'
    tap_node(min(candidates, key=lambda n: bounds(n)[1] - top))


def scroll_to(label, partial=False):
    for _ in range(8):
        found = find_nodes(label, partial=partial)
        if found:
            return found[0]
        adb('shell', 'input', 'swipe', '540', '1700', '540', '900', '300')
        time.sleep(0.5)
    raise AssertionError(f'Missing scrolled UI: {label}')


def shot(name):
    time.sleep(0.8)
    (OUT / f'{name}.png').write_bytes(adb('exec-out', 'screencap', '-p'))


def back():
    tap('Back')


def launch(scenario='live', dark=False, fail_first=False):
    adb('shell', 'am', 'start', '-S', '-W',
        '-n', 'ai.lody.android/app.lody.android.diagnostics.MachinesProbeActivity',
        '--es', 'scenario', scenario,
        '--ez', 'dark', 'true' if dark else 'false',
        '--ez', 'failFirst', 'true' if fail_first else 'false')
    time.sleep(1.2)


def row(name):
    """List rows expose one merged label starting with the machine name."""
    tree = dump()
    found = [n for n in tree.iter('node') if (n.get('content-desc') or '').startswith(name + ',')]
    return found[0] if found else None


def wait_row(name, timeout=25):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        n = row(name)
        if n is not None:
            return n
        time.sleep(0.4)
    raise AssertionError(f'Missing row: {name}')


def assert_no_cloud_or_chrome():
    tree = dump()
    for word in CLOUD_WORDS + CHROME_WORDS:
        assert not find_nodes(word, partial=True, tree=tree), f'Hidden/removed UI is visible: {word}'


results = {}

# 1. Load failure without cache, then Try Again.
launch('live', fail_first=True)
wait('Machines Unavailable')
wait('Check your connection and try again.')
shot('machines-unavailable-light')
tap('Try Again')
wait_row('Studio Mac')
results['loadRetry'] = True

# 2. Headerless groups: mine (online first, then name), then teammates; cloud machines hidden; no search at 4.
order = ['Studio Mac', 'Build Box', 'Alice MacBook', 'Bob Workstation']
ys = [bounds(wait_row(name))[1] for name in order]
assert ys == sorted(ys), f'Unexpected order {list(zip(order, ys))}'
assert_no_cloud_or_chrome()
absent('Search', why='(search appears only past 8 machines)')
studio, build, alice = row('Studio Mac'), row('Build Box'), row('Alice MacBook')
assert 'Private' in build.get('content-desc'), build.get('content-desc')
assert 'Private' not in studio.get('content-desc'), studio.get('content-desc')
assert 'Online' in studio.get('content-desc') and 'Offline' in build.get('content-desc')
assert 'Alice' in alice.get('content-desc').split(', ')[1], alice.get('content-desc')
wait('Alice')  # teammate subtitle
shot('machines-list-light')
results['listGrouping'] = True

# 3. Own machine detail: hero, share switch, Ping.
tap_node(wait_row('Studio Mac'))
wait('macOS · v0.120.0')
wait('Share with Workspace')
wait('Folders')
wait('Agents')
absent('Remove', why='(online machines have no Remove)')
tap('Ping')
wait('36 ms')
wait('Revoke Access')
shot('machines-detail-own-light')
results['ping'] = True

# 4. Folders drill-down and back.
tap('Folders')
wait('lody-ios')
wait('/Users/leon/lody-ios')
shot('machines-folders-light')
back()
wait('Ping')
results['foldersDrilldown'] = True

# 5. More › Rename with the unsaved guard, then Save.
tap('More')
wait('Copy ID')
tap('Rename')
wait('Rename')
time.sleep(0.6)
adb('shell', 'input', 'text', '%sPro')
time.sleep(0.6)
tap('Cancel')
wait('Discard Changes?')
shot('machines-rename-discard-light')
tap('Keep Editing')
gone('Discard Changes?')
tap('Save')
wait('Studio Mac Pro')
wait('Share with Workspace')  # back on the detail page
results['renameUnsavedGuard'] = True

# 6. Revoke with confirmation.
tap(scroll_to('Revoke Access').get('text') or 'Revoke Access')
wait('Revoke Access?')
wait('will be signed out of all workspaces', partial=True)
shot('machines-revoke-confirm-light')
tap_dialog_button('Revoke', 'Revoke Access?')
gone('Revoke Access')
results['revokeConfirm'] = True

# 7. Back to the list: the rename persisted.
back()
wait_row('Studio Mac Pro')
results['renamePersisted'] = True

# 8. Teammate machine: read-only (no share, ping, revoke, remove; More offers only Copy ID).
tap_node(wait_row('Alice MacBook'))
wait('Alice · macOS · v0.120.0')
wait('Folders')
for word in ['Share with Workspace', 'Ping', 'Revoke Access', 'Remove']:
    absent(word, why='on a teammate machine')
shot('machines-detail-teammate-light')
tap('More')
wait('Copy ID')
absent('Rename', why='in a teammate More menu')
tap('Copy ID')
wait('Copied')
back()
wait_row('Studio Mac Pro')
results['teammateReadOnly'] = True

# 9. Offline own machine: Remove with confirmation, then gone from the list.
tap_node(wait_row('Build Box'))
wait('Linux · v0.119.0')
absent('Ping', why='on an offline machine')
tap('Remove')
wait('Remove Machine?')
wait('will be removed from this workspace', partial=True)
shot('machines-remove-confirm-light')
tap_dialog_button('Remove', 'Remove Machine?')
wait_row('Studio Mac Pro')
time.sleep(1.0)
assert row('Build Box') is None, 'Removed machine still listed'
results['offlineRemove'] = True

# 10. Admin may remove an offline teammate machine; a member may not.
tap_node(wait_row('Bob Workstation'))
wait('Bob · Windows · v0.118.2')
wait('Remove')
back()
launch('member')
tap_node(wait_row('Bob Workstation'))
wait('Bob · Windows · v0.118.2')
absent('Remove', why='for a non-admin on a teammate machine')
results['memberNoRemove'] = True

# 11. Dark list + detail.
launch('dark')
wait_row('Studio Mac')
assert_no_cloud_or_chrome()
shot('machines-list-dark')
tap_node(wait_row('Studio Mac'))
tap('Ping')
wait('36 ms')
shot('machines-detail-own-dark')
results['darkTheme'] = True

# 12. E2EE (dark): no share switch, no revoke, no lock; rename and ping still offered.
launch('e2ee', dark=True)
wait_row('Studio Mac')
assert 'Private' not in row('Build Box').get('content-desc')
shot('machines-list-e2ee-dark')
tap_node(wait_row('Studio Mac'))
wait('Ping')
absent('Share with Workspace', why='in an E2EE workspace')
absent('Revoke Access', why='in an E2EE workspace')
shot('machines-detail-e2ee-dark')
tap('More')
wait('Rename')
adb('shell', 'input', 'keyevent', 'KEYCODE_BACK')
results['e2ee'] = True

# 13. Only cloud machines: the empty state.
launch('empty')
wait('No Machines')
wait('Run Lody on a computer to see it here.')
assert_no_cloud_or_chrome()
shot('machines-empty-light')
results['cloudOnlyEmpty'] = True

# 14. Past eight machines the search field appears and filters both groups.
launch('many')
wait('Search')
wait_row('Studio Mac')
shot('machines-many-search-light')
tap('Search')
adb('shell', 'input', 'text', 'Alpha')
wait_row('Alpha Workstation')
time.sleep(0.6)
assert row('Studio Mac') is None, 'Search did not filter'
shot('machines-many-search-filtered-light')
adb('shell', 'input', 'text', 'zzz')
wait('No Results')
results['search'] = True

results['evidenceDir'] = str(OUT)
print(json.dumps(results, indent=1))
