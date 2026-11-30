# Shared by the match owner and by recovery on the next Prime connection.
# Package-manager states persist across process restarts. Only the owner of
# the lock may change them or consume the write-ahead restore records.
freeze_store=/data/local/tmp/peerlink-match-freeze-v1

lock_freeze_store() {
  umask 077
  mkdir -p "$freeze_store" || return 1
  [ ! -L "$freeze_store" ] && [ -O "$freeze_store" ] || return 1
  exec 9>"$freeze_store/lock" || return 1
  # mksh closes nonstandard descriptors on exec. FD 0 duplicates the same open file.
  flock -n 0 <&9
}

# Read all package states in one pass. Ignore historical settings from system
# app updates; a disabled-by-default or previously disabled app must stay so.
package_states() {
  local android_user=$1 dump=$2
  dumpsys -t 12 package packages > "$dump" || return 1
  if grep -Eq "DUMP TIMEOUT|Permission Denial|TimeoutException" "$dump"; then return 1; fi
  awk -v user="$android_user:" '
    /^Packages:$/ { section=1; next }
    /^[^[:space:]]/ { section=0 }
    section && $1 == "Package" && $2 ~ /^\[/ {
      pkg=$2; sub(/^\[/,"",pkg); sub(/\]$/,"",pkg); protected=0
    }
    section && ($1 ~ /^(pkgFlags|flags|privateFlags)=/) &&
      /[[:space:]](PERSISTENT|REQUIRED_FOR_SYSTEM_USER)([[:space:]]|\])/ { protected=1 }
    section && pkg && $1 == "User" && $2 == user {
      state=""; installed=0; excluded=protected
      for (i=3;i<=NF;i++) {
        if ($i == "installed=true") installed=1
        if ($i ~ /^(hidden|suspended|instant|quarantined)=true$/) excluded=1
        if ($i ~ /^enabled=[0-4]$/) state=substr($i,9)
      }
      if (pkg == "com.peerlink.app" && installed) seen=1
      if (installed && state != "") print pkg, state, excluded
    }
    END { if (!seen) exit 1 }
  ' "$dump"
}

# A state read back by Android is required, including on vendor ROMs which
# print an error while returning shell status 0.
set_package_state() {
  local result expected
  case "$3" in disable-user) expected=disabled-user ;; default-state) expected=default ;; enable) expected=enabled ;; *) return 1 ;; esac
  result=$(timeout 4 pm "$3" --user "$1" "$2" 2>&1) &&
    [ "$result" = "Package $2 new state: $expected" ]
}

# Android shell can control its own standalone batch and idle-policy native
# jobs. Protect the match/Prime/Shizuku process trees and existing job stops.
hold_native_jobs() {
  local pid ticks state row paused=0 declined=0
  [ -n "$boot_id" ] || return 0
  ps -A -n -o UID,PID,PPID,NAME > "$work/native-ps" || return 1
  awk -v self="$$" '
    $1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/ {
      uid[$2]=$1; parent[$2]=$3
      if ($4 ~ /^(com[.]peerlink[.]|peerlink|jp[.]konami[.]pesam|shizuku|moe[.]shizuku)/) keep[$2]=1
      if ($4 ~ /^(sh|mksh|adbd|app_process(32|64)?)$/) shell[$2]=1
    }
    END {
      keep[self]=1
      for (p=self; p>1 && p in parent; p=parent[p]) ancestor[p]=1
      for (p in uid) {
        if (uid[p]!=2000 || p in shell || p in ancestor) continue
        q=p
        while (q>1 && q in parent && !(q in keep)) q=parent[q]
        if (!(q in keep)) print p
      }
    }
  ' "$work/native-ps" > "$work/native-jobs" || return 1
  while read -r pid; do
    active || break
    IFS= read -r row 2>/dev/null < "/proc/$pid/stat" || continue
    set -- ${row##*) }
    case "${1:-}" in T|t|Z|X) continue ;; esac
    case "${39:-}" in 3|5) ;; *) continue ;; esac
    ticks=${20:-}
    case "$ticks" in ''|*[!0-9]*) continue ;; esac
    printf '%s %s %s\n' "$boot_id" "$pid" "$ticks" > "$freeze_store/native.$pid" || return 1
    if start_ticks "$pid" && [ "$process_start" = "$ticks" ] && kill -STOP "$pid" 2>/dev/null; then
      paused=$((paused+1))
    else
      rm -f "$freeze_store/native.$pid"; declined=$((declined+1))
    fi
  done < "$work/native-jobs"
  echo "Native batch/idle stop requests: $paused, declined $declined"
}

