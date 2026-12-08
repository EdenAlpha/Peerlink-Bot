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
  local android_user=$1 dump=$2 seconds=${3:-12} target=${4:-packages}
  dumpsys -t "$seconds" package "$target" > "$dump" || return 1
  if grep -Eq "DUMP TIMEOUT|Permission Denial|TimeoutException" "$dump"; then return 1; fi
  awk -v user="$android_user:" -v target="$target" '
    /^Packages:$/ { section=1; next }
    /^[^[:space:]]/ { section=0 }
    section && $1 == "Package" && $2 ~ /^\[/ {
      pkg=$2; sub(/^\[/,"",pkg); sub(/\]$/,"",pkg); protected=0; privileged=0
    }
    section && ($1 ~ /^(pkgFlags|flags|privateFlags|privatePkgFlags)=/) &&
      /[[:space:]](PERSISTENT|REQUIRED_FOR_SYSTEM_USER)([[:space:]]|\])/ { protected=1 }
    section && ($1 ~ /^(privateFlags|privatePkgFlags)=/) &&
      /[[:space:]]PRIVILEGED([[:space:]]|\])/ { privileged=1 }
    section && pkg && $1 == "User" && $2 == user {
      state=""; installed=0; excluded=protected
      for (i=3;i<=NF;i++) {
        if ($i == "installed=true") installed=1
        if ($i ~ /^(hidden|suspended|instant|quarantined)=true$/) excluded=1
        if ($i ~ /^enabled=[0-4]$/) state=substr($i,9)
      }
      if ((pkg == target || (target == "packages" && (pkg == "com.peerlink.app" ||
           pkg == "com.peerlink.app.enginetest" || pkg == "com.peerlink.app.preview.enginetest"))) && installed) seen=1
      if (installed && state != "") print pkg, state, excluded, privileged
    }
    END { if (!seen) exit 1 }
  ' "$dump"
}

# A state read back by Android is required, including on vendor ROMs which
# print an error while returning shell status 0.
set_package_state() {
  local result expected
  case "$3" in
    default-state) expected=default ;;
    enable) expected=enabled ;;
    disable-user) expected=disabled-user ;;
    *) return 1 ;;
  esac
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

# Read just the package mode. A UID override prevents adopting a new app, but
# recovery can restore our package mode behind an override the user added later.
background_mode() {
  local report
  report=$(timeout 2 cmd appops get --user "$1" "$2" RUN_ANY_IN_BACKGROUND 2>&1) || return 1
  printf '%s\n' "$report" | awk -v restoring="${3:-0}" '
    /^Uid mode: RUN_ANY_IN_BACKGROUND:/ { uid = 1; next }
    /^RUN_ANY_IN_BACKGROUND: / { sub(/;.*/, "", $2); mode = $2; found++; next }
    /^No operations\.$/ { missing = 1; next }
    /^Default mode: allow$/ { next }
    NF { invalid = 1 }
    END {
      if (invalid || found > 1 || (uid && !restoring)) exit 1
      if (found && mode ~ /^(allow|ignore|deny|default|foreground|errored)$/) print mode
      else if (!found && (missing || uid)) print "default"
      else exit 1
    }
  '
}

set_background_mode() {
  timeout 2 cmd appops set --user "$1" "$2" RUN_ANY_IN_BACKGROUND "$3" >/dev/null 2>&1 &&
    [ "$(background_mode "$1" "$2" "$4")" = "$3" ]
}

# Package changes can make Android reload resources and restart clients. Limit
# the pre-match pass and stop issuing them as soon as gameplay starts.
package_hold_open() {
  local up rest
  active && read -r up rest < /proc/uptime && [ "${up%.*}" -lt "$1" ] || return 1
  [ ! -e "$work/playing" ] || return 1
  if [ "$2" = google ]; then [ -f "$work/pre-kickoff" ]; else [ ! -e "$work/pre-kickoff" ]; fi
}

