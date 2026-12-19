#!/bin/bash
# Installs the debug APK on the running emulator, launches it and reports whether it crashed.
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell am start -W -n com.viciuz.tellopilot/.MainActivity
sleep 20
adb logcat -d > logcat.txt
adb exec-out screencap -p > screen.png
echo "=== pid ==="
adb shell pidof com.viciuz.tellopilot || echo "PROCESS NOT RUNNING"
echo "=== crash ==="
grep -B2 -A40 "FATAL EXCEPTION" logcat.txt | head -120
echo "=== done ==="
