# Runs under the authenticated Prime shell. Android can thaw a process when it needs it.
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

remove_files() {
  rm -f "$work/plan" "$work/until" "$work/until.new" "$work/stop" "$work/done" \
    "$work/ledger" "$work/report" "$work/candidates" "$work/confirmed"
  rmdir "$work"
}

wait_for_next_sweep() {
  local second
  for second in 1 2 3 4 5 6; do
    active || return 1
    sleep 1
  done
}

google_services_state() {
  local services
  services=$(dumpsys -t 2 activity services com.google.android.gms 2>&1) || {
    echo unavailable
    return
  }
  case "$services" in
    *"DUMP TIMEOUT"*|*"Permission Denial"*) echo unavailable ;;
    *"jp.konami.pesam"*|*"com.peerlink.app"*) echo match_connected ;;
    *"ACTIVITY MANAGER SERVICES"*) echo background ;;
    *) echo unavailable ;;
  esac
}

watch() {
  local uid pid name ticks group frozen state key google previous_google=''
  while active; do
    google=''
    nice -n 10 ps -A -n -o UID,PID,NAME | awk '
      FILENAME != "-" { eligible[$1, $2] = 1; next }
      $1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/ {
        pkg = $3
        sub(/:.*/, "", pkg)
        if (eligible[$1, pkg]) print $1, $2, $3
      }
    ' "$work/plan" - > "$work/candidates"
    while read -r uid pid name; do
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
      state=$(timeout 2 am get-uid-state "$uid") || continue
      # Leave foreground tasks, active foreground services, backup and Home runnable.
      case "${state%% *}" in 7|8|10|11|13|15|16|17|18|19) ;; *) continue ;; esac
      case "$name" in
        com.google.android.gms|com.google.android.gms:*)
          if [ -z "$google" ]; then
            google=$(google_services_state)
            if [ "$google" != "$previous_google" ]; then
              printf 'Google Play services pause check: %s\n' "$google"
              previous_google=$google
            fi
          fi
          [ "$google" = background ] || continue
          ;;
      esac
      active || break
      start_ticks "$pid" && [ "$process_start" = "$ticks" ] || continue
      grep -Fxq "$key" "$work/ledger" || printf '%s\n' "$key" >> "$work/ledger" || continue
      if timeout 2 am freeze "$pid"; then
        printf 'Match pause requested for %s (PID %s)\n' "$name" "$pid"
      else
        printf 'Android rejected the pause request for %s (PID %s)\n' "$name" "$pid"
      fi
    done < "$work/candidates"
    wait_for_next_sweep || break
  done
}

release() {
  local pid ticks name second failed=0
  while read -r pid ticks name; do
    start_ticks "$pid" && [ "$process_start" = "$ticks" ] || continue
    if timeout 2 am unfreeze "$pid"; then
      printf 'Match pause released for %s (PID %s)\n' "$name" "$pid"
    else
      failed=1
    fi
  done < "$work/ledger"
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
    start_ticks "$engine_pid" || exit 1
    engine_start=$process_start
    mkdir "$work" || exit 1
    if ! renew || ! : > "$work/ledger" || ! : > "$work/confirmed"; then
      remove_files
      exit 1
    fi
    (
      trap '' HUP
      trap release EXIT
      # Android package queries can stall while the game is loading. Keep the
      # scan inside the leased worker so the Prime request can return immediately.
      while active; do
        if match_quiet_candidates > "$work/plan"; then
          printf 'Match app hold found %s eligible packages\n' "$(awk 'NF { n++ } END { print n+0 }' "$work/plan")"
          watch
          break
        fi
        echo 'Match app hold package scan failed. Retrying while the lease is active.'
        wait_for_next_sweep || break
      done
    ) </dev/null >> "$work/report" 2>&1 &
    echo 'Match app hold worker launched'
    ;;
  renew)
    [ -d "$work" ] && [ ! -e "$work/stop" ] && renew || exit 1
    ;;
  stop)
    [ -d "$work" ] || exit 0
    : > "$work/stop" || exit 1
    for interval in 1 2 3 4 5 6 7; do
      [ ! -d "$work" ] && exit 0
      [ -e "$work/done" ] && break
      sleep 1
    done
    tail -30 "$work/report"
    if [ -e "$work/done" ]; then remove_files; else echo 'Match app hold release requested'; fi
    ;;
  *) exit 2 ;;
esac