# Focus first on running packages with a larger resident footprint. Changing
# dormant packages and resource overlays cannot free a running process.
hold_optional_system_work() {
  local user uid pkg kind rss modes state launcher selected voice mode clients up rest cutoff
  local game_uid='' game_pid game_ticks dependency
  local phase=${1:-setup} keep_google=0
  local disabled=0 limited=0 declined=0 checked=0 interrupted=0 eligible=0
  if [ -f "$work/kickoff-controls" ]; then keep_google=1; fi
  read -r up rest < /proc/uptime || return 1
  cutoff=$((${up%.*} + 10))
  user=$(timeout 2 am get-current-user) || return 1
  case "$user" in ''|*[!0-9]*) return 1 ;; esac
  awk -v phase="$phase" -v keep_google="$keep_google" '
    FILENAME == ARGV[1] {
      if ($1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/) rss[$1] += $5
      next
    }
    phase == "google" { if ($3 == "google") print $0, rss[$1]+0; next }
    $1 in rss && ($3 ~ /^(app|system)$/ || ($3 == "google" && !keep_google)) { print $0, rss[$1] }
  ' "$work/live" "$work/plan" | sort -k4,4nr > "$work/system-candidates" || return 1
  [ -s "$work/system-candidates" ] || return 0
  eligible=$(awk 'END {print NR}' "$work/system-candidates") || return 1
  package_hold_open "$cutoff" "$phase" || { echo 'Match package hold window ended before Android state checks'; return 0; }
  selected=$(secure_voice_setting "$user" assistant) || return 1
  voice=$(secure_voice_setting "$user" voice_interaction_service) || return 1
  package_hold_open "$cutoff" "$phase" || { echo 'Match package hold window ended before Android state checks'; return 0; }
  if [ "$phase" = google ]; then
    modes=$(package_states "$user" "$freeze_store/dump" 3 com.google.android.gms) || return 1
  else
    modes=$(package_states "$user" "$freeze_store/dump" 3) || return 1
  fi
  # Most Android builds can list all launcher components in one query.
  # Fall back to a per-package check if the output is incomplete or unknown.
  if [ "$phase" != google ] && package_hold_open "$cutoff" "$phase" && timeout 2 cmd package query-activities --components --user "$user" \
      -a android.intent.action.MAIN -c android.intent.category.LAUNCHER > "$work/launchers.new" &&
      awk -F/ '
        /^[A-Za-z][A-Za-z0-9_.]*\/[^[:space:]]+$/ { print $1; count++; next }
        NF { invalid=1 }
        END { if (!count || invalid) exit 1 }
      ' "$work/launchers.new" > "$work/launchers"; then
    :
  else
    rm -f "$work/launchers"
  fi
  rm -f "$work/launchers.new"
  while read -r uid pkg kind rss; do
    if ! package_hold_open "$cutoff" "$phase"; then interrupted=1; break; fi
    checked=$((checked+1))
    case "$pkg" in ''|*[!A-Za-z0-9_.]*) continue ;; esac
    case "$pkg" in
      "${selected%%/*}"|"${voice%%/*}")
        printf 'Match package kept active: %s reason=voice_assistant\n' "$pkg"; continue ;;
    esac
    # Stock platform modules can carry roles that are absent from the package
    # queries above. Keep their existing Android-managed process behavior.
    case "$kind:$pkg" in
      system:android.*|system:com.android.*|system:com.google.android.*|system:com.google.mainline.*)
        printf 'Match package kept active: %s reason=platform_package\n' "$pkg"; continue ;;
    esac
    state=$(printf '%s\n' "$modes" | awk -v pkg="$pkg" '
      $1 == pkg && !$3 { print $2, $4; exit }
    ')
    set -- $state
    state=${1:-}
    case "$state" in
      0|1) ;;
      *) printf 'Match package kept active: %s reason=package_state_protected_or_unknown\n' "$pkg"; continue ;;
    esac
    if [ "${2:-0}" = 1 ] && [ "$kind" != google ]; then
      printf 'Match package kept active: %s reason=privileged\n' "$pkg"
      continue
    fi
    if [ -f "$work/launchers" ]; then
      launcher=$(grep -Fx "$pkg" "$work/launchers")
    else
      launcher=$(timeout 2 cmd package query-activities --components --user "$user" -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p "$pkg") || launcher=unknown
      [ "$launcher" != 'No activities found' ] || launcher=''
    fi
    if [ -n "$launcher" ]; then
      printf 'Match package kept active: %s reason=launcher_or_unknown\n' "$pkg"
      continue
    fi
    if ! package_hold_open "$cutoff" "$phase"; then interrupted=1; break; fi
    if [ "$phase" = google ]; then
      game_uid=$(timeout 2 pm list packages -U --user "$user" jp.konami.pesam | awk '
        $1 == "package:jp.konami.pesam" && $2 ~ /^uid:[0-9]+$/ { print substr($2,5); exit }
      ')
      game_pid=$(awk -v uid="$game_uid" '
        $1 == uid && $2 ~ /^[0-9]+$/ && $4 == "jp.konami.pesam" {print $2; exit}
      ' "$work/live")
      if [ -z "$game_pid" ] || ! start_ticks "$game_pid"; then
        echo 'Play services kept active: eFootball process could not be verified'
        continue
      fi
      game_ticks=$process_start
      dependency=0
      match_package_dependency "$game_pid" "$game_uid" "$pkg" || dependency=$?
      case "$dependency" in
        0) ;;
        1) echo 'Play services kept active: Android lists eFootball as a package dependent'; continue ;;
        *) echo 'Play services kept active: eFootball package dependencies could not be verified'; continue ;;
      esac
    fi
    if ! package_hold_open "$cutoff" "$phase"; then interrupted=1; break; fi
    clients=$(service_clients "$pkg" "$uid" "$game_uid")
    case "$clients" in
      background|game_service_connected) ;;
      *) printf 'Match package kept active: %s reason=services_%s\n' "$pkg" "$clients"; continue ;;
    esac
    if ! package_hold_open "$cutoff" "$phase"; then interrupted=1; break; fi
    if ! providers_idle "$pkg"; then
      printf 'Match package kept active: %s reason=provider_in_use_or_unknown\n' "$pkg"
      continue
    fi
    if ! package_hold_open "$cutoff" "$phase"; then interrupted=1; break; fi
    if [ "$phase" = google ]; then
      start_ticks "$game_pid" && [ "$process_start" = "$game_ticks" ] || break
      if [ "$clients" = game_service_connected ]; then
        echo 'Play services hold proceeding with an eFootball service binding'
      fi
    fi
    printf '%s %s %s\n' "$user" "$pkg" "$state" > "$freeze_store/new" &&
      mv -f "$freeze_store/new" "$freeze_store/pkg.$user.$pkg" || return 1
    if set_package_state "$user" "$pkg" disable-user; then
      if [ "$phase" = google ]; then held_game_pid=$game_pid; held_game_ticks=$game_ticks; fi
      disabled=$((disabled+1))
      printf 'Match optional system package disabled: %s\n' "$pkg"
      printf '%s %s\n' "$uid" "$pkg" >> "$work/held-packages"
      continue
    fi
    printf 'Package disable unconfirmed: %s\n' "$pkg"
    # Some vendor builds reject package disable. Apply the background policy
    # only to this same validated optional helper.
    mode=$(background_mode "$user" "$pkg") || { declined=$((declined+1)); continue; }
    case "$mode" in allow|default) ;; *) declined=$((declined+1)); continue ;; esac
    if ! package_hold_open "$cutoff" "$phase"; then interrupted=1; break; fi
    printf '%s %s %s %s\n' "$user" "$uid" "$pkg" "$mode" > "$freeze_store/new" &&
      mv -f "$freeze_store/new" "$freeze_store/background.$user.$pkg" || return 1
    if set_background_mode "$user" "$pkg" ignore 0; then
      limited=$((limited+1))
      printf 'Match background policy restricted: %s\n' "$pkg"
    else
      declined=$((declined+1))
    fi
  done < "$work/system-candidates"
  printf 'Match optional system software disabled=%s backgroundRestricted=%s unverified=%s checked=%s runningCandidates=%s windowEnded=%s\n' \
    "$disabled" "$limited" "$declined" "$checked" "$eligible" "$interrupted"
}

