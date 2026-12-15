"""Takes the Play Store screenshots on an emulator (see .github/workflows/screenshots.yml).

Drives the real app with adb: downloads the Washington, D.C. map, then visits the main screens
while the emulator's location moves along 7th Street NW. Pictures go to screenshots/.
"""
import os, re, subprocess, sys, time, xml.etree.ElementTree as ET

PKG = "com.willwalsh.treker"
OUT = "screenshots"; os.makedirs(OUT, exist_ok=True)

def adb(*a, check=True):
    return subprocess.run(["adb", *a], capture_output=True, text=True, check=check).stdout

def geo(lat, lon):
    adb("emu", "geo", "fix", str(lon), str(lat), check=False)

def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
    xml = adb("shell", "cat", "/sdcard/ui.xml", check=False)
    try: root = ET.fromstring(xml[xml.find("<"):])
    except ET.ParseError: return []
    out = []
    for n in root.iter("node"):
        label = (n.get("text") or "") + "|" + (n.get("content-desc") or "")
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if m: out.append((label, tuple(map(int, m.groups()))))
    return out

def find(text, exact=False, wait=20):
    end = time.time() + wait
    while time.time() < end:
        for label, b in nodes():
            parts = label.split("|")
            if (text in parts) if exact else any(text.lower() in p.lower() for p in parts):
                return b
        time.sleep(1)
    return None

def tap(text, exact=False, wait=20):
    b = find(text, exact, wait)
    if not b:
        print(f"Couldn't find {text!r}. On screen:", [l for l, _ in nodes() if l != "|"][:60]); return False
    adb("shell", "input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(2); return True

def scroll_to(text, tries=12):
    for _ in range(tries):
        if find(text, wait=2): return True
        adb("shell", "input", "swipe", "540", "1800", "540", "700", "300"); time.sleep(1)
    return False

def shot(name):
    time.sleep(3)
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, check=True).stdout)
    print("Saved", name)

# A walk north along 7th Street NW, from Pennsylvania Avenue to F Street.
WALK = [(38.89350, -77.02195), (38.89420, -77.02195), (38.89500, -77.02195), (38.89580, -77.02195),
        (38.89660, -77.02195), (38.89740, -77.02195), (38.89800, -77.02195)]

geo(*WALK[0])
for p in ["ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "POST_NOTIFICATIONS", "ACCESS_BACKGROUND_LOCATION"]:
    adb("shell", "pm", "grant", PKG, f"android.permission.{p}", check=False)
adb("shell", "monkey", "-p", PKG, "-c", "android.intent.category.LAUNCHER", "1")
time.sleep(15)
for _ in range(3):  # Any permission or first-run prompt.
    for b in ["While using the app", "Allow", "OK", "Continue", "Not now"]:
        if find(b, exact=True, wait=2): tap(b, exact=True)

# The map first.
tap("Settings and help", exact=True)
scroll_to("Offline maps"); tap("Offline maps", exact=True)
scroll_to("Washington, D.C."); tap("Download Washington, D.C. map")
end = time.time() + 900
while time.time() < end and not find("Delete Washington, D.C. map", wait=5): time.sleep(10)
adb("shell", "input", "swipe", "540", "700", "540", "1800", "300"); adb("shell", "input", "swipe", "540", "700", "540", "1800", "300")
shot("5-offline-maps")
adb("shell", "input", "keyevent", "BACK"); time.sleep(2)
shot("4-settings")

# Explore, walking.
tap("Explore", exact=True)
for p in WALK:
    geo(*p); time.sleep(4)
shot("1-explore")

# Where to: a search.
tap("Where to", exact=True)
if tap("Address or place name"):
    adb("shell", "input", "text", "museum"); adb("shell", "input", "keyevent", "ENTER"); time.sleep(8)
    adb("shell", "input", "keyevent", "BACK"); time.sleep(2)
shot("2-where-to")

tap("Map browsing", exact=True)
shot("3-map-browsing")
print("Done")
