import json
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

base = Path(sys.argv[1])
out = base / "evidence"
package = "ru.nyxor.bookfetch.qa"
labels = ("Search", "Catalogs", "Downloads", "My books", "Settings")
observations = []

def adb(*args, binary=False):
    return subprocess.check_output(
        ["adb", "-s", "emulator-5554", *map(str, args)], text=not binary, timeout=60
    )

def sh(*args):
    return adb("shell", *args).strip()

def foreground():
    activity = sh("dumpsys", "activity", "activities")
    matched = re.search(r"(?:topResumedActivity|mResumedActivity)\s*[:=].*?\bu\d+\s+([^ /}]+)", activity)
    if matched:
        return matched[1]
    window = sh("dumpsys", "window", "windows")
    matched = re.search(r"mCurrentFocus=.*?\bu\d+\s+([^ /}]+)", window)
    return matched[1] if matched else "unknown"

def hierarchy(name):
    target = "/data/local/tmp/uo-01.xml"
    sh("rm", "-f", target)
    sh("uiautomator", "dump", target)
    data = adb("exec-out", "cat", target, binary=True)
    (out / f"{name}.xml").write_bytes(data)
    return ET.fromstring(data)

def capture(name):
    (out / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p", binary=True))

def bounds(node):
    return list(map(int, re.findall(r"\d+", node.get("bounds", ""))))

def nav_nodes(root, label):
    found = [
        n for n in root.iter("node")
        if n.get("package") == package and (n.get("clickable") == "true" or n.get("selected") == "true")
        and (n.get("checkable") == "true" or n.get("class") == "android.view.View"
             or n.get("selected") == "true")
        and any(label in (child.get("text"), child.get("content-desc")) for child in n.iter("node"))
    ]
    return sorted(found, key=lambda n: (bounds(n)[2]-bounds(n)[0]) * (bounds(n)[3]-bounds(n)[1]))

def visible_bounds(root, node):
    parent = {child: n for n in root.iter("node") for child in n}
    x1, y1, x2, y2 = bounds(node)
    while node in parent:
        node = parent[node]
        box = bounds(node)
        if box:
            x1, y1 = max(x1, box[0]), max(y1, box[1])
            x2, y2 = min(x2, box[2]), min(y2, box[3])
    return x1, y1, x2, y2

def start(user):
    sh("am", "force-stop", "--user", user, package)
    result = sh("am", "start", "-W", "--user", user, "-n", package+"/ru.nyxor.bookfetch.MainActivity")
    time.sleep(1)
    if foreground() != package:
        raise AssertionError(f"Unexpected foreground {foreground()}: {result}")

def record(value):
    observations.append(value)
    (out / "observations.json").write_text(json.dumps(observations, indent=2) + "\n")
    print(json.dumps(value), flush=True)

def mode(user, value, expected):
    target = "com.android.internal.systemui.navbar." + value
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        current = sh("settings", "--user", user, "get", "secure", "navigation_mode")
        overlays = sh("cmd", "overlay", "list", "--user", user, "android")
        if current == expected and ("[x] "+target in overlays or value == "gestural"):
            return
        if target in overlays:
            try:
                sh("cmd", "overlay", "enable-exclusive", "--category", "--user", user, target)
            except subprocess.CalledProcessError:
                pass
        time.sleep(2)
    raise AssertionError(f"Navigation mode {value} unavailable: {overlays}")

def setup(user, value):
    sh("settings", "--user", user, "put", "secure", "user_setup_complete", value)
    assert sh("settings", "--user", user, "get", "secure", "user_setup_complete") == str(value)
    time.sleep(3)

def tap_probe(user, name, xy):
    start(user)
    tree = hierarchy(name+"-before")
    capture(name+"-before")
    for subsystem in ("input", "window"):
        (out / f"{name}-{subsystem}.txt").write_text(sh("dumpsys", subsystem) + "\n")
    system_back = [
        {k:n.get(k) for k in ("package", "resource-id", "content-desc", "bounds")}
        for n in tree.iter("node")
        if n.get("package")!=package and (n.get("content-desc")=="Back" or
                                         (n.get("resource-id") or "").endswith(":id/back"))
    ]
    sh("input","tap",*xy)
    time.sleep(1.0)
    after=hierarchy(name+"-after")
    active=next(after.iter("node")).get("package")
    capture(name+"-after")
    row = [bounds(n) for n in nav_nodes(tree, "My books")]
    selected = [bounds(n) for n in nav_nodes(after, "My books") if n.get("selected") == "true"]
    record(dict(name=name, tap=xy, row=row, back=system_back, foreground=active, selected=selected))
    if not any(x1 <= xy[0] < x2 and y1 <= xy[1] < y2 for x1, y1, x2, y2 in row):
        raise AssertionError(f"{name}: {xy} is outside the My books item")
    if active != package or not selected:
        raise AssertionError(f"{name}: My books did not open at {xy}")


def reach(user, name, width):
    sh("wm","size",f"{width}x840")
    start(user)
    tree=hierarchy(name+"-start")
    capture(name+"-start")
    for index,label in enumerate(labels[1:] + labels[:1]):
        for attempt in range(8):
            items=nav_nodes(tree,label)
            if items and visible_bounds(tree,items[0])[3]-visible_bounds(tree,items[0])[1]>=75:
                break
            panes=[bounds(n) for n in tree.iter("node") if n.get("package")==package and
                   n.get("scrollable")=="true" and bounds(n)]
            if width==960:
                pane=max((b for b in panes if b[2]-b[0]>width//2),key=lambda b:b[1])
            else:
                pane=min((b for b in panes if b[2]<width//2),key=lambda b:b[0])
            x1,y1,x2,y2=pane
            x=(x1+x2)//2
            # Leave clearance below the first touch for the Android Home gesture.
            top = y1 + 22
            lower = y1 + (y2-y1)*2//3 if width == 960 else y2 - 20
            y_start, y_end = (top,lower) if label=="Search" else (lower,top)
            sh("input","swipe",x,y_start,x,y_end,400)
            tree=hierarchy(f"{name}-{index}-scroll-{attempt}")
        else:
            raise AssertionError(f"Could not reach {name} {label}")
        x1,y1,x2,y2=visible_bounds(tree,items[0])
        xy=((x1+x2)//2,(y1+y2)//2)
        sh("input","tap",*xy)
        time.sleep(.4)
        tree=hierarchy(f"{name}-{index}-selected")
        capture(f"{name}-{index}-selected")
        selected=[bounds(n) for n in nav_nodes(tree,label) if n.get("selected")=="true"]
        active=foreground()
        record(dict(name=name,label=label,tap=xy,selected=selected,foreground=active,scroll=attempt))
        if not selected or active!=package:
            raise AssertionError(f"{name} {label} did not select")

for prop in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
    sh("settings","put","global",prop,0)
sh("settings","put","global","device_provisioned",1)
sh("settings","--user",0,"put","secure","user_setup_complete",1)
assert "Success" in adb("install",base / "candidate.apk")
# The A/B experiment already ran in a secondary profile. The reachability
# control uses the provisioned owner of this new disposable emulator.
user=0
original_setup=sh("settings","--user",user,"get","secure","user_setup_complete")
sh("settings","--user",user,"put","system","font_scale","2.0")
mode(user,"gestural","2")
sh("wm","size","1560x840")
sh("wm","density",480)
sh("input","keyevent","KEYCODE_WAKEUP")
sh("wm","dismiss-keyguard")
record(dict(name="environment", product=sh("getprop","ro.product.model"),
            fingerprint=sh("getprop","ro.build.fingerprint"), api=sh("getprop","ro.build.version.sdk"),
            locale=sh("getprop","persist.sys.locale"), size=sh("wm","size"), density=sh("wm","density"),
            font=sh("settings","--user",user,"get","system","font_scale"),original_setup=original_setup,
            navigation=sh("settings","--user",user,"get","secure","navigation_mode")))

setup(user,1)
sh("wm","size","1560x840")
tap_probe(user, "complete-left", (210, 624))
for name, gesture in (
    ("edge-left", (24, 398, 372, 398, 180)),
    ("edge-right", (1535, 398, 1187, 398, 180)),
    ("key-back-control", None),
):
    # A known previous task gives the system a deterministic Back destination.
    sh("am","start","-W","-a","android.settings.SETTINGS")
    start(user)
    capture(name+"-before")
    if gesture:
        sh("input","touchscreen","swipe",*gesture)
    else:
        sh("input","keyevent","KEYCODE_BACK")
    for attempt in range(10):
        time.sleep(.5)
        if foreground()=="com.android.settings":
            break
    after=hierarchy(name+"-after")
    capture(name+"-after")
    for subsystem in ("input", "window", "activity"):
        args=("service","com.android.systemui/.SystemUIService") if subsystem=="activity" else ()
        (out / f"{name}-{subsystem}.txt").write_text(sh("dumpsys",subsystem,*args)+"\n")
    active = foreground()
    hierarchy_package = next(after.iter("node")).get("package")
    record(dict(name=name, swipe=gesture, foreground=active, hierarchy_package=hierarchy_package))
    if active != "com.android.settings" or hierarchy_package != active:
        raise AssertionError(f"{name}: Back did not return to Android Settings")

reach(user, "gesture-rail", 1560)
reach(user, "gesture-bottom", 960)
mode(user, "threebutton", "0")
reach(user, "threebutton-rail", 1560)
reach(user, "threebutton-bottom", 960)
