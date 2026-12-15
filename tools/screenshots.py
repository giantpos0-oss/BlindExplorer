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

def clear_anr():
    """The emulator is slow, so Android sometimes shows "isn't responding": choose Wait."""
    for label, b in nodes():
        if "isn't responding" in label or label.startswith("Wait|"):
            for l2, b2 in nodes():
                if l2.startswith("Wait|"):
                    adb("shell", "input", "tap", str((b2[0] + b2[2]) // 2), str((b2[1] + b2[3]) // 2)); time.sleep(2)
            return

def tap(text, exact=False, wait=20):
    clear_anr()
    b = find(text, exact, wait)
    if not b:
        print(f"Couldn't find {text!r}. On screen:", [l for l, _ in nodes() if l != "|"][:60]); return False
    adb("shell", "input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(2); return True

def scroll_to(text, tries=40):
    for _ in range(tries):
        if find(text, wait=2): return True
        adb("shell", "input", "swipe", "540", "1800", "540", "1000", "400"); time.sleep(1)
    return False

def to_top():
    for _ in range(8): adb("shell", "input", "swipe", "540", "700", "540", "2400", "150")
    time.sleep(1)

def hide_keyboard():
    if "mInputShown=true" in adb("shell", "dumpsys", "input_method", check=False):
        adb("shell", "input", "keyevent", "BACK"); time.sleep(2)

def shot(name):
    time.sleep(3)
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, check=True).stdout)
    print("Saved", name)

# A walk north along 7th Street NW, from Pennsylvania Avenue to F Street.
WALK = [(38.89350, -77.02195), (38.89420, -77.02195), (38.89500, -77.02195), (38.89580, -77.02195),
        (38.89660, -77.02195), (38.89740, -77.02195), (38.89800, -77.02195)]

for _ in range(3): geo(*WALK[0]); time.sleep(1)
for p in ["ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "POST_NOTIFICATIONS", "ACCESS_BACKGROUND_LOCATION"]:
    adb("shell", "pm", "grant", PKG, f"android.permission.{p}", check=False)
# Let the emulator settle, then start BlindExplorer and wait until its tabs show.
time.sleep(60); clear_anr()
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
for _ in range(30):
    clear_anr()
    if find("Settings and help", exact=True, wait=5): break
    time.sleep(5)
for _ in range(3):  # Any permission or first-run prompt.
    for b in ["While using the app", "Allow", "OK", "Continue", "Not now"]:
        if find(b, exact=True, wait=2): tap(b, exact=True)

# The map first.
tap("Settings and help", exact=True)
scroll_to("Offline maps"); tap("Offline maps", exact=True)
scroll_to("Washington, D.C."); tap("Download Washington, D.C. map")
end = time.time() + 900
while time.time() < end:
    to_top()
    if find("Delete Washington, D.C. map", wait=3): break
    time.sleep(15)
print("Location:", [l for l in adb("shell", "dumpsys", "location", check=False).splitlines() if "last location" in l.lower()][:3])
to_top(); shot("5-offline-maps")
adb("shell", "input", "keyevent", "BACK"); time.sleep(2)
to_top(); shot("4-settings")

# Explore, walking.
tap("Explore", exact=True)
for p in WALK:
    geo(*p); time.sleep(4)
to_top(); shot("1-explore")

# Where to: a search.
tap("Where to", exact=True)
if tap("Address or place name"):
    adb("shell", "input", "text", "museum"); adb("shell", "input", "keyevent", "ENTER"); time.sleep(8)
    hide_keyboard()
shot("2-where-to")

tap("Map browsing", exact=True)
shot("3-map-browsing")
print("Done")
