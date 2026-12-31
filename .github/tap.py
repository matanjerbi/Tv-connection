import re, subprocess, sys, time
asked = sys.argv[1]
for _ in range(12):
    subprocess.run("adb shell uiautomator dump /sdcard/u.xml", shell=True, capture_output=True)
    x = subprocess.run("adb shell cat /sdcard/u.xml", shell=True, capture_output=True).stdout.decode("utf-8", "replace")
    # A slow app of the emulator itself may cover the screen
    blocked = "responding" in x and "Wait" in x
    want = "Wait" if blocked else asked
    for m in re.finditer(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x):
        if want in m[1]:
            a, b, c, d = map(int, m.groups()[1:])
            subprocess.run(f"adb shell input tap {(a+c)//2} {(b+d)//2}", shell=True, check=True)
            if blocked: break
            sys.exit(0)
    time.sleep(1.5)
sys.exit("not on screen: " + asked)