restore_background_work() {
  local rec user uid pkg prior current installed seen_user='' restored=0 failed=0
  for rec in "$freeze_store"/background.*; do
    [ -f "$rec" ] || break
    read -r user uid pkg prior < "$rec" || { failed=1; continue; }
    case "$user" in ''|*[!0-9]*) failed=1; continue ;; esac
    case "$uid" in ''|*[!0-9]*) failed=1; continue ;; esac
    case "$pkg" in ''|*[!A-Za-z0-9_.]*) failed=1; continue ;; esac
    case "$prior" in '') prior=allow ;; allow|default) ;; *) failed=1; continue ;; esac
    if [ "$seen_user" != "$user" ]; then
      installed=$(timeout 4 pm list packages -U --user "$user") || { failed=1; continue; }
      seen_user=$user
    fi
    if printf '%s\n' "$installed" | grep -Fxq "package:$pkg uid:$uid"; then
      current=$(background_mode "$user" "$pkg" 1) || { failed=1; continue; }
      if [ "$current" = ignore ]; then
        if ! set_background_mode "$user" "$pkg" "$prior" 1; then
          printf 'Background restriction restore pending for %s\n' "$pkg"
          failed=1; continue
        fi
        restored=$((restored+1))
      fi
    fi
    rm -f "$rec"
  done
  [ "$restored" = 0 ] || printf 'Match background restrictions restored=%s\n' "$restored"
  return "$failed"
}

