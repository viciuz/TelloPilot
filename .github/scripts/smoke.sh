#!/bin/bash
# Installs the debug APK on the running emulator, launches it, opens the More menu
# and reports whether the app crashed.
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null
  adb pull /sdcard/ui.xml ui.xml > /dev/null
  python3 - "$1" <<'PY'
import re, sys, subprocess
text = sys.argv[1]
xml = open("ui.xml", encoding="utf-8").read()
for m in re.finditer(r'<node[^>]*text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    if m.group(1) == text:
        x = (int(m.group(2)) + int(m.group(4))) // 2
        y = (int(m.group(3)) + int(m.group(5))) // 2
        subprocess.run(["adb", "shell", "input", "tap", str(x), str(y)])
        print("tapped", text, x, y)
        break
else:
    print("not found:", text)
PY
}

echo "=== upgrade test: previous release -> this build ==="
curl -sL -o old.apk https://github.com/viciuz/TelloPilot/releases/download/v1.4.2/app-debug.apk
adb install old.apk
adb shell dumpsys package com.viciuz.tellopilot | grep -E "versionCode|versionName" | head -2
adb install -r app/build/outputs/apk/debug/app-debug.apk && echo "UPGRADE OK" || echo "UPGRADE FAILED"
adb shell dumpsys package com.viciuz.tellopilot | grep -E "versionCode|versionName" | head -2
echo "=== end upgrade test ==="
adb logcat -c
adb shell am start -W -n com.viciuz.tellopilot/.MainActivity
sleep 12
adb exec-out screencap -p > screen.png
tap_text "Cancel"
sleep 2
tap_text "More"
sleep 2
adb exec-out screencap -p > screen_more.png
tap_text "Gamepad / Bluetooth controller..."
sleep 2
adb exec-out screencap -p > screen_gamepad.png
adb logcat -d > logcat.txt
echo "=== pid ==="
adb shell pidof com.viciuz.tellopilot || echo "PROCESS NOT RUNNING"
echo "=== crash ==="
grep -B2 -A40 "FATAL EXCEPTION" logcat.txt | head -120
echo "=== done ==="