restore_freeze_store() {
  local rec user pkg state action current failed=0 observed_user='' restored=0
  local boot_id='' saved_boot pid ticks row
  IFS= read -r boot_id 2>/dev/null < /proc/sys/kernel/random/boot_id || :
  for rec in "$freeze_store"/pid.* "$freeze_store"/native.*; do
    [ -f "$rec" ] || continue
    read -r saved_boot pid ticks < "$rec" || { failed=1; continue; }
    case "$pid" in ''|0|1|*[!0-9]*) failed=1; continue ;; esac
    if [ -z "$boot_id" ]; then failed=1; continue; fi
    if [ "$saved_boot" = "$boot_id" ] && [ -d "/proc/$pid" ]; then
      if ! IFS= read -r row 2>/dev/null < "/proc/$pid/stat"; then failed=1; continue; fi
      set -- ${row##*) }
      if [ "${20:-}" = "$ticks" ]; then
        case "${rec##*/}" in
          native.*) kill -CONT "$pid" 2>/dev/null || { failed=1; continue; } ;;
          pid.*) timeout 2 am unfreeze "$pid" || { failed=1; continue; } ;;
        esac
      fi
    fi
    rm -f "$rec"
  done
  for rec in "$freeze_store"/pkg.*; do
    [ -f "$rec" ] || break
    read -r user pkg state < "$rec" || { failed=1; continue; }
    case "$user" in ''|*[!0-9]*) failed=1; continue ;; esac
    case "$pkg" in ''|*[!A-Za-z0-9_.]*) failed=1; continue ;; esac
    case "$state" in 0) action=default-state ;; 1) action=enable ;; *) failed=1; continue ;; esac
    if [ "$observed_user" != "$user" ]; then
      package_states "$user" "$freeze_store/dump" > "$freeze_store/current" || return 1
      observed_user=$user
    fi
    current=$(awk -v pkg="$pkg" '$1==pkg {print $2;exit}' "$freeze_store/current")
    # Uninstalled or already changed by the user. Keep their current choice.
    if [ -z "$current" ]; then
      local installed
      installed=$(pm list packages --user "$user" "$pkg") || { failed=1; continue; }
      if printf '%s\n' "$installed" | grep -Fxq "package:$pkg"; then
        echo "Pending Android state read: $pkg"; failed=1; continue
      fi
    fi
    if [ "$current" != 3 ]; then rm -f "$rec"; continue; fi
    if set_package_state "$user" "$pkg" "$action"; then
      rm -f "$rec"; restored=$((restored+1))
    else
      echo "Package restore pending: $pkg"; failed=1
    fi
  done
  if [ -f "$freeze_store/art" ]; then
    if pm bg-dexopt-job --enable >/dev/null 2>&1 &&
       cmd jobscheduler get-job-state -u 0 android 27873780 >/dev/null 2>&1; then
      rm -f "$freeze_store/art"; echo 'Android background compilation restored'
    else
      echo 'Android background compilation restore pending'; failed=1
    fi
  fi
  rm -f "$freeze_store/dump" "$freeze_store/current" "$freeze_store/new"
  [ "$restored" = 0 ] || echo "Package states restored: $restored"
  return "$failed"
}

