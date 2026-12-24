#!/system/bin/sh
# Keeps homegym_airplay_service.py running while the file "enabled" exists.
D=/data/adb/homegym-airplay
echo -500 > /proc/$$/oom_score_adj 2>/dev/null   # Android ends other programs first when memory is short
while [ -f $D/enabled ]; do
  . $D/homegym-airplay.env
  P=$HOMEGYM_PYTHON
  PYTHONHOME=$P/usr PYTHONDONTWRITEBYTECODE=1 MALLOC_ARENA_MAX=2 \
    $P/lib/ld-linux-aarch64.so.1 --library-path $P/lib $P/usr/bin/python3.11 -B \
    $D/homegym_airplay_service.py --relay "$HOMEGYM_RELAY" --name "$HOMEGYM_SPEAKER_NAME"
  code=$?
  echo "$(date '+%F %T') service exited $code"
  [ $code = 2 ] && break                         # a setting is missing: trying again would not help
  sleep 3
done
