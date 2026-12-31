"""Taps the thing on the emulator's screen that carries the given text or description."""
import re, subprocess, sys, time
import xml.etree.ElementTree as ET
asked = sys.argv[1]
for _ in range(12):
    subprocess.run("adb shell uiautomator dump /sdcard/u.xml", shell=True, capture_output=True)
    x = subprocess.run("adb shell cat /sdcard/u.xml", shell=True, capture_output=True).stdout.decode("utf-8", "replace")
    try: nodes = list(ET.fromstring(x).iter("node"))
    except ET.ParseError: nodes = []
    labels = [(n.get("text", ""), n.get("content-desc", ""), n.get("bounds")) for n in nodes]
    # A slow app of the emulator itself may cover the screen
    blocked = any("responding" in l[0] for l in labels)
    want = "Wait" if blocked else asked
    hits = [l for l in labels if want in l[:2]] or [l for l in labels if want in l[0] or want in l[1]]
    if hits:
        a, b, c, d = map(int, re.findall(r"\d+", hits[0][2]))
        subprocess.run(f"adb shell input tap {(a+c)//2} {(b+d)//2}", shell=True, check=True)
        if not blocked: sys.exit(0)
    time.sleep(1.5)
print([l[:2] for l in labels if l[0] or l[1]])
sys.exit("not on screen: " + asked)
