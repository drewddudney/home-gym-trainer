#!/system/bin/sh
# Does on the trainer what an app may not do itself: the Sleep button, Restart, Power off, Original App and Install of Home Gym.
# And opens Home Gym when the trainer has started, if the maker's app is switched off.
# Optional. Without it these five buttons say that the helper does not answer, and everything else works.
# Needs root. To start it with the trainer:
#   mkdir -p /data/adb/homegym, put this file there, and put a file 00-homegym.sh into /data/adb/service.d with the line
#   /system/bin/setsid /system/bin/sh /data/adb/homegym/helper.sh </dev/null >/dev/null 2>&1 &
# To end it, delete the file.
# The app takes the weight off, proves it, and leaves a request in its own folder, where nobody else can write. This looks for
# itself whether the weight is off, and only then acts. The app takes a request back when weight comes on, so only a request
# that could be removed here still counts.
PATH=/sbin:/system/sbin:/system/bin:/system/xbin; export PATH; umask 077
ME=$0; D=${ME%/*}; OWN=app.homegym; MAKER=com.tonal.apps.machineclient2.beta; F=/data/data/$OWN/files
note() { echo "$(date '+%F %T') $*" >> $D/helper.log; }
refuse() { [ "$said" = "$1 $2" ] || note "$1 refused: $2"; said="$1 $2"; }      # it looks again until the app gives up
up() { read -r t rest < /proc/uptime; echo "${t%%.*}"; }
running() { ps | grep -q " $1\$"; }
enabled() { pm list packages -e $1 2>/dev/null | grep -qx "package:$1"; }

# Home Gym's reader looks at the trainer for a second, in a process of its own. 0 = the weight is proven off.
off() {
  id=$(cat /proc/sys/kernel/random/uuid); n=0
  am startservice -n $OWN/app.homegym.WeightProof --es ask $id >/dev/null 2>&1
  while [ $n -lt 40 ]; do
    line=$(cat $F/weight-proof 2>/dev/null)
    case "$line" in "ask=$id "*" verdict=OFF") return 0;; "ask=$id "*) return 1;; esac
    n=$((n + 1)); sleep 0.2
  done
  line=; return 1
}

# $1 = the request, $2 = what it asks for, $3 = how many seconds it counts. It holds the seconds since the start at which somebody tapped.
fresh() {
  asked=; read -r asked rest < $F/$1
  [ -n "$asked" ] || return 1
  case "$asked" in *[!0-9]*|??????????*) asked=-1;; esac
  age=$(($(up) - asked))
  [ $asked -ge 0 -a $age -ge 0 -a $age -le $3 ] && return 0
  rm -f $F/$1; note "$2 refused: not from now"; return 1
}

# $1 = the request, $2 = reboot or shutdown. The request is gone from the disk before anything happens: one request is one restart at most.
power() {
  fresh $1 $2 15 || return
  off || { refuse $2 "the weight is not proven off"; return; }
  rm $F/$1 2>/dev/null && [ ! -e $F/$1 ] || { refuse $2 "taken back"; return; }
  note "$2, asked $age s ago"; sync
  svc power $2 >/dev/null 2>&1 &                       # Android ends the apps in order. That takes up to a minute
  sleep 90
  note "$2: Android did not do it"
}

original() {
  off || { note "original app refused: the weight is not proven off"; return; }
  n=0; until enabled $MAKER; do
    pm enable $MAKER >/dev/null 2>&1; n=$((n + 1)); [ $n -gt 20 ] && { note "the original app cannot be switched on"; return; }; sleep 1
  done
  am force-stop $OWN; pm disable-user $OWN >/dev/null 2>&1      # two apps must never hold the motor
  monkey -p $MAKER -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
  n=0; until running $MAKER; do
    n=$((n + 1)); [ $n -gt 20 ] && { pm enable $OWN >/dev/null 2>&1; note "the original app does not start"; return; }; sleep 1
  done
  note "the original app has the trainer. Back: tools/commission.py forth"
}

# ---- a new version. The app has fetched files/update.apk from the home server and checked it; Android takes it only with the signature of
# the app that runs. The new one has to open, stay open, and its reader has to say its number. If not, the one from before comes back,
# and with it what the app had stored. $W/step says how far it got, because the plug may be pulled at any moment.
# For the page of the app: the request becomes files/update-failed with one word in it, and goes when the new one has answered.
W=$D/update; A=/data/data/$OWN; KEEP="databases shared_prefs"; PUT=/data/local/tmp/homegym-update.apk
pid() { set -- $(ps | grep " $1\$"); echo "$2"; }
version() { [ -z "$(pm path $OWN)" ] || { set -- $(dumpsys package $OWN | grep versionCode=); echo "${1#*=}"; }; }     # nothing = not installed
open() { monkey -p $OWN -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; }
tell() { [ ! -e $F/update-failed ] || echo "$1" > $F/update-failed; note "update: $1"; }
step() { echo "$was $1 $lived" > $W/step.new; mv $W/step.new $W/step; sync; }
kb() { echo $(($(stat -c %s "$1") / 1024 + 1)); }        # whole numbers end at 2147483647 here

# $1 = the file, $2 = -d for an older one. Android reads it as another user. `why` is the word for the page
put() {
  why=space; rm -f $PUT
  cp $1 $PUT && cmp -s $1 $PUT && chmod 644 $PUT || { rm -f $PUT; return 1; }
  out=$(pm install -r $2 $PUT 2>&1); rm -f $PUT; sync   # Android itself leaves the new file in memory for half a minute
  case "$out" in
    *Success*) return 0;;
    *STORAGE*|*"o space"*) why=space;; *INCOMPATIBLE*|*INCONSISTENT*) why=key;; *PARSE*|*INVALID*) why=damaged;; *DOWNGRADE*) why=older;; *) why=refused;;
  esac
  note "Android says: "$out; return 1
}

# What the proof says of the app itself: alive, when its screen and its motor thread both moved.
alive() { case "$line " in *" app=ok "*) echo alive;; *) echo quiet;; esac; }

# 0 = the app that is installed now opens, stays for ten seconds without an error, answers, and is as alive as the one before was.
# The weight may be on by then: somebody lifts with it.
answers() {
  want=$(version); end=$(($(up) + 90)); last=; same=0; opened=1; open
  while [ $(up) -lt $end ]; do
    dumpsys window windows | grep -q "Application [EN].*: $OWN" && return 1      # "has stopped" or "isn't responding" on the screen
    p=$(pid $OWN)
    if [ -z "$p" ]; then
      [ $opened -lt 4 ] || return 1                      # it ends again and again
      open; opened=$((opened + 1)); same=0
    elif [ "$p" = "$last" ]; then same=$((same + 1)); else same=0; fi
    last=$p
    if [ $same -ge 10 ]; then
      off; word=${line##* }
      case "$line " in *" code=$want "*) [ "$word" = verdict=OFF -o "$word" = verdict=ON ] && [ "$lived" != alive -o "$(alive)" = alive ] && return 0;; esac
    fi
    sleep 1
  done
  return 1
}

update() {
  fresh install-request update 60 || return
  if [ "$ready" != "$asked" ]; then                      # what takes time comes before the look at the weight
    ready=$asked; why=; rm -rf $W; mkdir -p $W; was=$(version); old=$(pm path $OWN); old=${old#package:}
    if [ ! -s $F/update.apk -o ! -s "$old" -o -z "$was" ]; then why=damaged
    elif [ $(($(stat -f -c %a /data) * ($(stat -f -c %S /data) / 1024))) -lt $((5 * $(kb $F/update.apk) + 2 * $(du -s $A/databases | cut -f1) + 102400)) ]; then why=space
    else cp $F/update.apk $W/new.apk && cp "$old" $W/old.apk && cmp -s "$old" $W/old.apk || why=space; fi
  fi
  [ ! -e $F/workout-open ] || { refuse update "a workout is open"; return; }
  off || { refuse update "the weight is not proven off"; return; }
  lived=$(alive)
  case "$line " in *" permit=watch "*|*" permit=neutral "*|*" permit=trial "*) why=stage;; esac      # tools/commission.py knows this file only
  [ ! -e $A/before ] || why=computer                     # tools/commission.py is at work. It looks for $W in the same way
  mv $F/install-request $F/update-failed 2>/dev/null || { refuse update "taken back"; return; }
  ready=; [ -z "$why" ] || { tell $why; rm -rf $W; return; }
  tell working; step copy; am force-stop $OWN; why=space   # stopped, it writes nothing more, and does not come back by itself
  if copy; then step install; if put $W/new.apk; then finish; return; fi; fi
  tell $why; rm -rf $W; open
}
copy() { for d in $KEEP; do [ ! -d $A/$d ] || cp -R $A/$d $W/$d || return 1; done; }

# Waits as long as the reader sees weight on. Without a word from it the version there is broken, and nobody lifts with it.
unloaded() { until off || [ "${line##* }" != verdict=ON ]; do sleep 2; done; }

finish() {
  if answers; then mv $W/old.apk $D/before.apk; rm -rf $W $F/update-failed; sync; note "update: $was -> $want"; else goback silent; fi
}

# $1 = the word for the page
goback() {
  step back; unloaded; am force-stop $OWN
  put $W/old.apk -d || { tell stuck; return; }           # tried again after the next start
  appops set $OWN WRITE_SETTINGS allow; pm grant $OWN android.permission.ACCESS_COARSE_LOCATION      # as commission.py does
  for f in $A/databases/*-wal $A/databases/*-shm $A/databases/*-journal $A/shared_prefs/*.bak; do [ -e $W/${f#$A/} ] || rm -f $f; done
  for f in $W/databases/* $W/shared_prefs/*; do
    [ -f $f ] || continue
    to=$A/${f#$W/}; cmp -s $f $to || cat $f > $to; chown $(stat -c %u:%g $F) $to; chmod 660 $to; restorecon $to
  done
  tell $1; sync; rm -rf $W; sync; open
}

# The trainer was restarted in the middle of it. Without a version Android has thrown the app out, because the plug was pulled before the new file was
# on the disk. What it stored is still there, and so is its number, so that the old file fits again.
settle() {
  was=; phase=; lived=; read -r was phase lived < $W/step
  now=$(version); enabled $MAKER && return               # the maker's app has the trainer. Later
  [ -z "$now" ] || enabled $OWN || return
  case "$phase" in
    copy|install)
      if [ -z "$now" ]; then goback restarted
      elif [ "$now" = "$was" ]; then tell restarted; rm -rf $W
      else finish; fi;;
    back) goback silent;;
    *) rm -rf $W;;
  esac
}

p=; [ ! -e $D/helper.pid ] || read -r p < $D/helper.pid; echo $$ > $D/helper.pid
while [ "$p" ] && [ "$p" != $$ ] && grep -q helper.sh /proc/$p/cmdline 2>/dev/null; do sleep 1; done     # an older one ends what it has begun
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done
rm -f $F/sleep-request $F/use-old-app $F/restart-request $F/power-off-request $F/install-request     # from before this start
note START
[ ! -d $W ] || { rm -f $PUT; settle; }
if enabled $OWN && ! enabled $MAKER && ! running $OWN; then open; note "opened Home Gym"; fi
while [ -f "$ME" ]; do
  read -r p < $D/helper.pid; [ "$p" = $$ ] || break    # a newer one has taken over
  if [ -e $F/sleep-request ] && rm $F/sleep-request 2>/dev/null; then input keyevent 223; note sleep; fi     # never wakes
  if [ -e $F/use-old-app ] && rm $F/use-old-app 2>/dev/null; then original; fi
  [ -e $F/restart-request ] && power restart-request reboot
  [ -e $F/power-off-request ] && power power-off-request shutdown
  if [ -e $F/install-request ]; then update; elif [ "$ready" ]; then ready=; rm -rf $W; fi      # the app has taken it back
  usleep 400000
done
note END