secure_voice_setting() {
  timeout 2 settings --user "$1" get secure "$2"
}

# Clearing the voice-service component makes Android unbind the selected
# service. The assistant choice remains available for recovery.
hold_voice_binding() {
  local user=$1 service=$2 pkg=$3 selection observed
  case "$service" in *[!A-Za-z0-9_./\$]*|*/*/*) return 1 ;; esac
  case "$service" in "$pkg/"?*) ;; *) return 0 ;; esac
  awk -v pkg="$pkg" '
    $2 == pkg && $3 ~ /^(app|system|shared)$/ { found=1; exit }
    END { exit !found }
  ' "$work/plan" || return 0
  selection=$(secure_voice_setting "$user" assistant) || return 1
  observed=$(secure_voice_setting "$user" voice_interaction_service) || return 1
  [ "$observed" = "$service" ] && active || return 1
  printf '%s\n' "$user" "$service" "$selection" > "$freeze_store/new" &&
    mv -f "$freeze_store/new" "$freeze_store/voice" || return 1
  timeout 2 settings --user "$user" put secure voice_interaction_service '' || return 1
  observed=$(secure_voice_setting "$user" voice_interaction_service) && [ -z "$observed" ] || return 1
  printf 'Match voice-service binding cleared for %s\n' "$pkg"
}

restore_voice_binding() {
  local user service selection observed chosen rec="$freeze_store/voice"
  [ -f "$rec" ] || return 0
  {
    IFS= read -r user && IFS= read -r service && IFS= read -r selection
  } < "$rec" || return 1
  case "$user" in ''|*[!0-9]*) return 1 ;; esac
  case "$service" in ''|*[!A-Za-z0-9_./\$]*|*/*/*) return 1 ;; esac
  observed=$(secure_voice_setting "$user" voice_interaction_service) || return 1
  chosen=$(secure_voice_setting "$user" assistant) || return 1
  if [ -z "$observed" ] && [ "$chosen" = "$selection" ]; then
    timeout 2 settings --user "$user" put secure voice_interaction_service "$service" || return 1
    observed=$(secure_voice_setting "$user" voice_interaction_service) && [ "$observed" = "$service" ] || return 1
    echo 'Match voice-service binding restored'
  fi
  rm -f "$rec"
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
  restore_voice_binding || failed=1
  restore_background_work || failed=1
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
