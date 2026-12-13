# Hold eligible background work while the room owns the match lease.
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
  rm -f "$work/selection.sh" "$work/package-freeze.sh" "$work/prepared" \
    "$work/live" "$work/native-jobs" "$work/pending" "$work/shared-states" \
    "$work/playing" "$work/light-checks" "$work/pressure" "$work/pre-kickoff" "$work/aggressive" "$work/system-candidates" "$work/held-packages" \
    "$work/activity-dump" "$work/kickoff-controls" "$work/network-apk" "$work"/check.*
  rmdir "$work"
}

live_processes() {
  timeout -k 1 2 nice -n 10 ps -A -n -o UID,PID,PPID,NAME,RSS > "$work/live"
}

read_activity_dump() {
  # Android's printf is an executable. A Play services dump can be larger
  # than the kernel limit on one argument to it or any other executable.
  dumpsys -t 2 activity "$@" > "$work/activity-dump" 2>&1 &&
    ! grep -Eq 'DUMP TIMEOUT|Permission Denial|TimeoutException' "$work/activity-dump"
}

service_clients() {
  read_activity_dump services "$1" || {
    echo unavailable
    return
  }
  # An old service ANR can appear at the top of an otherwise empty dump. For a
  # package hold, a client on that package's dedicated UID can close with it.
  awk -v owner="${2:-}" -v game="${3:-}" -v sharedPids="${4:-}" '
    BEGIN {
      n=split(sharedPids, ids, /[[:space:]]+/)
      for (i=1; i<=n; i++) if (ids[i] ~ /^[0-9]+$/) owned[ids[i]]=1
    }
    function finish_service() {
      if (connections && !clients) bound=1
      connections=clients=0
    }
    /^ACTIVITY MANAGER SERVICES / { header=1; next }
    /^  Last ANR service:/ { history=1; next }
    /^  Connection bindings to services:/ { history=0; finish_service(); summary=1; next }
    /^  (User [0-9]+ .*services:|Pending services:|Restarting services:|Destroying services:)/ {
      history=summary=0; finish_service(); next
    }
    history { next }
    /^  \* .*ServiceRecord\{/ { finish_service() }
    /ConnectionRecord\{/ {
      # The system also repeats the bindings at the end, without client UIDs.
      if (match($0, /ConnectionRecord\{[0-9a-f]+[[:space:]]/)) {
        id=substr($0, RSTART, RLENGTH)
        if (summary && (id in detailed)) next
        if (!summary) detailed[id]=1
      }
      connections=1
    }
    /connections=[1-9][0-9]*/ { connections=1 }
    /Client AppBindRecord\{| -> ProcessRecord\{/ {
      clients++
      uid=pid=""
      for (i=1; i<=NF; i++) {
        if ($i !~ /^[0-9]+:.+\/u[0-9]+a[0-9]+[}]*$/) continue
        pid=$i; sub(/:.*/, "", pid)
        uid=$i; sub(/^.*\/u/, "", uid); sub(/[}]+$/, "", uid)
        split(uid, parts, "a"); uid=parts[1]*100000+10000+parts[2]
        break
      }
      if (game != "" && uid == game && $0 ~ /:jp[.]konami[.]pesam[:\/]/) {
        gameClient=1
        next
      }
      if ($0 ~ /jp[.]konami[.]pesam|com[.]peerlink[.]app/) matchClient=1
      if (owner == "" || uid == "" || uid != owner || (sharedPids != "" && !(pid in owned))) bound=1
    }
    END {
      finish_service()
      if (!header) print "unavailable"
      else if (matchClient) print "match_connected"
      else if (bound) print "bound"
      else if (gameClient) print "game_service_connected"
      else print "background"
    }
  ' "$work/activity-dump"
}

# A service binding can disconnect without killing its client. A registered
# package dependency is different: Android may kill the dependent process
# when the target package is disabled.
match_package_dependency() {
  local game_pid=$1 game_uid=$2 target=$3
  read_activity_dump processes jp.konami.pesam || return 2
  awk -v pid="$game_pid" -v uid="$game_uid" -v pkg="$target" '
    $1 == "*APP*" || $1 == "*PERS*" {
      belongs=($2 == "UID" && $3 == uid)
      if (belongs && index($0, " " pid ":jp.konami.pesam/") > 0) game=1
    }
    belongs && $1 ~ /^packageDependencies=\{/ {
      sub(/^[[:space:]]*packageDependencies=\{/, "")
      if ($0 !~ /\}$/) failed=1
      gsub(/[,}]/, " ")
      for (i=1; i<=NF; i++) if ($i == pkg) dependency=1
    }
    END { if (!game) exit 2; exit (dependency ? 1 : 0) }
  ' "$work/activity-dump"
}

# A package can be disabled independently of its shared UID. Only permit it
# when no process hosts the target together with another package, and verify
# Google processes by their package list rather than counting the entire UID.
shared_package_processes() {
  local pkg=$1 uid=$2
  read_activity_dump processes "$pkg" || return 2
  awk -v pkg="$pkg" -v uid="$uid" '
    FILENAME == ARGV[1] {
      if ($1 == uid && $2 ~ /^[0-9]+$/) {
        live[$2]=1
        if ($4 == pkg || index($4, pkg ":") == 1) expected[$2]=1
      }
      next
    }
    /^ACTIVITY MANAGER RUNNING PROCESSES / { header=1 }
    $1 == "*APP*" || $1 == "*PERS*" {
      pid=""
      if ($2 == "UID" && $3 == uid) {
        for (i=4; i<=NF; i++) if ($i ~ /^[1-9][0-9]*:/) { pid=$i; sub(/:.*/, "", pid); break }
      }
    }
    pid != "" && $1 ~ /^packageList=\{/ {
      sub(/^[[:space:]]*packageList=\{/, "")
      if ($0 !~ /\}$/) { invalid=1; next }
      gsub(/[,}]/, " ")
      for (i=1; i<=NF; i++) if ($i == pkg) {
        if (!(pid in live)) invalid=1
        seen[pid]=1
        if (NF != 1) cohosted=1
        break
      }
    }
    END {
      if (!header || invalid) exit 2
      for (pid in expected) if (!(pid in seen)) exit 2
      if (cohosted) exit 1
      for (pid in seen) print pid
    }
  ' "$work/live" "$work/activity-dump"
}

report_package_hold() {
  local uid pkg kind pids count
  [ -s "$work/held-packages" ] || return 0
  if live_processes; then
    awk '
      FILENAME == ARGV[1] { if ($1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/) live[$1]++; next }
      $3 != "google-shared" { printf "Match package hold readback: %s processesRemaining=%d\n", $2, live[$1] }
    ' "$work/live" "$work/held-packages"
    while read -r uid pkg kind; do
      [ "$kind" = google-shared ] || continue
      if pids=$(shared_package_processes "$pkg" "$uid"); then
        count=$(printf '%s\n' "$pids" | awk '/^[0-9]+$/ {count++} END {print count+0}')
        printf 'Match package hold readback: %s processesRemaining=%s\n' "$pkg" "$count"
      else
        printf 'Match package hold readback unavailable: %s on a shared UID\n' "$pkg"
      fi
    done < "$work/held-packages"
  else
    echo 'Match package hold process readback unavailable'
  fi
  : > "$work/held-packages"
}

providers_idle() {
  read_activity_dump providers "$1" || return 1
  # Android includes unrelated single-user providers in filtered dumps.
  awk -v pkg="$1" '
    /^ACTIVITY MANAGER CONTENT PROVIDERS/ { header=1 }
    target && /->|externals:|externals=/ { busy=1 }
    /ContentProviderRecord\{/ { target=index($0, " " pkg "/") > 0 }
    END { exit (!header || busy) }
  ' "$work/activity-dump"
}

google_clients_idle() {
  local pkg=$1
  if [ -z "$google" ]; then
    google=$(service_clients "$pkg")
    if [ "$google" = background ] && ! providers_idle "$pkg"; then
      google=provider_in_use_or_unknown
    fi
    if [ "$google" != "$previous_google" ]; then
      printf 'Google Play services pause check: %s\n' "$google"
      previous_google=$google
    fi
  fi
  [ "$google" = background ]
}

# Android vendors can mount the per-process freezer under an intermediate group.
# Only inspect a leaf that belongs to this exact UID and PID.
freezer_group() {
  local path leaf="/uid_$1/pid_$2"
  group="/sys/fs/cgroup/${leaf#/}"
  [ -r "$group/cgroup.freeze" ] && return 0
  while IFS= read -r path; do
    case "$path" in 0::/*"$leaf") group="/sys/fs/cgroup/${path#0::/}"; [ -r "$group/cgroup.freeze" ] && return 0 ;; esac
  done 2>/dev/null < "/proc/$2/cgroup"
  return 1
}

record_decision() {
  if [ "$old_decision" != "$1" ]; then
    printf 'Match hold decision %s pid=%s oomAdj=%s result=%s bootSeconds=%s\n' "$name" "$pid" "$adj" "$1" "$now"
    if [ -n "$pkg" ] && [ "$pkg" != "${name%%:*}" ]; then
      printf 'Match hold owner pid=%s package=%s\n' "$pid" "$pkg"
    fi
  fi
  if [ "$old_decision" != "$1" ] || [ "$previous_try" != "$last_try" ] ||
     [ "$previous_attempts" != "$attempts" ] || [ "$previous_class" != "$retry_class" ]; then
    printf '%s %s %s %s %s\n' "$ticks" "$1" "$last_try" "$attempts" "$retry_class" > "$work/check.$pid"
  fi
  old_decision=$1; previous_try=$last_try; previous_attempts=$attempts; previous_class=$retry_class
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
          if (pid == engine && (name == "com.peerlink.app:botengine" ||
              name == "com.peerlink.app.enginetest:botengine" ||
              name == "com.peerlink.app.preview.enginetest:botengine")) seen = 1
          break
        }
      }
      END { if (!seen) exit 1; for (i=1; i<=n; i++) print rows[i] }
    ' "$work/lru"; then return 0; fi
  awk '$1 ~ /^[0-9]+$/ {print $1,$2,$4,"unknown"}' "$work/live"
}

private_app_process() {
  read_activity_dump processes "$1" || return 1
  awk -v uid="$2" -v thread="$3:$4/" -v pkg="$1" -v query="${5:-owner}" '
    $1 == "*APP*" || $1 == "*PERS*" {
      selected = ($1 == "*APP*" && $2 == "UID" && $3 == uid && index($0, " " thread) > 0)
    }
    selected && $1 ~ /^packageList=/ { owned = ($1 == "packageList={" pkg "}") }
    selected && / isPendingFreeze=/ {
      for (i=1; i<=NF; i++) {
        if ($i == "isPendingFreeze=true") pending=1
        if ($i == "isFrozen=true" || $i == "isFrozen=false") frozen=$i
      }
    }
    END {
      if (!owned) exit 1
      if (query == "freezer") {
        if (frozen == "") exit 1
        print (frozen == "isFrozen=true" ? "1" : (pending ? "pending" : "0"))
      }
    }
  ' "$work/activity-dump"
}

read_freezer() {
  if freezer_group "$1" "$2" && IFS= read -r frozen 2>/dev/null < "$group/cgroup.freeze"; then return 0; fi
  group=''
  [ "$4" = 1 ] && frozen=$(private_app_process "${3%%:*}" "$1" "$2" "$3" freezer)
}

pause_confirmed() {
  if [ -n "$group" ] && [ -r "$group/cgroup.events" ]; then
    grep -Fxq 'frozen 1' "$group/cgroup.events"
  elif [ "$4" = 1 ] && [ -z "$group" ]; then
    [ "$frozen" = 1 ]
  else
    [ "$4" = 1 ] && [ "$(private_app_process "${3%%:*}" "$1" "$2" "$3" freezer)" = 1 ]
  fi
}

# AOSP sets the sticky flag before trying to freeze. If Android declines that
# request, a running process can become sticky-unfrozen and skip normal freezes.
# Acquire an ordinary pause first, then verify again after making it sticky.
confirm_owned_pause() {
  local result=confirmed
  [ "$frozen" = 1 ] || return 1
  pause_confirmed "$uid" "$pid" "$name" "$strict" || return 1
  start_ticks "$pid" && [ "$process_start" = "$ticks" ] || return 1
  if [ "$pin" = 1 ]; then
    # The ordinary pause is already in effect. Allow a raced promotion to
    # settle before sending another request to ActivityManager.
    if [ "$old_decision" = sticky_unconfirmed ] && [ $((now - last_try)) -lt 15 ]; then return 0; fi
    active && start_ticks "$pid" && [ "$process_start" = "$ticks" ] || return 1
    last_try=$now
    if timeout 2 am freeze --sticky "$pid" &&
        start_ticks "$pid" && [ "$process_start" = "$ticks" ] &&
        read_freezer "$uid" "$pid" "$name" "$strict" && [ "$frozen" = 1 ] && pause_confirmed "$uid" "$pid" "$name" "$strict"; then
      result=sticky_confirmed
    else
      # The process can wake between the two requests. An ordinary request
      # clears the sticky flag. The recovery ledger still owns the release.
      if active && start_ticks "$pid" && [ "$process_start" = "$ticks" ]; then
        timeout 2 am freeze "$pid" || echo "Could not clear sticky pause for $name (PID $pid)"
      fi
      record_decision sticky_unconfirmed
      return 0
    fi
  fi
  if ! grep -Fxq "$key" "$work/confirmed"; then
    printf '%s\n' "$key" >> "$work/confirmed"
    printf 'Match pause confirmed for %s (PID %s)\n' "$name" "$pid"
  fi
  attempts=0
  record_decision "$result"
}

may_pause() {
  local kind=$1 uid=$2 pid=$3 name=$4 state=$5 adj=$6 pkg=${7:-${4%%:*}}
  if [ "$state" = unknown ]; then
    # Siblings can have different jobs. The UID state only describes the
    # most important sibling. Read Android's PID states once per sweep.
    if [ "$checked_shared_states" = 0 ]; then
      checked_shared_states=1
      managed_processes > "$work/shared-states"
    fi
    local pid_state
    pid_state=$(awk -v uid="$uid" -v pid="$pid" -v name="$name" \
      '$1 == uid && $2 == pid && $3 == name {print $4;exit}' "$work/shared-states")
    state=${pid_state:-unknown}
  fi
  if [ "$kind" = shared ]; then
    [ "$adj" -ge 500 ] || return 1
    private_app_process "$pkg" "$uid" "$pid" "$name" || return 1
    if [ "$adj" -ge 900 ]; then
      case "$state" in CAC|CACC|CRE|CEM|unknown) return 0 ;; *) return 1 ;; esac
    fi
    # For an active service with its own package process, use the same
    # service and provider dependency checks as a non-shared system app.
    [ "$state" = SVC ] || return 1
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
      # Play services may be needed by the game or a system client at any point.
      # Only pause an unbound process, with Android free to wake it again.
      google_clients_idle "$pkg" ;;
    system)
      [ "$adj" -ge 500 ] || return 1
      [ "$adj" -lt 900 ] || return 0
      case "$state" in SVC|10) ;; *) return 1 ;; esac
      [ "$(service_clients "$pkg")" = background ] && providers_idle "$pkg" ;;
    *) return 1 ;;
  esac
}

freeze_processes() {
  local uid pid name ticks group frozen state kind pkg key identity tier adj pin retry_delay request_state google=''
  local checked_shared_states=0 playing=0 strict now rest previous_ticks old_decision previous_try last_try
  local previous_attempts attempts previous_class retry_class retry_ready freezer_lookup
  local previous_seen="$seen"
  active || return 0
  read -r now rest < /proc/uptime || return 1
  now=${now%.*}
  if [ -f "$work/playing" ] && { [ -f "$work/aggressive" ] || [ ! -f "$work/kickoff-controls" ]; }; then
    playing=1
    if [ "$assistant_checked" = 0 ]; then
      assistant_checked=1
      local assistant_user assistant
      assistant_user=$(timeout 2 am get-current-user) && case "$assistant_user" in
        ''|*[!0-9]*) ;;
        *) assistant=$(timeout 2 settings --user "$assistant_user" get secure voice_interaction_service) &&
             case "$assistant" in
               */*)
                 assistant_pkg=${assistant%%/*}
                 if [ -f "$work/aggressive" ] && [ -n "$boot_id" ]; then
                   hold_voice_binding "$assistant_user" "$assistant" "$assistant_pkg" ||
                     echo 'Match voice-service binding change unverified'
                 fi ;;
             esac ;;
      esac
    fi
  fi
  scan=$((scan + 1))
  if [ "$1" = initial ]; then
    managed_processes
  else
    awk '$1 ~ /^[0-9]+$/ {print $1,$2,$4,"unknown"}' "$work/live"
  fi | awk '
      FILENAME != "-" {
        eligible[$1, $2] = $3
        owners[$1]++
        sole[$1] = $2
        next
      }
      $1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/ {
        pkg = $3
        sub(/:.*/, "", pkg)
        if (!eligible[$1, pkg] && owners[$1] == 1 &&
            eligible[$1, sole[$1]] !~ /^(shared|google-shared)$/) pkg = sole[$1]
        if (eligible[$1, pkg]) print $1, $2, $3, $4, eligible[$1, pkg], pkg
      }
    ' "$work/plan" - > "$work/candidates" || return 1
  seen=''
  : > "$work/pending" || return 1
  while read -r uid pid name state kind pkg; do
    active || break
    if [ -f "$work/kickoff-controls" ] && [ ! -f "$work/playing" ]; then
      case "$kind" in google|google-shared) continue ;; esac
    fi
    start_ticks "$pid" || continue
    ticks=$process_start
    strict=0
    if [ "$playing" = 1 ]; then
      case "$kind:$name" in
        google:com.google.android.gms|google-shared:com.google.android.gms|*:com.transsion.aivoiceassistant|*:com.transsion.aivoiceassistant:voiceinteractionservice) strict=1 ;;
      esac
      if [ -n "$assistant_pkg" ] && { [ "$name" = "$assistant_pkg" ] || [ "$name" = "$assistant_pkg:voiceinteractionservice" ]; }; then strict=1; fi
    fi
    if ! IFS= read -r adj 2>/dev/null < "/proc/$pid/oom_score_adj"; then
      # ActivityManager's own process state can still permit a temporary
      # pause on builds that hide per-PID oom_score_adj from shell.
      if [ "$strict" = 1 ]; then
        adj=unknown
      else
        case "$kind" in app|google|google-shared) adj=200 ;; *) continue ;; esac
      fi
    fi
    # New identities and priority changes take effect on the next sweep.
    case "${adj#-}" in ''|*[!0-9]*) adj=unknown ;; esac
    if [ "$adj" = unknown ]; then
      tier=unreadable
    elif [ "$adj" -lt 0 ] || [ "$adj" -gt 999 ]; then
      tier=persistent
    elif [ "$adj" -lt 200 ] && [ "$strict" = 0 ]; then
      tier=protected
    elif [ "$adj" -ge 900 ]; then
      tier=cached
    elif [ "$adj" -ge 500 ]; then
      tier=service
    else
      tier=background
    fi
    identity="$pid:$ticks:$tier:$strict"
    seen="$seen$identity "
    case " $previous_seen" in *" $identity "*)
      case "$tier" in protected|persistent) continue ;; esac
      # Bindings can end without an importance change. Spread the rechecks
      # across four sweeps so one process cannot trigger repeated Binder scans.
      [ "$strict" = 1 ] || [ $(((scan + pid) % 4)) = 0 ] || continue ;;
    esac
    old_decision=''; previous_try=0; previous_attempts=0; previous_class=''
    if [ -f "$work/check.$pid" ]; then
      read -r previous_ticks old_decision previous_try previous_attempts previous_class < "$work/check.$pid"
      if [ "$previous_ticks" != "$ticks" ]; then
        old_decision=''; previous_try=0; previous_attempts=0; previous_class=''
      fi
    fi
    last_try=$previous_try
    retry_class="$tier:$strict"
    attempts=0
    if [ "$previous_class" = "$retry_class" ]; then attempts=$previous_attempts; fi
    if [ "$tier" = protected ]; then
      case "$kind" in google|google-shared) echo "Google Play services kept active (PID $pid, oomAdj $adj)" ;; esac
      record_decision high_priority
      continue
    fi
    case "$tier" in persistent|unreadable) record_decision "$tier"; continue ;; esac
    key="$pid $ticks $name"
    pin=0
    if [ "$owns_store" = 1 ] && [ -n "$boot_id" ] && [ "$sticky" = 1 ] &&
       { [ "$strict" = 1 ] || { [ "$kind" = app ] && [ "$adj" -ge 900 ]; }; }; then pin=1; fi
    retry_delay=15; request_state=requested
    if [ "$strict" = 1 ] && [ "$last_try" != 0 ]; then
      case "$old_decision" in requested|unconfirmed|confirmed|sticky_confirmed) retry_delay=3 ;; esac
      request_state=retried
    fi
    # An unconfirmed pause still sends work to ActivityManager. Back off for
    # the same process and priority, while checking new or changed processes promptly.
    case "$attempts" in 2) retry_delay=30 ;; 3) retry_delay=60 ;; 4) retry_delay=120 ;; esac
    retry_ready=1; freezer_lookup=$strict
    if [ "$last_try" != 0 ] && [ "$previous_class" = "$retry_class" ] &&
       [ $((now - last_try)) -lt "$retry_delay" ]; then
      retry_ready=0
      if [ "$attempts" -ge 2 ]; then freezer_lookup=0; fi
    fi
    if ! read_freezer "$uid" "$pid" "$name" "$freezer_lookup"; then
      if [ "$retry_ready" = 1 ]; then record_decision freezer_unavailable; fi
      continue
    fi
    if [ "$frozen" = 1 ]; then
      if [ "$last_try" != 0 ] && [ "$old_decision" != sticky_confirmed ] &&
         { [ "$old_decision" != confirmed ] || [ "$pin" = 1 ]; }; then confirm_owned_pause; fi
      continue
    fi
    [ "$frozen" = 0 ] || continue
    # Three unconfirmed regular requests for one unchanged process are
    # enough. Continue accepting a delayed confirmation above. The existing
    # identity and class checks reset this budget on restart or tier change.
    if [ "$strict" = 0 ] && [ "$attempts" -ge 3 ]; then
      case "$old_decision" in
        unconfirmed|rejected) record_decision retry_exhausted; continue ;;
        retry_exhausted) continue ;;
      esac
    fi
    [ "$retry_ready" = 1 ] || continue
    if [ "$strict" = 1 ]; then
      if [ "$owns_store" != 1 ] || [ -z "$boot_id" ]; then record_decision recovery_unavailable; continue; fi
      case "$kind" in
        google|google-shared)
          if ! google_clients_idle "$pkg"; then record_decision google_dependency; continue; fi ;;
      esac
      # The plan already proves a dedicated Google UID. For the assistant or
      # a shared Google UID, also verify the exact nonpersistent app process.
      if [ "$kind" != google ] && ! private_app_process "${name%%:*}" "$uid" "$pid" "$name"; then
        record_decision ownership_unverified
        continue
      fi
    elif ! may_pause "$kind" "$uid" "$pid" "$name" "$state" "$adj" "$pkg"; then
      record_decision ineligible_state_or_dependency
      continue
    fi
    active || break
    start_ticks "$pid" && [ "$process_start" = "$ticks" ] || continue
    if [ "$owns_store" = 1 ] && [ -n "$boot_id" ]; then
      printf '%s %s %s\n' "$boot_id" "$pid" "$ticks" > "$freeze_store/new" &&
        mv -f "$freeze_store/new" "$freeze_store/pid.$pid" || continue
    fi
    if ! grep -Fxq "$key" "$work/ledger"; then printf '%s\n' "$key" >> "$work/ledger" || continue; fi
    last_try=$now
    if [ "$attempts" -lt 4 ]; then attempts=$((attempts + 1)); fi
    if timeout 2 am freeze "$pid"; then
      printf '%s %s %s %s %s %s %s %s %s\n' "$uid" "$key" "$adj" "$strict" "$pin" "$request_state" "$pkg" \
        "$attempts" "$retry_class" >> "$work/pending"
      printf 'Match pause requested for %s (PID %s) gameplayOverride=%s\n' "$name" "$pid" "$strict"
      record_decision "$request_state"
    else
      printf 'Android rejected the pause request for %s (PID %s)\n' "$name" "$pid"
      record_decision rejected
    fi
  done < "$work/candidates"
  [ -s "$work/pending" ] || return 0
  # Freeze requests are asynchronous. Confirm only the processes just requested.
  sleep 0.2
  while read -r uid pid ticks name adj strict pin request_state pkg attempts retry_class; do
    start_ticks "$pid" && [ "$process_start" = "$ticks" ] || continue
    key="$pid $ticks $name"
    previous_try=$now; last_try=$now; old_decision=$request_state
    previous_attempts=$attempts; previous_class=$retry_class
    frozen=''
    if read_freezer "$uid" "$pid" "$name" "$strict" && confirm_owned_pause; then continue; fi
    if [ "$strict" = 1 ] && [ "$request_state" = requested ]; then
      printf 'Match pause readback pid=%s freezer=%s\n' "$pid" "${frozen:-unreadable}"
    fi
    if [ "$request_state" = retried ]; then record_decision still_unconfirmed; else record_decision unconfirmed; fi
  done < "$work/pending"
}

