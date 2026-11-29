mode=${1:-prepare}
case "$mode" in
  guard)
    # Android rechecks cached process priority when it executes kill-all.
    # Only request it while the game and PeerLink both have active UIDs.
    for uid in "${2:-}" "${3:-}"; do
      case "$uid" in ''|*[!0-9]*) exit 2 ;; esac
      state=$(am get-uid-state "$uid") || exit $?
      case "${state%% *}" in
        0|1|2|3|4|5|6) ;;
        *) printf 'Cached sweep skipped for UID %s in state %s\n' "$uid" "$state"; exit 0 ;;
      esac
    done
    am kill-all || exit $?
    echo 'Android cached-app sweep requested'
    exit 0
    ;;
  prepare|quiet-plan) ;;
  *) exit 2 ;;
esac

ram() { awk '/^MemAvailable:/ {printf "%.0f\n", $2/1024}' /proc/meminfo; }
query() {
  if [ "$mode" = quiet-plan ]; then
    timeout -k 1 5 "$@"
  else
    "$@"
  fi
}
user_id=$(query am get-current-user) || exit $?
downloaded=$(query pm list packages -3 --user "$user_id") || exit $?
installed=$(query pm list packages -U --user "$user_id") || exit $?

resolve() { query cmd package resolve-activity --components --user "$user_id" "$@"; }
home=$(resolve -a android.intent.action.MAIN -c android.intent.category.HOME) || exit $?
dialer=$(resolve -a android.intent.action.DIAL -d tel:) || exit $?
sms=$(resolve -a android.intent.action.SENDTO -d smsto:) || exit $?
keyboard=$(query settings --user "$user_id" get secure default_input_method) || exit $?
accessibility=$(query settings --user "$user_id" get secure enabled_accessibility_services) || exit $?
always_on_vpn=$(query settings --user "$user_id" get secure always_on_vpn_app) || exit $?
vpn_services=$(query cmd package query-services --components --user "$user_id" -a android.net.VpnService) || exit $?
protected=$(
  printf '%s\n' com.peerlink.app jp.konami.pesam moe.shizuku.privileged.api \
    com.android.vending com.google.android.gms com.google.android.play.games
  printf '%s\n' "$home" "$dialer" "$sms" "$keyboard" "$accessibility" "$always_on_vpn/" "$vpn_services" |
    tr ':' '\n' | awk -F/ 'NF > 1 { sub(/^[[:space:]]+/, "", $1); print $1 }'
)

optional='com.google.android.youtube com.android.chrome com.google.android.apps.photos com.google.android.apps.maps com.google.android.gm com.google.android.apps.docs com.google.android.apps.youtube.music com.transsion.aivoiceassistant com.transsnet.store com.facebook.services com.facebook.appmanager com.facebook.system com.instagram.android com.zhiliaoapp.musically com.zhiliaoapp.musically.go com.ss.android.ugc.trill'

targets=$(
  printf '%s\n' '#downloaded' "$downloaded" '#keep' "$protected" '#installed' "$installed" |
  awk -v optional="$optional" -v mode="$mode" '
    BEGIN {
      n = split(optional, names, " ")
      for (i = 1; i <= n; i++) optional_app[names[i]] = 1
    }
    /^#/ { section = $0; next }
    section == "#downloaded" && /^package:/ { downloaded[substr($1, 9)] = 1; next }
    section == "#keep" && NF == 1 { keep[$1] = 1; next }
    section == "#installed" && /^package:/ && $2 ~ /^uid:[0-9]+$/ {
      uid[substr($1, 9)] = substr($2, 5)
    }
    END {
      for (pkg in keep) {
        if (pkg in uid) protected_uid[uid[pkg]] = 1
      }
      for (pkg in uid) {
        # Google Play services are available during room setup. The live match
        # check can pause its background processes when the game has no binding.
        if (mode == "quiet-plan" && pkg == "com.google.android.gms" && uid[pkg] % 100000 >= 10000) {
          print uid[pkg], pkg
          continue
        }
        if ((pkg in keep) || (uid[pkg] in protected_uid)) continue
        if (!(pkg in downloaded) && !(pkg in optional_app)) continue
        if (mode == "prepare") print pkg
        else if (uid[pkg] % 100000 >= 10000 && pkg ~ /^[A-Za-z0-9_.]+$/) print uid[pkg], pkg
      }
    }
  '
) || exit $?

if [ "$mode" = quiet-plan ]; then
  printf '%s\n' "$targets"
  exit 0
fi

before=$(ram) || exit $?
printf 'Before %s MiB available\n' "$before"
result=0
batch=''
batch_size=0
for app in $targets; do
  printf 'Force-stop %s\n' "$app"
  (
    am force-stop --user "$user_id" "$app" || {
      printf 'Failed to stop %s\n' "$app"
      exit 1
    }
  ) &
  batch="$batch $!"
  batch_size=$((batch_size + 1))
  if [ "$batch_size" -eq 4 ]; then
    for job in $batch; do wait "$job" || result=1; done
    batch=''
    batch_size=0
  fi
done
for job in $batch; do wait "$job" || result=1; done
printf 'After force-stops %s MiB available\n' "$(ram)"
am kill-all || result=1
sleep 2
after=$(ram) || exit $?
printf 'Final %s MiB available (%+d MiB)\n' "$after" "$((after - before))"

# Capture the system while the reclaimed apps are still stopped and before the bot loads.
printf 'Post-cleanup memory from /proc/meminfo (categories overlap)\n'
awk '/^(MemTotal|MemFree|MemAvailable|Cached|Shmem|SReclaimable|SUnreclaim|SwapTotal|SwapFree):/ {print}' /proc/meminfo
processes=$(ps -A -n -o UID,PID,RSS,NAME) || {
  echo 'Could not verify the remaining processes'
  result=1
}
printf 'Largest remaining processes by RSS in KiB (includes shared pages)\n'
printf '%s\n' "$processes" | awk '$2 ~ /^[0-9]+$/ && $3 ~ /^[0-9]+$/ {print $3, $4, "pid", $2, "uid", $1}' |
  sort -nr | head -15
printf '%s\n' '#targets' "$targets" '#processes' "$processes" | awk '
  /^#targets$/ { section = "targets"; next }
  /^#processes$/ { section = "processes"; next }
  section == "targets" && NF == 1 { selected[$1] = 1; next }
  section == "processes" && $1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/ {
    name = $4
    sub(/:.*/, "", name)
    if (name in selected) {
      if (!found) print "Selected app processes still running:"
      print $4, "pid", $2, "uid", $1
      found = 1
    }
  }
  END {
    if (!found) print "No selected app process found in the post-cleanup check."
    exit found
  }
' || result=1

if printf '%s\n' "$targets" | grep -Fxq com.google.android.youtube; then
  dumpsys -t 5 package com.google.android.youtube | awk -v user="$user_id" '
    $0 == "Packages:" { installed = 1; next }
    $0 == "Hidden system packages:" { installed = 0 }
    installed && !reported && $1 == "User" && $2 == (user ":") {
      for (i = 3; i <= NF; i++) {
        if ($i ~ /^stopped=/) {
          print "YouTube " $i
          reported = 1
          break
        }
      }
    }
  '
fi
exit "$result"
