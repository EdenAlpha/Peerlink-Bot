# One pre-match pass. During play the worker only waits for its owner to release the hold.
[ ! -f "${0%/*}/selection.sh" ] || . "${0%/*}/selection.sh" || exit 1
[ ! -f "${0%/*}/package-freeze.sh" ] || . "${0%/*}/package-freeze.sh" || exit 1
mode=$1
lease_id=$2
engine_pid=$3
case "$lease_id" in ''|*[!0-9a-f-]*) exit 2 ;; esac
[ "$#" = 3 ] && [ "${#lease_id}" = 26 ] || exit 2
case "$engine_pid" in ''|0|1|*[!0-9]*) exit 2 ;; esac
work=/data/local/tmp/peerlink-room-quiet-$lease_id
umask 077

start_ticks() {
  local row
  IFS= read -r row 2>/dev/null < "/proc/$1/stat" || return 1
  # The comm field can contain spaces. Field 22 is the twentieth field after it.
  set -- ${row##*) }
  case "${20:-}" in ''|*[!0-9]*) return 1 ;; esac
  process_start=${20}
}

renew() {
  local up rest
  read -r up rest < /proc/uptime || return 1
  up=${up%.*}
  printf '%s\n' "$((up + 30))" > "$work/until.new" &&
    mv -f "$work/until.new" "$work/until"
}

active() {
  local until up rest
  [ ! -e "$work/stop" ] || return 1
  IFS= read -r until 2>/dev/null < "$work/until" || return 1
  read -r up rest < /proc/uptime || return 1
  [ "${up%.*}" -lt "$until" ] && start_ticks "$engine_pid" && [ "$process_start" = "$engine_start" ]
}

worker_alive() {
  local pid ticks
  IFS=' ' read -r pid ticks 2>/dev/null < "$work/worker" || return 1
  case "$pid" in ''|0|1|*[!0-9]*) return 1 ;; esac
  [ ! -e "$work/done" ] && start_ticks "$pid" && [ "$process_start" = "$ticks" ]
}

remove_files() {
  rm -f "$work/plan" "$work/until" "$work/until.new" "$work/stop" "$work/done" \
    "$work/ledger" "$work/report" "$work/candidates" "$work/confirmed" "$work/lru" \
    "$work/worker" "$work/engine-start" "$work/hold.sh"
  rm -f "$work/packages" "$work/enabled" "$work/states" "$work/eligible" "$work/staged" "$work/selection.sh" "$work/package-freeze.sh" "$work/prepared"
  rm -f "$work/held-uids" "$work/live" "$work/groups" "$work/native-ps" "$work/native-jobs"
  rmdir "$work"
}

wait_for_next_sweep() {
  local second
  for second in 1 2 3; do
    active || return 1
    sleep 1
  done
}

service_clients() {
  local services
  services=$(dumpsys -t 2 activity services "$1" 2>&1) || {
    echo unavailable
    return
  }
  case "$services" in
    *"DUMP TIMEOUT"*|*"Permission Denial"*) echo unavailable ;;
    *"jp.konami.pesam"*|*"com.peerlink.app"*) echo match_connected ;;
    *"ConnectionRecord{"*) echo bound ;;
    *"ACTIVITY MANAGER SERVICES"*) echo background ;;
    *) echo unavailable ;;
  esac
}