independent_shared_package() {
  local pkg=$1 uid=$2 details providers
  details=$(dumpsys -t 3 activity processes "$pkg") || return 1
  printf '%s\n' "$details" | awk -v pkg="$pkg" -v uid="$uid" '
    $1=="*APP*" || $1=="*PERS*" {
      privateProc=($1=="*APP*" && $2=="UID" && $3==uid && index($0, ":" pkg)>0)
    }
    $1 ~ /^packageList=/ {
      if (!privateProc || $1!="packageList={" pkg "}") bad=1
      seen=1; privateProc=0
    }
    /DUMP TIMEOUT|Permission Denial/ {bad=1}
    END {exit !(seen && !bad)}
  ' || return 1
  [ "$(service_clients "$pkg")" = background ] || return 1
  providers=$(dumpsys -t 2 activity providers "$pkg") || return 1
  case "$providers" in
    *"DUMP TIMEOUT"*|*"Permission Denial"*|*"->"*|*"externals:"*|*"externals="*) return 1 ;;
    *"ACTIVITY MANAGER CONTENT PROVIDERS"*) return 0 ;;
    *) return 1 ;;
  esac
}

hold_packages() {
  local user pkg state uid scope skipped=0 held=0
  user=$(am get-current-user) || return 1
  case "$user" in ''|*[!0-9]*) return 1 ;; esac
  room_packages freeze-plan "$user" > "$work/packages" || return 1
  pm list packages -e --user "$user" > "$work/enabled" || return 1
  package_states "$user" "$freeze_store/dump" > "$work/states" || return 1
  rm -f "$freeze_store/dump"
  awk 'FILENAME==ARGV[1] {wanted[$1]=$2;scope[$1]=$3;next}
       FILENAME==ARGV[2] && /^package:/ {enabled[substr($1,9)]=1;next}
       FILENAME==ARGV[3] && ($1 in wanted) && ($1 in enabled) && $3==0 && ($2==0 || $2==1) {print $1,$2,wanted[$1],scope[$1]}' \
    "$work/packages" "$work/enabled" "$work/states" > "$work/eligible" || return 1
  : > "$work/held-uids" || return 1
  while read -r pkg state uid scope; do
    active || break
    case "$pkg" in ''|*[!A-Za-z0-9_.]*) continue ;; esac
    if [ "$scope" = shared ] && ! independent_shared_package "$pkg" "$uid"; then continue; fi
    printf '%s %s %s\n' "$user" "$pkg" "$state" > "$freeze_store/new" &&
      mv "$freeze_store/new" "$freeze_store/pkg.$user.$pkg" || return 1
    if set_package_state "$user" "$pkg" disable-user; then
      if [ "$scope" != shared ]; then printf '%s %s\n' "$uid" "$pkg" >> "$work/held-uids"; fi
      held=$((held+1)); echo "Package frozen: $pkg"
    else
      # A timeout can happen after PackageManager applied the change.
      skipped=$((skipped+1)); echo "Package freeze unconfirmed: $pkg"
    fi
  done < "$work/eligible"
  echo "Package freeze pass: Android confirmed $held, unconfirmed $skipped"
  # A native child can have a different executable name from its Android app.
  # These UIDs have exactly one package owner. Ask Android to stop that
  # package's whole process group if any of its processes survived disable.
  if active && [ -s "$work/held-uids" ] &&
     ps -A -n -o UID,PID,NAME > "$work/live"; then
    awk 'FILENAME==ARGV[1] {held[$1]=$2;next} $1 in held && !seen[$1]++ {print held[$1]}' \
      "$work/held-uids" "$work/live" > "$work/groups"
    while read -r pkg; do
      active || break
      if timeout 4 am stop-app --user "$user" "$pkg"; then
        echo "Requested process-group stop for $pkg"
      fi
    done < "$work/groups"
    if [ -s "$work/groups" ] && ps -A -n -o UID,PID,NAME > "$work/live"; then
      awk 'FILENAME==ARGV[1] {held[$1]=$2;next} $1 in held {print "Still running at pre-match check:",held[$1],$2,$3}' \
        "$work/held-uids" "$work/live"
    fi
  fi
  # ART owns native compilation workers. Deschedule only a job which Android
  # already had scheduled; restore it only when this match owns its record.
  if active && cmd jobscheduler get-job-state -u 0 android 27873780 >/dev/null 2>&1; then
    : > "$freeze_store/art" || return 1
    if pm bg-dexopt-job --disable >/dev/null 2>&1; then
      echo 'Android background compilation hold requested'
    fi
  fi
}

recover_match_freeze() {
  [ -d "$freeze_store" ] || return 0
  if ! lock_freeze_store; then echo 'Match freeze store busy'; return 0; fi
  restore_freeze_store
}