release() {
  local pid ticks name second failed=0 apk network_owner rest output
  if [ -s "$work/network-apk" ] &&
     read -r network_owner rest 2>/dev/null < /data/local/tmp/peerlink-match-network-v1/hold &&
     [ "$network_owner" = "$lease_id" ]; then
    IFS= read -r apk < "$work/network-apk"
    output=$(CLASSPATH="$apk" timeout -k 1 6 app_process /system/bin \
      com.peerlink.app.godmode.PrimeMatchNetwork stop "$lease_id" 2>&1)
    printf '%s\n' "$output"
    case "$output" in 'Match internet restored'*|'Match internet already restored') ;; *) failed=1 ;; esac
  fi
  if [ "${owns_store:-0}" != 1 ] || [ -z "${boot_id:-}" ]; then
    while read -r pid ticks name; do
      start_ticks "$pid" && [ "$process_start" = "$ticks" ] || continue
      timeout 2 am unfreeze "$pid" || failed=1
    done < "$work/ledger"
  fi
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
  start|start-aggressive)
    [ "$0" = "$work/hold.sh" ] || exit 2
    if ! start_ticks "$engine_pid" || ! printf '%s\n' "$process_start" > "$work/engine-start" ||
       ! renew || ! : > "$work/ledger" || ! : > "$work/confirmed"; then
      remove_files
      exit 1
    fi
    if [ "$mode" = start-aggressive ] && ! : > "$work/aggressive"; then
      remove_files
      exit 1
    fi
    # A fresh interpreter closes mksh's saved pipe descriptors on exec.
    # The match worker then outlives the short request that starts it.
    nohup nice -n 10 sh "$0" worker "$lease_id" "$engine_pid" </dev/null >> "$work/report" 2>&1 &
    echo 'Match app hold worker launched'
    ;;
  worker)
    trap '' HUP
    trap release EXIT
    IFS= read -r engine_start < "$work/engine-start" && active || exit 1
    start_ticks "$$" && printf '%s %s\n' "$$" "$process_start" > "$work/worker" || exit 1
    owns_store=0; sticky=0; boot_id=''; seen=''; previous_google=''; scan=0; assistant_pkg=''; assistant_checked=0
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
          boot_id=$(freeze_boot_id) || boot_id=''
          hold_background_compilation || echo 'Background compilation control unavailable'
          if [ -n "$boot_id" ] && am help 2>/dev/null | grep -F -- 'freeze [--sticky]' >/dev/null; then sticky=1; fi
        else
          echo 'Previous app restore is pending'
        fi
      else
        echo 'App restore lock unavailable; using temporary process pauses'
      fi
    fi
    if active; then
      if room_packages quiet-plan > "$work/plan"; then
        awk 'NF == 3 {n[$3]++} END {printf "Match app checks cover apps=%d system=%d shared=%d google=%d googleShared=%d\n", n["app"], n["system"], n["shared"], n["google"], n["google-shared"]}' "$work/plan"
        if live_processes && [ -f "$work/aggressive" ] && [ -n "$boot_id" ]; then
          hold_optional_system_work || echo 'Match optional system software setup incomplete'
          report_package_hold
        fi
        freeze_processes initial
        if [ -n "$boot_id" ]; then hold_native_jobs || echo 'Native job controls unavailable'; fi
      else
        : > "$work/plan"
        echo 'Match app hold could not read the Android package plan'
      fi
    fi
    : > "$work/prepared"
    echo 'Initial match process pause complete'
    google_kickoff_checked=0
    skip_checks=0; stable_scans=0; skipped_scans=0; full_scans=0
    while active; do
      sleep 3
      active || break
      if [ -n "${held_game_pid:-}" ] &&
         { ! start_ticks "$held_game_pid" || [ "$process_start" != "$held_game_ticks" ]; }; then
        echo 'eFootball process ended while Play services was held; releasing match holds'
        break
      fi
      # Always check the lease, engine identity and held game first. Only
      # the full process inventory can wait. Stay at the original cadence
      # during setup and when a previous inventory or pause is unresolved.
      if [ "$skip_checks" -gt 0 ]; then
        skip_checks=$((skip_checks - 1))
        skipped_scans=$((skipped_scans + 1))
        continue
      fi
      if [ -s "$work/plan" ] && live_processes; then
        full_scans=$((full_scans + 1))
        if [ "$google_kickoff_checked" = 0 ] && [ -n "$boot_id" ] &&
           [ -f "$work/aggressive" ] && [ -f "$work/kickoff-controls" ] && [ -f "$work/pre-kickoff" ] &&
           [ ! -e "$work/playing" ]; then
          google_kickoff_checked=1
          hold_optional_system_work google || echo 'Play services package hold unavailable at kickoff'
          report_package_hold
        fi
        last_inventory="$seen"
        scan_ok=1
        freeze_processes updated || scan_ok=0
        if [ -n "$boot_id" ]; then hold_native_jobs || echo 'Native job controls unavailable'; fi
        # On sustained overruns defer successful inventories only. The lease,
        # engine identity and exit checks above still run every three seconds.
        if [ -f "$work/pressure" ] &&
           [ "$scan_ok" = 1 ] && [ ! -s "$work/pending" ]; then
          skip_checks=5
        elif [ -f "$work/light-checks" ] && [ "$scan_ok" = 1 ] &&
           [ "$last_inventory" = "$seen" ] && [ ! -s "$work/pending" ]; then
          stable_scans=$((stable_scans + 1))
          if [ "$stable_scans" = 1 ]; then skip_checks=1; else skip_checks=3; fi
        else
          stable_scans=0
        fi
      else
        stable_scans=0
      fi
    done
    echo "Match process checks full=$full_scans skipped=$skipped_scans"
    ;;
  renew|renew-light|renew-pressure|pre-kickoff|playing)
    IFS= read -r engine_start 2>/dev/null < "$work/engine-start" &&
      worker_alive && active && renew || exit 1
    if [ "$mode" = playing ]; then : > "$work/playing" || exit 1; fi
    if [ "$mode" = renew-pressure ] && [ ! -f "$work/pressure" ]; then
      touch "$work/pressure" || echo 'Using regular process checks'
    fi
    if [ "$mode" = renew-light ] && [ ! -f "$work/light-checks" ]; then
      touch "$work/light-checks" || echo 'Using regular process checks'
    fi
    if [ "$mode" = pre-kickoff ]; then : > "$work/pre-kickoff" || exit 1; fi
    if [ -f "$work/prepared" ]; then echo prepared; fi
    ;;
  stop)
    [ -d "$work" ] || exit 0
    : > "$work/stop" || exit 1
    for interval in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16; do
      [ ! -d "$work" ] && exit 0
      [ -e "$work/done" ] && break
      if [ -s "$work/worker" ] && ! worker_alive; then
        if command -v recover_match_freeze >/dev/null; then
          recover_match_freeze || exit 1
        fi
        : > "$work/done"
        break
      fi
      sleep 0.25
    done
    if [ -s "$work/confirmed" ]; then
      awk '{print "Android confirmed paused", $3, "(PID " $1 ")"}' "$work/confirmed"
    fi
    if [ -f "$work/report" ]; then cat "$work/report"; fi
    if [ -e "$work/done" ]; then remove_files; else echo 'Match app hold release requested'; fi
    ;;
  *) exit 2 ;;
esac
