"""Records the Play Console permission demo video on an emulator (see .github/workflows/demo-video.yml).

One video shows every use Play asks about: the accessibility service (map gestures), and the
location, microphone and data sync foreground services. Each scene is a separate recording with a
caption; ffmpeg joins them into demo/blindexplorer-permissions-demo.mp4.
"""
import os, re, subprocess, time, xml.etree.ElementTree as ET

PKG = "com.willwalsh.treker"
OUT = "demo"; os.makedirs(OUT, exist_ok=True)
FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
clips = []

def adb(*a, check=False):
    return subprocess.run(["adb", *a], capture_output=True, text=True, check=check).stdout

def geo(lat, lon): adb("emu", "geo", "fix", str(lon), str(lat))

def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    xml = adb("shell", "cat", "/sdcard/ui.xml")
    try: root = ET.fromstring(xml[xml.find("<"):])
    except ET.ParseError: return []
    out = []
    for n in root.iter("node"):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if m: out.append(((n.get("text") or "") + "|" + (n.get("content-desc") or ""), tuple(map(int, m.groups()))))
    return out

def find(text, exact=False, wait=20):
    end = time.time() + wait
    while time.time() < end:
        for label, b in nodes():
            parts = label.split("|")
            if (text in parts) if exact else any(text.lower() in p.lower() for p in parts): return b
        time.sleep(1)
    return None

def clear_anr():
    for label, _ in nodes():
        if "isn't responding" in label:
            b = find("Wait", exact=True, wait=2)
            if b: adb("shell", "input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(2)
            return

def tap(text, exact=False, wait=20):
    clear_anr()
    b = find(text, exact, wait)
    if not b:
        print(f"Couldn't find {text!r}. On screen:", [l for l, _ in nodes() if l != "|"][:50]); return False
    adb("shell", "input", "tap", str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(2); return True

def scroll_to(text, tries=40):
    for _ in range(tries):
        if find(text, wait=2): return True
        adb("shell", "input", "swipe", "540", "1800", "540", "1000", "400"); time.sleep(1)
    return False

def to_top():
    for _ in range(8): adb("shell", "input", "swipe", "540", "700", "540", "2400", "150")

class Scene:
    """Records the screen while the block runs, then captions it."""
    def __init__(self, name, caption): self.name, self.caption = name, caption
    def __enter__(self):
        adb("shell", "rm", "-f", f"/sdcard/{self.name}.mp4")
        self.p = subprocess.Popen(["adb", "shell", "screenrecord", "--bit-rate", "3000000", "--time-limit", "170", f"/sdcard/{self.name}.mp4"])
        time.sleep(2)
    def __exit__(self, *_):
        time.sleep(3)
        adb("shell", "pkill", "-INT", "screenrecord"); time.sleep(3); self.p.wait(timeout=30)
        raw = f"{OUT}/{self.name}-raw.mp4"; adb("pull", f"/sdcard/{self.name}.mp4", raw)
        out = f"{OUT}/{self.name}.mp4"
        # One drawtext per caption line (a newline inside drawtext shows as a box), over a blue band.
        lines = self.caption.split("\n")
        vf = f"scale=720:-2,fps=30,drawbox=x=0:y=40:w=iw:h={30 + 38 * len(lines)}:color=0x0D47A1@0.94:t=fill"
        for i, line in enumerate(lines):
            f = f"{OUT}/{self.name}-{i}.txt"; open(f, "w").write(line)
            vf += f",drawtext=fontfile={FONT}:textfile={f}:fontsize=26:fontcolor=white:x=(w-text_w)/2:y={55 + 38 * i}"
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", raw, "-vf", vf,
            "-c:v", "libx264", "-preset", "veryfast", "-crf", "26", "-pix_fmt", "yuv420p", "-an", out], check=True)
        clips.append(out); print("Recorded", self.name)

