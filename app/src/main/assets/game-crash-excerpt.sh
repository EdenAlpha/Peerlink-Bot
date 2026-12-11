# Read only when the user exports diagnostics. Keep the fatal thread's reason
# and first 32 frames. Do not copy Android's raw crash buffer or memory dump.
target_pid=$1
first_time=$2
last_time=$3

excerpt() {
    awk -v source="$1" -v target="$target_pid" -v first="$first_time" -v last="$last_time" '
    {
        line = $0
        if (source == "logcat") {
            stamp = substr($1 " " $2, 1, 19)
            if (stamp < first || stamp > last ||
                !match(line, /[[:space:]]F[[:space:]]+DEBUG[[:space:]]*:[[:space:]]?/)) next
            line = substr(line, RSTART + RLENGTH)
            writer = $3 "/" $4
        } else {
            if ($3 == "SYSTEM_TOMBSTONE" || line ~ /^[*][*][*] [*][*][*] /) {
                if (selected) exit
                stamp = ""
                first_header_seen = 0
            }
            if (line ~ /^Timestamp:[[:space:]]*/) {
                sub(/^Timestamp:[[:space:]]*/, "", line)
                stamp = substr(line, 1, 19)
                sub(/T/, " ", stamp)
                next
            }
            writer = "tombstone"
        }
        if (line ~ /^pid:[[:space:]]*[0-9]+,[[:space:]]*tid:/) {
            if (selected && writer == owner) exit
            if (source != "logcat") {
                if (first_header_seen) next
                first_header_seen = 1
            }
            p = line
            sub(/^pid:[[:space:]]*/, "", p)
            sub(/,.*/, "", p)
            if (!selected && p == target && stamp >= first && stamp <= last &&
                line ~ />>> jp[.]konami[.]pesam <<<[[:space:]]*$/) {
                selected = 1
                owner = writer
                print substr(line, 1, 320)
            }
            next
        }
        if (!selected || writer != owner) next
        if (line ~ /^[*][*][*] [*][*][*] / || line ~ /^--- --- /) exit
        if (line ~ /^signal [0-9]+ |^Abort message:|^Cause:/) print substr(line, 1, 1200)
        if (line ~ /^backtrace:[[:space:]]*$/) {
            if (in_trace) exit
            in_trace = 1
        } else if (in_trace && line ~ /^[[:space:]]*#[0-9]+[[:space:]]+pc[[:space:]]/) {
            print substr(line, 1, 700)
            if (++frames == 32) exit
        } else if (frames) exit
    }
    END {
        if (selected && !frames) print "(No fatal-thread stack frames returned by this source.)"
    }'
}

# debuggerd writes the DEBUG records for the crashed app. Filtering logcat by
# the game's PID would discard the backtrace that identifies the failure.
buffer=$(logcat -b crash -d -v threadtime -v year 'DEBUG:F' '*:S' 2>/dev/null | excerpt logcat)
if [ -n "$buffer" ]; then
    printf 'Android crash buffer\n%s\n' "$buffer"
    if printf '%s\n' "$buffer" | grep -Eq '^[[:space:]]*#00[[:space:]]+pc ' &&
       printf '%s\n' "$buffer" | grep -Eq '^(Cause:|Abort message:)'; then
        exit 0
    fi
fi

# Some phones keep a text tombstone in the DropBox system service after
# logcat rotates. Only read entries from the possible dates of this crash.
first_day=${first_time%% *}
last_day=${last_time%% *}
days=$first_day
[ "$first_day" = "$last_day" ] || days="$days $last_day"
for day in $days; do
    saved=$(dumpsys -t 4 dropbox --print "$day" SYSTEM_TOMBSTONE 2>/dev/null | excerpt dropbox)
    if [ -n "$saved" ]; then
        [ "$saved" = "$buffer" ] || printf 'Android saved tombstone\n%s\n' "$saved"
        exit 0
    fi
done
[ -n "$buffer" ] || echo 'Android returned no matching crash details for this PID and time.'
