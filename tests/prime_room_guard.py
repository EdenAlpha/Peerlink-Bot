"""Exercise the room cleanup shell with Android activity-manager responses."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import time
import unittest


ASSET = Path(__file__).resolve().parents[1] / "app/src/main/assets/prime-room-cleanup.sh"


class PrimeRoomGuardTest(unittest.TestCase):
    def run_guard(self, game="2 (TOP)", peerlink="4 (FGS)", sweep_exit=0,
                  args=("10001", "10002")):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            am = root / "am"
            am.write_text("""#!/bin/sh
printf '%s\\n' "$*" >> "$CALLS"
case "$*" in
  "get-uid-state 10001") printf '%s\\n' "$GAME" ;;
  "get-uid-state 10002") printf '%s\\n' "$PEERLINK" ;;
  "kill-all") exit "$SWEEP_EXIT" ;;
  *) exit 9 ;;
esac
""")
            am.chmod(0o700)
            calls = root / "calls"
            calls.touch()
            env = dict(os.environ, PATH=f"{root}:{os.environ['PATH']}", GAME=game,
                       PEERLINK=peerlink, SWEEP_EXIT=str(sweep_exit), CALLS=str(calls))
            result = subprocess.run(["sh", str(ASSET), "guard", *args], env=env,
                                    capture_output=True, text=True, check=False)
            return result, calls.read_text().splitlines()

    def test_active_game_and_bot_use_only_android_cached_process_selection(self):
        result, calls = self.run_guard()
        self.assertEqual(calls, ["get-uid-state 10001", "get-uid-state 10002", "kill-all"])
        self.assertEqual(result.returncode, 0)
        self.assertIn("Android cached-app sweep requested", result.stdout)

    def test_cached_missing_or_unrecognized_state_skips_sweep(self):
        for game, peerlink in [("19 (CACHED_EMPTY)", "4 (FGS)"), ("2 (TOP)", "20 (NONE)"),
                               ("unknown", "4 (FGS)")]:
            with self.subTest(game=game, peerlink=peerlink):
                result, calls = self.run_guard(game=game, peerlink=peerlink)
                self.assertEqual(result.returncode, 0)
                self.assertNotIn("kill-all", calls)
                self.assertIn("skipped", result.stdout)

    def test_invalid_uid_and_rejected_requests_never_report_success(self):
        invalid, calls = self.run_guard(args=("", "10002"))
        self.assertNotEqual(invalid.returncode, 0)
        self.assertEqual(calls, [])
        rejected, calls = self.run_guard(sweep_exit=13)
        self.assertEqual(rejected.returncode, 13)
        self.assertIn("kill-all", calls)
        self.assertNotIn("sweep requested", rejected.stdout)


class PrimeRoomQuietTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.id = "1795981361637-0123456789ab"
        self.work = self.root / f"peerlink-room-quiet-{self.id}"
        self.calls = self.root / "calls"
        self.calls.touch()
        self.env = dict(os.environ, PATH=f"{self.root}:{os.environ['PATH']}", GOOGLE_CLIENT="jp.konami.pesam",
                        WAIT_FOR_PLAN="0")
        for pid in (110, 201, 202, 203, 204, 205):
            self.stat(pid, pid)
        (self.root / "proc/uptime").write_text("100.00 0\n")
        for uid, pid in ((10253, 201), (10400, 202), (10401, 203), (10111, 204), (10253, 205)):
            group = self.root / f"cgroup/uid_{uid}/pid_{pid}"
            group.mkdir(parents=True)
            (group / "cgroup.freeze").write_text("1\n" if pid == 205 else "0\n")
            (group / "cgroup.events").write_text("populated 1\nfrozen 0\n")
        self.command("ps", """cat <<'LIST'
UID PID NAME
10253 201 com.zhiliaoapp.musically.go:worker
10400 202 com.example.quiet
10401 203 com.example.top
10111 204 com.google.android.gms
10253 205 com.zhiliaoapp.musically.go:cached
LIST
""")
        self.command("am", """printf '%s\n' "$*" >> calls
case "$*" in
  "get-uid-state 10401") echo '2 (TOP)' ;;
  "get-uid-state "*) echo '10 (SERVICE)' ;;
  "freeze 201") echo 1 > cgroup/uid_10253/pid_201/cgroup.freeze ;;
  "freeze 202") echo 1 > cgroup/uid_10400/pid_202/cgroup.freeze ;;
  "freeze 204")
    echo 1 > cgroup/uid_10111/pid_204/cgroup.freeze
    printf 'populated 1\nfrozen 1\n' > cgroup/uid_10111/pid_204/cgroup.events
    ;;
  "unfreeze 201") echo 0 > cgroup/uid_10253/pid_201/cgroup.freeze ;;
  "unfreeze 202") echo 0 > cgroup/uid_10400/pid_202/cgroup.freeze ;;
  "unfreeze 204") echo 0 > cgroup/uid_10111/pid_204/cgroup.freeze ;;
  *) exit 1 ;;