# Setup, off camera: no "isn't responding" popups (the emulator is slow), permissions, location in
# Washington, D.C., and the D.C. map.
adb("shell", "settings", "put", "global", "hide_error_dialogs", "1")
adb("shell", "settings", "put", "global", "anr_show_background", "0")
WALK = [(38.89350, -77.02195), (38.89500, -77.02195), (38.89660, -77.02195), (38.89800, -77.02195)]
for _ in range(3): geo(*WALK[0]); time.sleep(1)
for p in ["ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "POST_NOTIFICATIONS", "RECORD_AUDIO"]:
    adb("shell", "pm", "grant", PKG, f"android.permission.{p}")
time.sleep(60); clear_anr()
adb("shell", "am", "start", "-W", "-n", f"{PKG}/.MainActivity")
for _ in range(30):
    clear_anr()
    if find("Settings and help", exact=True, wait=5): break
tap("Settings and help", exact=True); scroll_to("Offline maps"); tap("Offline maps", exact=True)
scroll_to("Washington, D.C."); tap("Download Washington, D.C. map")
end = time.time() + 900
while time.time() < end:
    to_top()
    if find("Delete Washington, D.C. map", wait=3): break
    time.sleep(15)
adb("shell", "input", "keyevent", "BACK"); time.sleep(2)

with Scene("1-open", "BlindExplorer: GPS for blind and\nlow-vision people. This video shows\neach permission it uses."):
    tap("Explore", exact=True); to_top(); time.sleep(4)

with Scene("2-accessibility", "Accessibility service: the user turns on\n\"BlindExplorer map gestures\" in\nAndroid's accessibility settings."):
    adb("shell", "am", "start", "-a", "android.settings.ACCESSIBILITY_SETTINGS"); time.sleep(4)
    scroll_to("BlindExplorer map gestures"); tap("BlindExplorer map gestures"); time.sleep(2)
    tap("Use BlindExplorer map gestures") or tap("BlindExplorer map gestures", wait=5)
    time.sleep(2); tap("Allow", exact=True, wait=8); time.sleep(3)

with Scene("3-gestures", "Map gestures in use: swipes on the map\nbrowsing area go to BlindExplorer, not\nthe screen reader, to step along streets."):
    adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity"); time.sleep(4)
    tap("Map browsing", exact=True); tap("Start from my location", wait=10); time.sleep(3)
    for d in [("540", "2300", "540", "1900"), ("540", "2300", "540", "1900"), ("300", "2100", "800", "2100"), ("540", "2300", "540", "1900")]:
        adb("shell", "input", "swipe", *d, "200"); time.sleep(3)

with Scene("4-location", "Location service (navigation): streets\nare announced with the screen off or\nanother app open. A notification shows."):
    tap("Explore", exact=True); to_top()
    for p in WALK: geo(*p); time.sleep(3)
    adb("shell", "input", "keyevent", "HOME"); time.sleep(2)
    adb("shell", "cmd", "statusbar", "expand-notifications"); time.sleep(6)
    adb("shell", "cmd", "statusbar", "collapse")

with Scene("5-microphone", "Microphone service: with voice control\non, BlindExplorer listens for the wake\nword \"wake up\". A notification shows."):
    adb("shell", "am", "start", "-n", f"{PKG}/.MainActivity"); time.sleep(3)
    tap("Explore", exact=True); to_top()
    tap("Voice control"); tap("Continue", exact=True, wait=8)
    end = time.time() + 240
    while time.time() < end and find("Downloading", wait=3): time.sleep(5)
    time.sleep(5)
    adb("shell", "input", "keyevent", "HOME"); time.sleep(2)
    adb("shell", "cmd", "statusbar", "expand-notifications"); time.sleep(6)
    adb("shell", "cmd", "statusbar", "collapse")
print("Crashes so far:", [l for l in adb("logcat", "-d", "-b", "crash").splitlines()][:60])
print("Voice log:", [l for l in adb("logcat", "-d").splitlines() if "BlindExplorer" in l or "Voice" in l or "vosk" in l.lower()][-40:])

# Make the installed D.C. map look old, so the background check finds a newer one.
adb("shell", "run-as", PKG, "sqlite3", "files/maps/us-district-of-columbia.db", "UPDATE meta SET value='2000-01-01' WHERE key='built'")
with Scene("6-datasync", "Data sync service: a newer offline map\ndownloads in the background as\n\"Updating maps\", even with the app closed."):
    # BlindExplorer in the background (not force-stopped, which would cancel its background jobs).
    adb("shell", "input", "keyevent", "HOME"); time.sleep(2)
    jobs = re.findall(r"JOB #u\d+a\d+/(\d+):[^\n]*" + PKG, adb("shell", "dumpsys", "jobscheduler"))
    for j in set(jobs): adb("shell", "cmd", "jobscheduler", "run", "-f", PKG, j)
    adb("shell", "cmd", "statusbar", "expand-notifications")
    for _ in range(12): time.sleep(2)
    adb("shell", "cmd", "statusbar", "collapse")

open(f"{OUT}/list.txt", "w").write("".join(f"file '{os.path.basename(c)}'\n" for c in clips))
subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", f"{OUT}/list.txt", "-c", "copy",
    f"{OUT}/blindexplorer-permissions-demo.mp4"], check=True)
print("Map update log:", [l for l in adb("logcat", "-d").splitlines() if "WM-" in l or "MapUpdate" in l][-30:])
print("Done")