managed_processes() {
  # ActivityManager already maintains this list. It omits kernel threads and
  # native daemons, and gives each app PID its own current process state.
  if nice -n 10 dumpsys -t 2 activity lru > "$work/lru" 2>/dev/null &&
     awk -v engine="$engine_pid" '
      /^[[:space:]]*#[[:space:]]*[0-9]+:/ {
        for (i = 3; i <= NF; i++) {
          # A plain field split works with the awk parser on Android.
          if (split($i, pair, "/") != 2 || pair[1] !~ /^[0-9]+:.+$/ ||
              pair[2] !~ /^(u[0-9]+a[0-9]+|[0-9]+)$/) continue
          pid = pair[1]; sub(/:.*/, "", pid)
          name = substr(pair[1], length(pid) + 2)
          user = pair[2]
          if (user ~ /^u/) {
            split(substr(user, 2), parts, "a")
            uid = parts[1] * 100000 + 10000 + parts[2]
          } else uid = user
          rows[++n] = uid " " pid " " name " " $(i-2)
          if (pid == engine && name == "com.peerlink.app:botengine") seen = 1
          break
        }
      }
      END { if (!seen) exit 1; for (i=1; i<=n; i++) print rows[i] }
    ' "$work/lru"; then return 0; fi
  nice -n 10 ps -A -n -o UID,PID,NAME | awk '$1 ~ /^[0-9]+$/ {print $1,$2,$3,"unknown"}'
}

private_app_process() {
  local details
  details=$(dumpsys -t 2 activity processes "$1" 2>/dev/null) || return 1
  case "$details" in *"DUMP TIMEOUT"*|*"Permission Denial"*) return 1 ;; esac
  printf '%s\n' "$details" | awk -v uid="$2" -v thread="$3:$4/" -v pkg="$1" '
    $1 == "*APP*" || $1 == "*PERS*" {
      selected = ($1 == "*APP*" && $2 == "UID" && $3 == uid && index($0, " " thread) > 0)
    }
    selected && $1 ~ /^packageList=/ { owned = ($0 ~ /^[[:space:]]*packageList=/ && $1 == "packageList={" pkg "}"); selected=0 }
    END { exit !owned }
  '
}

may_pause() {
  local kind=$1 uid=$2 pid=$3 name=$4 state=$5 pkg=${4%%:*} adj clients providers
  if ! IFS= read -r adj 2>/dev/null < "/proc/$pid/oom_score_adj"; then
    case "$kind" in app|google) adj=200 ;; *) return 1 ;; esac
  fi
  case "$adj" in ''|*[!0-9]*) return 1 ;; esac
  [ "$adj" -le 999 ] || return 1
  if [ "$kind" = shared ]; then
    private_app_process "$pkg" "$uid" "$pid" "$name" || return 1
    if [ "$adj" -ge 900 ]; then
      case "$state" in CAC|CACC|CRE|CEM|unknown) return 0 ;; *) return 1 ;; esac
    fi
    # For an active service with its own package process, use the same
    # service and provider dependency checks as a non-shared system app.
    [ "$state" = SVC ] && [ "$adj" -ge 500 ] || return 1
    kind=system
  fi
  if [ "$state" = unknown ]; then
    state=$(timeout 2 am get-uid-state "$uid") || return 1
    state=${state%% *}
  fi
  case "$state" in
    FGS|4) [ "$kind" = app ] && [ "$adj" -ge 200 ] && [ "$(service_clients "$pkg")" = background ] || return 1 ;;
    IMPB|TRNB|SVC|RCVR|HVY|LAST|CAC|CACC|CRE|CEM|7|8|10|11|13|15|16|17|18|19) [ "$adj" -ge 200 ] || return 1 ;;
    *) return 1 ;;
  esac
  case "$kind" in
    app) return 0 ;;
    google|google-shared)
      if [ "$kind" = google-shared ]; then private_app_process "$pkg" "$uid" "$pid" "$name" || return 1; fi
      if [ -z "$google" ]; then
        google=$(service_clients "$pkg")
        if [ "$google" != "$previous_google" ]; then
          printf 'Google Play services pause check: %s\n' "$google"
          previous_google=$google
        fi
      fi
      # Other apps may have idle service bindings to Play services.
      [ "$google" = background ] || [ "$google" = bound ] ;;
    system)
      [ "$adj" -ge 500 ] || return 1
      [ "$adj" -lt 900 ] || return 0
      case "$state" in SVC|10) ;; *) return 1 ;; esac
      [ "$(service_clients "$pkg")" = background ] || return 1
      providers=$(dumpsys -t 2 activity providers "$pkg" 2>/dev/null) || return 1
      case "$providers" in
        *"DUMP TIMEOUT"*|*"Permission Denial"*|*"->"*|*"externals:"*|*"externals="*) return 1 ;;
        *"ACTIVITY MANAGER CONTENT PROVIDERS"*) return 0 ;;
        *) return 1 ;;
      esac ;;
    *) return 1 ;;
  esac
}

