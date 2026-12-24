#!/system/bin/sh
# Starts the music service when the trainer starts, if it is enabled. Belongs in /data/adb/service.d (Magisk).
[ "$(id -u)" = "0" ] || exit 0
[ -f /data/adb/homegym-airplay/enabled ] || exit 0
# setsid: started by hand, it would otherwise hold on to the shell it was started from
/data/adb/magisk/busybox setsid /system/bin/sh /data/adb/homegym-airplay/run.sh >>/data/adb/homegym-airplay/run.log 2>&1 </dev/null &
