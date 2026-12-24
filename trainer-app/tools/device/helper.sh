#!/system/bin/sh
# Does on the trainer what an app may not do itself: the Sleep button, Restart, Power off and Original App of Home Gym.
# And opens Home Gym when the trainer has started, if the maker's app is switched off.
# Optional. Without it these four buttons say that the helper does not answer, and everything else works.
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
  return 1
}

# $1 = the request, $2 = reboot or shutdown. The request holds the seconds since the start at which somebody tapped. It is gone
# from the disk before anything happens: one request is one restart at most.
power() {
  asked=; read -r asked rest < $F/$1
  [ -n "$asked" ] || return
  case "$asked" in *[!0-9]*|??????????*) asked=-1;; esac
  age=$(($(up) - asked))
  [ $asked -ge 0 -a $age -ge 0 -a $age -le 15 ] || { rm -f $F/$1; note "$2 refused: not from now"; return; }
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

echo $$ > $D/helper.pid
until [ "$(getprop sys.boot_completed)" = 1 ]; do sleep 2; done
rm -f $F/sleep-request $F/use-old-app $F/restart-request $F/power-off-request     # from before this start
note START
if enabled $OWN && ! enabled $MAKER && ! running $OWN; then monkey -p $OWN -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; note "opened Home Gym"; fi
while [ -f "$ME" ]; do
  read -r p < $D/helper.pid; [ "$p" = $$ ] || break    # a newer one has taken over
  if [ -e $F/sleep-request ] && rm $F/sleep-request 2>/dev/null; then input keyevent 223; note sleep; fi     # never wakes
  if [ -e $F/use-old-app ] && rm $F/use-old-app 2>/dev/null; then original; fi
  [ -e $F/restart-request ] && power restart-request reboot
  [ -e $F/power-off-request ] && power power-off-request shutdown
  usleep 400000
done
note END