freeze_processes() {
  local uid pid name ticks group frozen state kind key google previous_google=''
  if active; then
    google=''
    managed_processes | awk '
      FILENAME != "-" { eligible[$1, $2] = $3; next }
      $1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/ {
        pkg = $3
        sub(/:.*/, "", pkg)
        if (eligible[$1, pkg]) print $1, $2, $3, $4, eligible[$1, pkg]
      }
    ' "$work/plan" - > "$work/candidates"
    while read -r uid pid name state kind; do
      active || break
      start_ticks "$pid" || continue
      ticks=$process_start
      key="$pid $ticks $name"
      group="/sys/fs/cgroup/uid_$uid/pid_$pid"
      if ! IFS= read -r frozen 2>/dev/null < "$group/cgroup.freeze"; then
        continue
      fi
      if [ "$frozen" != 0 ]; then
        if [ "$frozen" = 1 ] && grep -Fxq "$key" "$work/ledger" &&
           ! grep -Fxq "$key" "$work/confirmed" &&
           grep -Fxq 'frozen 1' "$group/cgroup.events" 2>/dev/null; then
          printf '%s\n' "$key" >> "$work/confirmed"
          printf 'Match pause confirmed for %s (PID %s)\n' "$name" "$pid"
        fi
        continue
      fi
      may_pause "$kind" "$uid" "$pid" "$name" "$state" || continue
      active || break
      start_ticks "$pid" && [ "$process_start" = "$ticks" ] || continue
      # A held package cannot relaunch. For a separate background process use
      # Android's lifetime hold when both ownership and restoration are known.
      local option=''
      if [ "${sticky:-0}" = 1 ] && [ "$kind" != google ] && [ "$kind" != google-shared ]; then
        printf '%s %s %s\n' "$boot_id" "$pid" "$ticks" > "$freeze_store/pid.$pid" || continue
        option=--sticky
      fi
      grep -Fxq "$key" "$work/ledger" || printf '%s\n' "$key" >> "$work/ledger"
      if timeout 2 am freeze ${option:+"$option"} "$pid"; then
        printf 'Match pause requested for %s (PID %s)\n' "$name" "$pid"
      else
        printf 'Android rejected the pause request for %s (PID %s)\n' "$name" "$pid"
      fi
    done < "$work/candidates"
    # Read back the kernel state once after Android has had time to apply the
    # asynchronous requests. Never enumerate processes again during play.
    sleep 1
    while read -r uid pid name state kind; do
      start_ticks "$pid" || continue
      key="$pid $process_start $name"
      grep -Fxq "$key" "$work/ledger" || continue
      group="/sys/fs/cgroup/uid_$uid/pid_$pid"
      if grep -Fxq 'frozen 1' "$group/cgroup.events" 2>/dev/null; then
        printf '%s\n' "$key" >> "$work/confirmed"
        printf 'Match pause confirmed for %s (PID %s)\n' "$name" "$pid"
      fi
    done < "$work/candidates"
  fi
}

release() {
  local pid ticks name second failed=0
  while read -r pid ticks name; do
    start_ticks "$pid" && [ "$process_start" = "$ticks" ] || continue
    if timeout 2 am unfreeze "$pid"; then
      if [ "${owns_store:-0}" = 1 ]; then rm -f "$freeze_store/pid.$pid"; fi
      printf 'Match pause released for %s (PID %s)\n' "$name" "$pid"
    else
      failed=1
    fi
  done < "$work/ledger"
  if [ "${owns_store:-0}" = 1 ]; then
    if ! restore_freeze_store; then
      sleep 1
      restore_freeze_store || failed=1
    fi
    flock -u 0 <&9
  fi
  printf 'Match app hold finished processRequests=%s releaseErrors=%s\n' \
    "$(awk 'END { print NR+0 }' "$work/ledger")" "$failed"
  if [ -e "$work/stop" ]; then
    : > "$work/done"
    # Let the stop command read the audit. An overdue scan can finish after it
    # returns, so the worker also cleans its files when no reader remains.
    for second in 1 2 3 4 5 6 7 8 9 10; do
      [ -d "$work" ] || return 0
      sleep 1
    done
  fi
  [ ! -d "$work" ] || remove_files
}