esac
""")
        self.command("dumpsys", """echo 'ACTIVITY MANAGER SERVICES (dumpsys activity services)'
if [ -n "$GOOGLE_CLIENT" ]; then
  echo "    example binding -> ProcessRecord{0 110:$GOOGLE_CLIENT/u0a69}"
fi
""")
        self.command("sleep", "exec /bin/sleep 0.03\n")
        script = ASSET.with_name("prime-room-quiet.sh").read_text()
        for original, target in (("/proc/", "proc/"), ("/sys/fs/cgroup/", "cgroup/"),
                                 ("/data/local/tmp/", "")):
            script = script.replace(original, f"{self.root}/{target}")
        self.script = self.root / "hold.sh"
        self.script.write_text("""match_quiet_candidates() {
  if [ "$WAIT_FOR_PLAN" = 1 ]; then
    : > scan_started
    while [ ! -e resume_scan ]; do /bin/sleep 0.03; done
  fi
  printf '%s\n' '10253 com.zhiliaoapp.musically.go' '10400 com.example.quiet' \
    '10401 com.example.top' '10111 com.google.android.gms'
}
""" + script)
        self.addCleanup(self.run_hold, "stop")

    def command(self, name, script):
        path = self.root / name
        path.write_text("#!/bin/sh\n" + script)
        path.chmod(0o700)

    def stat(self, pid, start):
        path = self.root / "proc" / str(pid) / "stat"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"{pid} (app name) S {'0 ' * 18}{start} 0\n")

    def run_hold(self, mode):
        command = (f"( set -- {mode} {self.id} 110\n" + self.script.read_text()
                   + '\n); result=$?; printf "\\n__PEERLINK_EXIT__=%s\\n" "$result"; exit "$result"')
        return subprocess.run(["sh", "-c", command], cwd=self.root, env=self.env,
                              capture_output=True, text=True, timeout=5, check=True)

    def wait_for(self, condition):
        deadline = time.monotonic() + 4
        while not condition():
            if time.monotonic() >= deadline:
                self.fail(self.calls.read_text())
            time.sleep(0.03)

    def start_hold(self):
        self.assertIn("worker launched", self.run_hold("start").stdout)
        self.wait_for(lambda: "freeze 202" in self.calls.read_text().splitlines())

    def test_thaws_only_held_processes_with_the_same_identity(self):
        self.start_hold()
        self.wait_for(lambda: "pause check: match_connected" in (self.work / "report").read_text())
        self.stat(202, 20000)
        self.run_hold("stop")
        calls = self.calls.read_text().splitlines()
        self.assertEqual([row for row in calls if row.startswith("freeze ")],
                         ["freeze 201", "freeze 202"])
        self.assertEqual([row for row in calls if row.startswith("unfreeze ")],
                         ["unfreeze 201"])
        self.assertFalse(self.work.exists())

    def test_pauses_google_when_it_has_no_match_connection_and_thaws_it(self):
        self.env["GOOGLE_CLIENT"] = ""
        self.start_hold()
        self.wait_for(lambda: "pause confirmed for com.google.android.gms" in (self.work / "report").read_text())
        audit = self.run_hold("stop").stdout
        self.assertIn("pause check: background", audit)
        self.assertIn("pause confirmed for com.google.android.gms", audit)
        self.assertIn("unfreeze 204", self.calls.read_text().splitlines())

    def test_start_acknowledges_even_while_android_package_lookup_is_blocked(self):
        self.env["WAIT_FOR_PLAN"] = "1"
        gate = self.root / "resume_scan"
        try:
            start = self.run_hold("start")
            self.assertIn("__PEERLINK_EXIT__=0", start.stdout)
            self.wait_for((self.root / "scan_started").exists)
            self.assertEqual(self.calls.read_text(), "")
            self.run_hold("renew")
        finally:
            gate.touch()
        self.wait_for(lambda: "freeze 202" in self.calls.read_text().splitlines())

    def test_stopping_while_a_package_lookup_is_blocked_prevents_any_pause(self):
        self.env["WAIT_FOR_PLAN"] = "1"
        gate = self.root / "resume_scan"
        try:
            self.run_hold("start")
            self.wait_for((self.root / "scan_started").exists)
            self.assertIn("release requested", self.run_hold("stop").stdout)
        finally:
            gate.touch()
        self.wait_for(lambda: not self.work.exists())
        self.assertEqual(self.calls.read_text(), "")

    def test_quiet_plan_includes_preinstalled_instagram_unless_its_uid_is_protected(self):
        self.command("am", '[ "$*" = "get-current-user" ] && echo 0\n')
        self.command("pm", """case "$3" in
  -3) echo 'package:com.example.other' ;;
  -U)
    echo "package:com.peerlink.app uid:$PEERLINK_UID"
    echo 'package:jp.konami.pesam uid:10569'
    echo 'package:com.instagram.android uid:10240'
    echo 'package:com.google.android.gms uid:10111'
    echo 'package:com.example.other uid:10717'
    ;;
  *) exit 1 ;;
