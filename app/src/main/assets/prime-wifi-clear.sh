# User-initiated sweep. Never force-stop or disable packages. Only consider
# eligible standalone app UIDs with running processes in the current user.
user_id=$(am get-current-user) || exit 1
case "$user_id" in ''|*[!0-9]*) exit 1 ;; esac
plan=$(room_packages quiet-plan "$user_id") || exit 1
live=$(ps -A -n -o UID) || exit 1
targets=$(printf '%s\n' "$live" "$plan" | awk '
  NF==1 && $1 ~ /^[0-9]+$/ { live[$1]=1; next }
  NF==3 && $3=="app" && ($1 in live) {print $2}
') || exit 1
available() { awk '/^MemAvailable:/ {print int($2/1024)}' /proc/meminfo; }
before=$(available) || exit 1
failed=0
for package in $targets; do
  # Android checks again at execution time and skips foreground processes.
  am kill --user "$user_id" "$package" >/dev/null 2>&1 || failed=1
done
sleep 1
after=$(available) || exit 1
printf 'Available RAM  %s → %s MiB\n' "$before" "$after"
[ "$failed" = 0 ] || echo 'Android skipped some apps.'
exit "$failed"
