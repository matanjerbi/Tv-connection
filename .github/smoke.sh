#!/bin/bash
# Opens the app on an emulator and fails on a crash
set -ex
mkdir -p smoke
adb install Hakrana.apk
adb shell pm grant com.matan.hakrana android.permission.POST_NOTIFICATIONS
adb logcat -c
adb shell am start -W -n com.matan.hakrana/.MainActivity
sleep 12
adb exec-out screencap -p > smoke/home.png
adb logcat -d > smoke/log.txt
if grep -A8 "FATAL EXCEPTION" smoke/log.txt; then exit 1; fi
adb shell pidof com.matan.hakrana
