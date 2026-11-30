# Shared by the match owner and by recovery on the next Prime connection.
# The lock protects process holds and recovery records from earlier releases.
freeze_store=/data/local/tmp/peerlink-match-freeze-v1

lock_freeze_store() {
  umask 077
  mkdir -p "$freeze_store" || return 1
  [ ! -L "$freeze_store" ] && [ -O "$freeze_store" ] || return 1
  exec 9>"$freeze_store/lock" || return 1
  # mksh closes nonstandard descriptors on exec. FD 0 duplicates the same open file.
  flock -n 0 <&9
}

# Some stock Android builds expose the boot counter to shell but hide the UUID.
# Read the same identifier type that was saved when recovering an older hold.
freeze_boot_id() {
  local value
  case "${1:-}" in
    count-*) ;;
    *)
      if IFS= read -r value 2>/dev/null < /proc/sys/kernel/random/boot_id && [ -n "$value" ]; then
        printf '%s\n' "$value"; return 0
      fi
      [ -z "${1:-}" ] || return 1 ;;
  esac
  value=$(timeout 2 settings get global boot_count) || return 1
  case "$value" in ''|*[!0-9]*) return 1 ;; esac
  printf 'count-%s\n' "$value"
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
  case "$3" in default-state) expected=default ;; enable) expected=enabled ;; *) return 1 ;; esac
  result=$(timeout 4 pm "$3" --user "$1" "$2" 2>&1) &&
    [ "$result" = "Package $2 new state: $expected" ]
}

# Android shell can control its own standalone batch and idle-policy native
# jobs. Protect the match/Prime/Shizuku process trees and existing job stops.
hold_native_jobs() {
  local pid ticks state row paused=0 declined=0
  [ -n "$boot_id" ] && [ -s "$work/live" ] || return 0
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
  ' "$work/live" > "$work/native-jobs" || return 1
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
  if [ "$paused" != 0 ] || [ "$declined" != 0 ]; then
    echo "Native batch/idle stop requests: $paused, declined $declined"
  fi
}

restore_freeze_store() {
  local rec user pkg state action current failed=0 observed_user='' restored=0
  local boot_id boot_uuid='' boot_count='' saved_boot pid ticks row
  for rec in "$freeze_store"/pid.* "$freeze_store"/native.*; do
    [ -f "$rec" ] || continue
    read -r saved_boot pid ticks < "$rec" || { failed=1; continue; }
    case "$pid" in ''|0|1|*[!0-9]*) failed=1; continue ;; esac
    case "$saved_boot" in
      count-*) [ -n "$boot_count" ] || boot_count=$(freeze_boot_id "$saved_boot"); boot_id=$boot_count ;;
      *) [ -n "$boot_uuid" ] || boot_uuid=$(freeze_boot_id "$saved_boot"); boot_id=$boot_uuid ;;
    esac
    if [ -z "$boot_id" ]; then failed=1; continue; fi
    if [ "$saved_boot" = "$boot_id" ] && [ -d "/proc/$pid" ]; then
      if ! IFS= read -r row 2>/dev/null < "/proc/$pid/stat"; then failed=1; continue; fi
      set -- ${row##*) }
      if [ "${20:-}" = "$ticks" ]; then
        case "${rec##*/}" in
          native.*) kill -CONT "$pid" 2>/dev/null || { failed=1; continue; } ;;
          pid.*)
            timeout 2 am unfreeze "$pid" || { failed=1; continue; }
            echo "Match release requested for PID $pid" ;;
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

hold_background_compilation() {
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
