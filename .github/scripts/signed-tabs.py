"""Navigation in a clean guest profile with both published APKs on the same AVD."""
from pathlib import Path
import os
import re
from subprocess import run
import time
from xml.etree import ElementTree as ET

package = 'com.cboyxd.gitlab'
out = Path('results')
routes = ['projects', 'inbox', 'home']

def adb(*args, strict=True):
    p = run(['adb', *args], capture_output=True, check=strict, timeout=45)
    return p.stdout.decode(errors='replace').strip()

def shell(*args, **kwargs):
    return adb('shell', *args, **kwargs)

def state():
    name = '/sdcard/navigation.xml'
    shell('rm', '-f', name)
    shell('uiautomator', 'dump', name, strict=False)
    xml = adb('exec-out', 'cat', name, strict=False)
    if '<hierarchy' not in xml:
        return {}
    (out / 'last.xml').write_text(xml)
    root = ET.fromstring(xml)
    if any("Pixel Launcher isn't responding" in n.get('text','') for n in root.iter('node')):
        for n in root.iter('node'):
            if n.get('text') == 'Wait':
                shell('input','tap', *center(n))
                break
        return {}
    return {n.get('resource-id','').split('/')[-1][9:]: n for n in root.iter('node')
            if n.get('package') == package and n.get('resource-id','').split('/')[-1].startswith('nav_item_')}

def center(node):
    x,y,r,b = map(int, re.findall(r'\d+', node.get('bounds')))
    return str((x+r)//2), str((y+b)//2)

def wait(tab):
    for _ in range(8):
        tabs = state()
        if all(t in tabs for t in routes) and tabs[tab].get("selected") == "true":
            assert sum(n.get("selected") == "true" for n in tabs.values()) == 1
            return {k: center(v) for k,v in tabs.items()}
        time.sleep(1)
    raise RuntimeError(f"Expected {tab}, last tabs {list(tabs)}")

def screenshot(name):
    with (out / (name + '.png')).open('wb') as stream:
        run(['adb','exec-out','screencap','-p'],check=True,stdout=stream,timeout=40)

def stat(report, name):
    value = re.search(r'^' + re.escape(name) + r':\s*(\d+)', report, re.M)
    if not value:
        raise ValueError(name)
    return int(value[1])

for setting in ('window_animation_scale','transition_animation_scale','animator_duration_scale'):
    shell('settings','put','global',setting,'1')
    assert float(shell('settings','get','global',setting)) == 1

ordered = [('baseline','1.6.1'),('updated','1.6.2')]
fresh = os.environ.get('FRESH_GUEST') == 'true'
balanced = os.environ.get("PAIRS") == "true"
if fresh:
    assert shell("getprop", "ro.kernel.qemu") == "1" and not shell("pm","list","packages",package)
    if balanced:
        # Warm both guests once. Each measured pair uses the reverse order
        # of its neighbour, and both halves contain two runs of each version.
        ordered = [ordered[k] for k in (0,1, 0,1, 1,0, 1,0, 0,1)]
    else:
        ordered.reverse()
for trial,(stage, version) in enumerate(ordered):
    apk = f'artifacts/{stage}/gitlab-mobile/gitlab-mobile-{version}.apk'
    print(version, adb('install','-r',apk), flush=True)
    assert f'versionName={version}' in shell('dumpsys','package',package)
    shell('am','start','-W','-n',package+'/'+package+'.MainActivity')
    tabs = wait('home')
    pid = shell('pidof',package)
    time.sleep(5)
    for route in routes:
        shell('input','tap',*tabs[route])
        tabs = wait(route)
        screenshot(stage+'-'+route)

    if os.environ.get("LATENCY_TEST") == "true":
        exec(Path(__file__).with_name("measure-tab-input.py").read_text())
        if not balanced:
            measure(version, tabs, pid)
        elif trial >= 2:
            measure(f"pass{trial-1}-" + version, tabs, pid)
        else:
            print("Unmeasured warmup", version, flush=True)
        shell('am','force-stop',package)
        if fresh and trial + 1 < len(ordered):
            # Only the guest APK installed above on this new CI emulator.
            # Compare clean starts in the reverse order without downgrading in place.
            assert 'Success' in adb('uninstall',package)
        continue
    counts = []
    for attempt in range(5):
        shell('dumpsys','gfxinfo',package,'reset')
        for route in routes:
            shell('input','tap',*tabs[route])
            tabs = wait(route)
        report = shell('dumpsys','gfxinfo',package,'framestats')
        (out / f'{stage}-{attempt}.txt').write_text(report)
        frames = stat(report,'Total frames rendered')
        janky = stat(report,'Janky frames')
        assert frames > 0 and 0 <= janky <= frames
        counts.append((frames,janky))
        print(version, attempt+1, frames, janky, flush=True)
        assert shell('pidof',package) == pid
    frames,janky = map(sum,zip(*counts))
    row = f'{version}\t{frames}\t{janky}\t{100*janky/frames:.1f}%'
    print('Active tabs, 5 passes at 1x', row, flush=True)
    with (out/'tabs.tsv').open('a') as log:
        print(row,file=log)
    if stage == 'updated':
        for route in (routes, ['inbox','projects','inbox'],['projects','home','projects']):
            shell(' && '.join('input tap ' + ' '.join(tabs[r]) for r in route))
            tabs = wait(route[-1])
        shell('input','keyevent','4')
        wait('home')
        assert shell('pidof',package) == pid
        print('Fast reversals and Back landed on the selected tab without restarting')
    shell('am','force-stop',package)