esac
""")
        self.command("cmd", "echo 'No components found'\n")
        self.command("settings", "echo null\n")
        expected = {"10111 com.google.android.gms", "10717 com.example.other"}
        for peerlink_uid, candidates in (("10319", expected | {"10240 com.instagram.android"}),
                                         ("10240", expected)):
            with self.subTest(peerlink_uid=peerlink_uid):
                plan = subprocess.run(["sh", str(ASSET), "quiet-plan"], cwd=self.root,
                                      env=dict(self.env, PEERLINK_UID=peerlink_uid),
                                      capture_output=True, text=True, timeout=5, check=True)
                self.assertEqual(set(plan.stdout.splitlines()), candidates)

    def test_releases_apps_when_the_lease_expires(self):
        self.start_hold()
        self.run_hold("renew")
        (self.root / "proc/uptime").write_text("131.00 0\n")
        self.wait_for(lambda: not self.work.exists())
        self.assertIn("unfreeze 201", self.calls.read_text().splitlines())
        self.assertIn("unfreeze 202", self.calls.read_text().splitlines())

    def test_releases_apps_when_the_bot_process_exits(self):
        self.start_hold()
        (self.root / "proc/110/stat").unlink()
        self.wait_for(lambda: not self.work.exists())
        self.assertIn("unfreeze 201", self.calls.read_text().splitlines())
        self.assertIn("unfreeze 202", self.calls.read_text().splitlines())


class SystemReclaimTest(unittest.TestCase):
    def run_reclaim(self, before_count, after_count, enabled=True, status=0):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            def program(name, body):
                path = root / name
                path.write_text("#!/bin/sh\n" + body)
                path.chmod(0o700)

            (root / "ram").write_text("1100\n1150\n1140\n")
            (root / "counts").write_text(f"{before_count}\n{after_count}\n")
            program("dumpsys", """read -r count < counts
sed -i '1d' counts
echo "  use_compaction=$ENABLED"
echo ' System Compaction Memory Stats'
echo "    Compactions Performed: $count"
""")
            program("am", """echo "$*" >> calls
if [ "$STATUS" != 0 ]; then echo 'Permission denied'; fi
exit "$STATUS"
""")
            program("sleep", 'echo "$*" >> sleeps\n')
            program("awk", """if [ "$2" = /proc/meminfo ]; then
  head -1 ram
  sed -i '1d' ram
else
  exec "$REAL_AWK" "$@"
fi
""")
            env = dict(os.environ, PATH=f"{root}:{os.environ['PATH']}", REAL_AWK=shutil.which("awk"),
                       ENABLED=str(enabled).lower(), STATUS=str(status))
            result = subprocess.run(["sh", str(ASSET.with_name("prime-system-reclaim.sh"))],
                                    cwd=root, env=env, capture_output=True, text=True, check=False)
            calls = (root / "calls").read_text().splitlines() if (root / "calls").exists() else []
            return result, calls

    def test_measures_actual_available_ram_with_a_counter_increment(self):
        result, calls = self.run_reclaim(7, 8)
        self.assertEqual(result.returncode, 0)
        self.assertEqual(calls, ["compact system"])
        self.assertIn("from 7 to 8", result.stdout)
        self.assertIn("1140 MiB (+40 MiB)", result.stdout)

    def test_device_disables_or_silently_skips_system_compaction(self):
        disabled, calls = self.run_reclaim(0, 0, enabled=False)
        self.assertEqual(calls, [])
        self.assertIn("switched off", disabled.stdout)
        skipped, _ = self.run_reclaim(0, 0)
        self.assertIn("no new system compaction", skipped.stdout)
        self.assertIn("+40 MiB", skipped.stdout)

    def test_handles_missing_counters_and_an_android_rejection(self):
        unverified, _ = self.run_reclaim("missing", "missing")
        self.assertIn("did not expose a counter", unverified.stdout)
        rejected, _ = self.run_reclaim(0, 0, status=1)
        self.assertNotEqual(rejected.returncode, 0)
        self.assertIn("Permission denied", rejected.stdout)
        self.assertNotIn("After 10 seconds", rejected.stdout)


if __name__ == "__main__":
    unittest.main()
