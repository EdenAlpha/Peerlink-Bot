# One short, read-only CPU recording through Prime. Never needs a tracing slot.
bot_pid=$1
game_tid=$2
case "$bot_pid" in ''|0|*[!0-9]*) exit 2 ;; esac
case "$game_tid" in ''|0|*[!0-9]*) exit 2 ;; esac

export LC_ALL=C COLUMNS=160
if [ "${3:-}" = topology ]; then
  # Report the actual cpuset assignments the OEM exposes to Prime.
  # Groups may share cores even when they have different masks.
  # One instantaneous reading per policy if available. No frequency writes.
  for policy in /sys/devices/system/cpu/cpufreq/policy[0-9]*; do
    [ -d "$policy" ] || continue
    IFS= read -r current 2>/dev/null < "$policy/scaling_cur_freq" || current=unknown
    IFS= read -r cap 2>/dev/null < "$policy/scaling_max_freq" || cap=unknown
    IFS= read -r rated 2>/dev/null < "$policy/cpuinfo_max_freq" || rated=unknown
    printf 'CPU_FREQUENCY policy=%s currentKHz=%s limitKHz=%s ratedKHz=%s\n' "${policy##*/}" "$current" "$cap" "$rated"
  done
  masks=0
  for group in top-app foreground background system-background restricted; do
    for file in "/dev/cpuset/$group/cpus" "/sys/fs/cgroup/$group/cpuset.cpus.effective"; do
      if IFS= read -r mask 2>/dev/null < "$file"; then
        printf 'CPU_SET path=%s cpus=%s\n' "$file" "${mask:-inherited}"
        masks=$((masks + 1))
      fi
    done
  done
  printf 'CPU_SET readableMasks=%d\n' "$masks"
fi
# In a normal match, read CPU and VM counters without enumerating processes.
# Keep the pressure fallback for existing callers that omit a recording mode.
mode=processes
counter_reason=low_memory_and_swap
if [ "${4:-}" = counters ] || [ "${3:-}" = counters ]; then
  mode=counters
  counter_reason=normal_room
elif [ "${4:-}" != detailed ] && [ "${3:-}" != detailed ] && awk '
  /^MemAvailable:/ { available=$2; seen_available=1 }
  /^SwapFree:/ { free=$2; seen_free=1 }
  /^SwapTotal:/ { total=$2 }
  END { exit !(seen_available && seen_free && available <= 524288 &&
              total > 0 && free <= total/100) }
' /proc/meminfo; then
  mode=counters
fi

read_cpu_counters() {
    nice -n 10 awk -v mode="$mode" -v reason="$counter_reason" -v task="/proc/$bot_pid/task/$game_tid" '
      function sample(label,    line, path, count, fields, boot, wall, run, wait) {
        if ((getline line < "/proc/uptime") > 0) {
          split(line, fields)
          boot = fields[1]
          printf "CPU_SAMPLE phase=%s bootSeconds=%s\n", label, fields[1]
        }
        close("/proc/uptime")
        while ((getline line < "/proc/stat") > 0 && line ~ /^cpu/) {
          split(line, fields)
          if (fields[1] == "cpu" && boot > 0) counters++
          printf "CPU_CORE %s user=%s nice=%s system=%s idle=%s iowait=%s irq=%s softirq=%s steal=%s\n", \
            fields[1], fields[2], fields[3], fields[4], fields[5], fields[6], fields[7], fields[8], fields[9]
        }
        close("/proc/stat")
        while ((getline line < "/proc/vmstat") > 0) {
          if (line ~ /^(pswpin|pswpout|pgmajfault|pgscan_direct[^ ]*|allocstall[^ ]*) /) print "CPU_VM " line
        }
        close("/proc/vmstat")
        while ((getline line < "/proc/meminfo") > 0) {
          if (line ~ /^(MemAvailable|SwapFree):/) print "CPU_MEMORY " line
        }
        close("/proc/meminfo")
        path = "/proc/pressure/cpu"
        if ((getline line < path) > 0) print "CPU_PRESSURE cpu " line
        close(path)
        path = "/proc/pressure/memory"
        while ((getline line < path) > 0) print "CPU_PRESSURE memory " line
        close(path)
        path = task "/schedstat"
        if ((getline line < path) > 0) {
          print "CPU_SIM_SCHED " line
          if (boot > 0 && split(line, fields) >= 2) {
            if (label == "opening") {
              opened = boot; ranAtOpen = fields[1]; waitedAtOpen = fields[2]
            } else if (label == "interval" && opened && boot > opened) {
              wall = (boot - opened) * 1000
              run = (fields[1] - ranAtOpen) / 1000000
              wait = (fields[2] - waitedAtOpen) / 1000000
              if (run >= 0 && wait >= 0)
                printf "CPU_SIM_INTERVAL elapsedMs=%.0f runningMs=%.1f runnableWaitMs=%.1f otherApproxMs=%.1f\n", \
                  wall, run, wait, (wall > run+wait ? wall-run-wait : 0)
            }
          }
        }
        close(path)
        path = task "/stat"
        if ((getline line < path) > 0) {
          sub(/^.*\) /, "", line)
          count = split(line, fields)
          if (count >= 37) printf "CPU_SIM state=%s majorFaults=%s lastCpu=%s\n", fields[1], fields[10], fields[37]
        }
        close(path)
        path = task "/status"
        while ((getline line < path) > 0) {
          if (line ~ /^Cpus_allowed_list:/) print "CPU_SIM " line
        }
        close(path)
      }

      BEGIN {
        if (mode == "counters") {
          print "CPU_SAMPLE_MODE counters reason=" reason
          sample("opening")
          if (system("sleep 2") == 0) sample("interval")
          exit (counters == 2 ? 0 : 1)
        }
        sample("baseline")
      }
      /^[[:space:]]*Tasks:/ {
        if (rows > 0) measured++
        rows = 0
        sample(++snapshots == 1 ? "opening" : "interval")
      }
      snapshots && $1 ~ /^[0-9]+$/ && $2 ~ /^[0-9]+$/ && $3 ~ /^[0-9]+([.][0-9]+)?$/ {
        rows++
        if ($3+0 == 0) next
      }
      { print }
      END {
        if (mode == "counters") {
          printf "CPU_COUNTER_SAMPLES=%d\n", counters
        } else {
          if (rows > 0) measured++
          printf "CPU_TOP_SAMPLES=%d\n", measured
        }
      }
    '
}

if [ "$mode" = counters ]; then
  read_cpu_counters </dev/null
  exit $?
fi

report=$(
  nice -n 10 top -b -n 2 -d 2 -s 3 -o PID,UID,%CPU,NAME 2>&1 | read_cpu_counters
)
printf '%s\n' "$report"
case "$report" in
  *CPU_TOP_SAMPLES=2|*CPU_TOP_SAMPLES=3) exit 0 ;;
esac

# Some OEM builds restrict process data or use a different top format.
# Android's rolling CPU report gives its own measurement interval.
printf 'CPU_TOP_FALLBACK Android rolling CPU report\n'
fallback=$(nice -n 10 dumpsys -t 2 cpuinfo 2>&1)
printf '%s\n' "$fallback" | head -30
case "$fallback" in
  *'CPU usage from '*) exit 0 ;;
esac
exit 1