case "$mode" in
  start)
    [ "$0" = "$work/hold.sh" ] || exit 2
    if ! start_ticks "$engine_pid" || ! printf '%s\n' "$process_start" > "$work/engine-start" ||
       ! renew || ! : > "$work/ledger" || ! : > "$work/confirmed"; then
      remove_files
      exit 1
    fi
    # A fresh interpreter closes mksh's saved pipe descriptors on exec.
    # The match worker then outlives the short request that starts it.
    nohup sh "$0" worker "$lease_id" "$engine_pid" </dev/null >> "$work/report" 2>&1 &
    echo 'Match app hold worker launched'
    ;;
  worker)
    trap '' HUP
    trap release EXIT
    IFS= read -r engine_start < "$work/engine-start" && active || exit 1
    start_ticks "$$" && printf '%s %s\n' "$$" "$process_start" > "$work/worker" || exit 1
    owns_store=0; sticky=0; boot_id=''
    if command -v lock_freeze_store >/dev/null; then
      if command -v flock >/dev/null; then
        for retry in 1 2 3 4 5 6 7 8 9 10; do
          active || break
          if lock_freeze_store; then owns_store=1; break; fi
          sleep 1
        done
      fi
      if [ "$owns_store" = 1 ] && active; then
        if restore_freeze_store; then
          if ! hold_packages; then echo 'Package freeze incomplete'; fi
          IFS= read -r boot_id 2>/dev/null < /proc/sys/kernel/random/boot_id || boot_id=''
          hold_native_jobs || echo 'Native job controls unavailable'
          if [ -n "$boot_id" ] && am help 2>/dev/null | grep -F -- 'freeze [--sticky]' >/dev/null; then sticky=1; fi
        else
          echo 'Previous package restore is pending'
        fi
      else
        echo 'Package hold unavailable; proceeding with the one-time Android process pass'
      fi
    fi
    for attempt in 1 2; do
      active || break
      if room_packages quiet-plan > "$work/plan"; then
        awk 'NF == 3 {n[$3]++} END {printf "Match app checks cover apps=%d system=%d shared=%d google=%d\n", n["app"], n["system"], n["shared"], n["google"]+n["google-shared"]}' "$work/plan"
        freeze_processes
        break
      fi
      echo 'Match app hold package scan failed. Retrying while the lease is active.'
      wait_for_next_sweep || break
    done
    : > "$work/prepared"
    echo 'Pre-match freeze pass complete'
    while active; do sleep 2; done
    ;;
  renew)
    IFS= read -r engine_start 2>/dev/null < "$work/engine-start" &&
      worker_alive && active && renew || exit 1
    if [ -f "$work/prepared" ]; then echo prepared; fi
    ;;
  stop)
    [ -d "$work" ] || exit 0
    : > "$work/stop" || exit 1
    for interval in 1 2 3 4 5 6 7; do
      [ ! -d "$work" ] && exit 0
      [ -e "$work/done" ] && break
      if [ -s "$work/worker" ] && ! worker_alive; then
        if command -v recover_match_freeze >/dev/null; then
          recover_match_freeze || exit 1
        fi
        : > "$work/done"
        break
      fi
      sleep 1
    done
    if [ -s "$work/confirmed" ]; then
      awk '{print "Android confirmed paused", $3, "(PID " $1 ")"}' "$work/confirmed"
    fi
    if [ -f "$work/report" ]; then cat "$work/report"; fi
    if [ -e "$work/done" ]; then remove_files; else echo 'Match app hold release requested'; fi
    ;;
  *) exit 2 ;;
esac
