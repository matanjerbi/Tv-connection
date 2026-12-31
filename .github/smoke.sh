#!/bin/bash
# The whole way on an emulator, against a pretend TV: library, casting, seeking, lock screen, next episode
set -ex
mkdir -p smoke
P=com.matan.hakrana
tap() { python3 .github/tap.py "$1"; }
shot() { adb exec-out screencap -p > "smoke/$1.png"; }
has() { for i in $(seq 1 "${2:-15}"); do grep -q "$1" smoke/tv.txt && return 0; sleep 1; done; echo "missing: $1"; cat smoke/tv.txt; return 1; }
trap 'kill $TV || true; shot last || true; adb logcat -d > smoke/log.txt || true; grep -A12 "FATAL EXCEPTION" smoke/log.txt || true; grep " hakrana *:" smoke/log.txt || true; cat smoke/tv_err.txt' EXIT
touch smoke/tv.txt
# Detached from the output: a background child would keep the CI step open forever
python3 .github/fake_tv.py > smoke/tv_err.txt 2>&1 &
TV=$!
for e in 1 2; do ffmpeg -loglevel error -y -f lavfi -i testsrc=d=100:s=640x360:r=10 -g 20 -pix_fmt yuv420p "Show.S01E0$e.mp4"; done
adb root; sleep 3; adb wait-for-device
# The emulator's own slow apps must not cover the screen
adb shell settings put global hide_error_dialogs 1
adb install Hakrana.apk
adb shell mkdir -p /sdcard/Movies
for e in 1 2; do adb push "Show.S01E0$e.mp4" /sdcard/Movies/; done
adb push Show.S01E01.mp4 /sdcard/Movies/Extra.mp4
adb shell content call --uri content://media --method scan_volume --arg external_primary
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell pm grant $P android.permission.READ_MEDIA_VIDEO
# The emulator's network has no multicast, so the TV is known from "last time"
U=$(adb shell stat -c %u /data/data/$P | tr -d '\r')
echo '<map><string name="lastTv">http://10.0.2.2:8899/d.xml</string><string name="lastTvId">uuid:fake</string></map>' > h.xml
adb shell mkdir -p /data/data/$P/shared_prefs
adb push h.xml /data/data/$P/shared_prefs/hakrana.xml
adb shell chown -R $U:$U /data/data/$P/shared_prefs
adb shell restorecon -R /data/data/$P
adb shell locksettings set-disabled false
adb logcat -c
adb shell am start -W -n $P/.MainActivity
# A folder with both episodes
tap "תיקייה חדשה"; sleep 2; adb shell input text Series; tap "שמור"; sleep 1
tap "הוסף סרטונים"; tap "Show S01E01"; tap "Show S01E02"; shot 0-fill; tap "הוסף"; sleep 2; shot 1-folder
# The real file gets a new name, after Android's own question
tap "Show S01E02"; sleep 1; shot 2-options; tap "שנה את שם הקובץ"; sleep 2
adb shell input text Show.Two; sleep 1; shot 2-rename; tap "שמור"; tap "Allow"; sleep 3
adb shell ls /sdcard/Movies | tee smoke/files.txt
grep -q "Show.Two.mp4" smoke/files.txt
if grep -q "S01E02" smoke/files.txt; then exit 1; fi
# The real file is deleted
tap "חזרה לספרייה"; sleep 1; shot 2-library; tap "כל הסרטונים"; tap "Extra"; tap "מחק מהטלפון"; sleep 2; shot 2-delete; tap "Allow"; sleep 3
if adb shell ls /sdcard/Movies | grep Extra; then exit 1; fi
tap "סרטים ופרקים"; tap "Series"
tap "Show S01E01"
tap "הקרן לטלוויזיה"
has "PULL movie [0-9]"; has "^PLAY"; sleep 3
# The screen moves all the time now, which the tap helper cannot follow, so the notification's own actions are sent
act() { adb shell am startservice -n $P/.CastService -a "$1"; }
act forward; has "SEEK 00:00:3"
# Android passes the volume keys only while the app is open: a locked phone wants a registered media route for that
adb shell input keyevent KEYCODE_VOLUME_UP; has "^VOLUME"
sleep 2; shot 3-remote
adb shell input keyevent KEYCODE_SLEEP; sleep 2
adb shell input keyevent KEYCODE_WAKEUP; sleep 3; shot 4-lock
act toggle; has "^PAUSE"; sleep 2; shot 5-paused
act toggle; sleep 2
[ "$(grep -c "^PLAY" smoke/tv.txt)" = 2 ]
adb shell wm dismiss-keyguard; sleep 1
# Left alone, the first file of the folder ends and the second, under its new name, starts
has "LOAD Show.Two" 100
sleep 5; shot 6-next
adb logcat -d > smoke/log.txt
if grep -q "FATAL EXCEPTION" smoke/log.txt; then exit 1; fi
adb shell pidof $P
