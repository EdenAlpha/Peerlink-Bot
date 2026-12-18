"""Exercise the room cleanup shell with Android activity-manager responses."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import time
import unittest


ASSET = Path(__file__).resolve().parents[1] / "app/src/main/assets/prime-room-cleanup.sh"
SHELL = os.environ.get("PEERLINK_TEST_SHELL", "sh")


class PrimeRoomGuardTest(unittest.TestCase):
    def test_alert_packages_and_their_uid_aliases_never_enter_either_plan(self):
        selector = ASSET.with_name("prime-room-packages.sh")
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for name, program in {
                "settings": "echo null",
                "cmd": """case "$*" in
                  *SMS_EMERGENCY_CB_RECEIVED*) echo vendor.receiver/.Area ;;
                  *CellBroadcastService*) echo vendor.radio/.Service ;;
                  *) echo none ;;
                esac""",
                "pm": """case " $* " in
                  *" -3 "*) echo package:com.example.unrelated
                    echo package:com.google.android.cellbroadcastreceiver
                    echo package:vendor.radio ;;
                  *) cat <<'PACKAGES'
package:com.google.android.cellbroadcastreceiver uid:10420
package:com.android.cellbroadcastservice uid:10421
package:vendor.receiver uid:10422
package:vendor.shared uid:10422
package:vendor.radio uid:10423
package:com.example.unrelated uid:10424
package:com.vendor.emergency uid:1000
package:com.vendor.shared_warning uid:1000
package:android uid:1000
PACKAGES
                    ;;
                esac""",
            }.items():
                path = root / name
                path.write_text("#!/bin/sh\n" + program + "\n")
                path.chmod(0o700)
            for mode, expected in (("prepare", "com.example.unrelated"),
                                   ("quiet-plan", "10424 com.example.unrelated app")):
                out = subprocess.check_output([SHELL, "-c", '. "$1"; room_packages "$2" 0',
                                               "sh", str(selector), mode], text=True,
                                              env=dict(os.environ, PATH=f"{root}:{os.environ['PATH']}"))
                self.assertEqual(out.strip(), expected)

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
            result = subprocess.run([SHELL, str(ASSET), "guard", *args], env=env,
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
        (self.root / "sh").symlink_to(shutil.which(SHELL))
        self.id = "1795981361637-0123456789ab"
        self.work = self.root / f"peerlink-room-quiet-{self.id}"
        self.calls = self.root / "calls"
        self.calls.touch()
        self.env = dict(os.environ, PATH=f"{self.root}:{os.environ['PATH']}", GOOGLE_CLIENT="jp.konami.pesam",
                        WAIT_FOR_PLAN="0")
        for pid in (110, 201, 202, 203, 204, 205):
            self.stat(pid, pid)
            (self.root / f"proc/{pid}/oom_score_adj").write_text("500\n")
        (self.root / "proc/uptime").write_text("100.00 0\n")
        for uid, pid in ((10253, 201), (10400, 202), (10401, 203), (10111, 204), (10253, 205)):
            group = self.root / f"cgroup/uid_{uid}/pid_{pid}"
            group.mkdir(parents=True)
            (group / "cgroup.freeze").write_text("1\n" if pid == 205 else "0\n")
            (group / "cgroup.events").write_text("populated 1\nfrozen 0\n")
        self.command("ps", """cat <<'LIST'
UID PID PPID NAME
10253 201 1 com.zhiliaoapp.musically.go:worker
10400 202 1 com.example.quiet
10401 203 1 com.example.top
10111 204 1 com.google.android.gms
10253 205 1 com.zhiliaoapp.musically.go:cached
LIST
[ ! -f new-processes ] || cat new-processes
""")
        self.command("am", """printf '%s\n' "$*" >> calls
case "$*" in
  "get-uid-state 10401") echo '2 (TOP)' ;;
  "get-uid-state "*) echo '10 (SERVICE)' ;;
  "freeze 201") echo 1 > cgroup/uid_10253/pid_201/cgroup.freeze ;;
  "freeze 202") echo 1 > cgroup/uid_10400/pid_202/cgroup.freeze ;;
  "freeze 204"|"freeze 206"|"freeze 207"|"freeze 208"|"freeze 209")
    for group in cgroup/uid_*/pid_"$2"; do
      echo 1 > "$group/cgroup.freeze"
      printf 'populated 1\nfrozen 1\n' > "$group/cgroup.events"
    done
    ;;
  "unfreeze 201") echo 0 > cgroup/uid_10253/pid_201/cgroup.freeze ;;
  "unfreeze 202") echo 0 > cgroup/uid_10400/pid_202/cgroup.freeze ;;
  "unfreeze 204"|"unfreeze 206"|"unfreeze 207"|"unfreeze 208"|"unfreeze 209")
    for group in cgroup/uid_*/pid_"$2"; do echo 0 > "$group/cgroup.freeze"; done ;;
  *) exit 1 ;;
esac
""")
        self.command("dumpsys", """case "$4" in
  lru) [ ! -f lru ] || cat lru ;;
  processes) [ ! -f "owner-$5" ] || cat "owner-$5" ;;
  providers)
    echo 'ACTIVITY MANAGER CONTENT PROVIDERS (dumpsys activity providers)'
    [ ! -f "providers-$5" ] || cat "providers-$5" ;;
  services)
    echo 'ACTIVITY MANAGER SERVICES (dumpsys activity services)'
    if [ "$5" = com.google.android.gms ] && [ -n "$GOOGLE_CLIENT" ]; then
      echo "    example binding -> ProcessRecord{0 110:$GOOGLE_CLIENT/u0a69}"
    fi
    [ ! -f "bindings-$5" ] || cat "bindings-$5" ;;
esac
""")
        self.command("sleep", "exec /bin/sleep 0.03\n")
        script = ASSET.with_name("prime-room-quiet.sh").read_text()
        for original, target in (("/proc/", "proc/"), ("/sys/fs/cgroup/", "cgroup/"),
                                 ("/data/local/tmp/", "")):
            script = script.replace(original, f"{self.root}/{target}")
        # The engine and app PIDs are fixtures. The leased shell has a real PID.
        script = script.replace(f'  IFS= read -r row 2>/dev/null < "{self.root}/proc/$1/stat"',
                                f'  local stat_file="{self.root}/proc/$1/stat"\n'
                                f'  [ -d "{self.root}/proc/$1" ] || stat_file="/proc/$1/stat"\n'
                                '  IFS= read -r row 2>/dev/null < "$stat_file"', 1)
        self.script = self.root / "hold.sh"
        self.script.write_text("""room_packages() {
  if [ "$WAIT_FOR_PLAN" = 1 ]; then
    : > scan_started
    while [ ! -e resume_scan ]; do /bin/sleep 0.03; done
  fi
  printf '%s\n' '10253 com.zhiliaoapp.musically.go app' '10400 com.example.quiet app' \
    '10401 com.example.top app' '10111 com.google.android.gms google'
  if [ -f extra-plan ]; then cat extra-plan; fi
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
        path = self.work / "hold.sh"
        run = f"exec sh '{path}' {mode} {self.id} 110"
        if mode in ("start", "start-aggressive", "start-wifi", "start-wifi-network"):
            stage = (f"umask 077\nmkdir '{self.work}' || exit 1\n"
                     f"cat > '{path}' <<'PEERLINK_ROOM_HOLD'\n" + self.script.read_text() +
                     "\nPEERLINK_ROOM_HOLD\n")
            for name in ("package-freeze.sh", "selection.sh", "kickoff-controls"):
                if (self.root / name).exists():
                    stage += f"cp '{self.root/name}' '{self.work/name}' || exit 1\n"
            command = stage + run
        elif mode == "stop":
            command = f"[ ! -f '{path}' ] || {run}"
        else:
            command = f"[ -f '{path}' ] && {run}"
        command = f"( {command} ); result=$?; " + 'printf "\\n__PEERLINK_EXIT__=%s\\n" "$result"; exit "$result"'
        try:
            result = subprocess.run([SHELL, "-c", command], cwd=self.root, env=self.env,
                                    capture_output=True, text=True, timeout=5)
        except subprocess.TimeoutExpired:
            self.fail(f"Match pause {mode} kept the command pipe open")
        self.assertEqual(result.returncode, 0, result.stderr or result.stdout)
        return result

    def wait_for(self, condition):
        deadline = time.monotonic() + 4
        while not condition():
            if time.monotonic() >= deadline:
                report = self.work / "report"
                self.fail(self.calls.read_text() + (report.read_text() if report.exists() else ""))
            time.sleep(0.03)

    def start_hold(self):
        self.assertIn("worker launched", self.run_hold("start").stdout)
        self.wait_for(lambda: "freeze 202" in self.calls.read_text().splitlines())

    def test_wifi_network_only_does_not_pause_apps(self):
        self.env["WAIT_FOR_PLAN"] = "1"
        self.run_hold("start-wifi-network")
        self.wait_for(lambda: (self.work / "prepared").exists())
        self.run_hold("pre-kickoff")
        self.run_hold("renew-light")
        self.assertFalse((self.root / "scan_started").exists())
        self.run_hold("stop")
        self.assertEqual("", self.calls.read_text())
        self.assertFalse(self.work.exists())

    def test_wifi_protects_system_apps_and_restores_after_expiry(self):
        self.env["GOOGLE_CLIENT"] = ""
        (self.root / "extra-plan").write_text("10404 com.vendor.service system\n")
        (self.root / "new-processes").write_text("10404 206 1 com.vendor.service\n")
        self.stat(206, 206)
        (self.root / "proc/206/oom_score_adj").write_text("900\n")
        self.run_hold("start-wifi")
        self.wait_for(lambda: (self.work / "prepared").exists())
        self.run_hold("renew-light")
        (self.root / "proc/uptime").write_text("131.00 0\n")
        self.wait_for(lambda: not self.work.exists())
        calls = self.calls.read_text().splitlines()
        self.assertEqual([r for r in calls if r.startswith("freeze ")], ["freeze 201", "freeze 202"])
        self.assertEqual([r for r in calls if r.startswith("unfreeze ")], ["unfreeze 201", "unfreeze 202"])

    def test_wifi_clear_is_scoped_to_running_eligible_apps(self):
        self.command("am", """if [ "$*" = get-current-user ]; then echo 0
else echo "$*" >> calls; fi""")
        self.command("ps", "printf 'UID\\n10400\\n10401\\n10111\\n' \n")
        plan = """room_packages() {
          printf '%s\\n' '10400 com.example.other app' '10401 com.example.system system' \
            '10111 com.google.android.gms google' '10402 com.example.stopped app'
        }
        """
        run = subprocess.run([SHELL, "-c", plan + ASSET.with_name("prime-wifi-clear.sh").read_text()],
                             cwd=self.root, env=self.env, check=True, capture_output=True, text=True)
        self.assertIn("Available RAM", run.stdout)
        self.assertEqual(["kill --user 0 com.example.other"], self.calls.read_text().splitlines())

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

    def test_quiet_match_skips_inventories_but_still_detects_changes_and_stops(self):
        # Each simulated three-second alarm ends only when the test releases
        # it. Expiry and process-death checks must also run on skipped scans.
        self.command("sleep", """
if [ "$1" = 3 ]; then
  echo tick >> ticks
  while [ ! -e next ] && [ ! -e finish ]; do /bin/sleep 0.005; done
  rm -f next
else
  exec /bin/sleep 0.02
fi
""")
        self.addCleanup((self.root / "finish").touch)
        ps = self.root / "ps"
        ps.write_text(ps.read_text().replace("cat <<'LIST'", "echo scan >> scans\ncat <<'LIST'"))
        self.start_hold()
        def wait_tick(n):
            ticks = self.root / "ticks"
            self.wait_for(lambda: ticks.exists() and len(ticks.read_text().splitlines()) >= n)
        wait_tick(1)
        def advance(n):
            (self.root / "next").touch()
            wait_tick(n + 1)
        def scans():
            return len((self.root / "scans").read_text().splitlines())
        # Standard rooms still use one inventory per alarm.
        advance(1)
        first = scans()
        advance(2)
        self.assertEqual(scans() - first, 1)
        self.run_hold("renew-light")
        before = scans()
        for n in range(3, 10):
            advance(n)
        self.assertEqual(scans() - before, 3)
        self.new_process(10400, 206, "com.example.quiet:second")
        for n in range(10, 14):
            advance(n)
        self.assertIn("freeze 206", self.calls.read_text().splitlines())
        after = scans()
        advance(14)
        self.assertEqual(scans() - after, 1)
        self.stat(110, 999)
        (self.root / "next").touch()
        self.wait_for(lambda: "unfreeze 206" in self.calls.read_text().splitlines())
        self.wait_for(lambda: not self.work.exists())
        self.assertEqual(scans(), after + 1)

    def test_pauses_google_when_it_has_no_match_connection_and_thaws_it(self):
        self.env["GOOGLE_CLIENT"] = ""
        self.start_hold()
        self.wait_for(lambda: "pause confirmed for com.google.android.gms" in (self.work / "report").read_text())
        audit = self.run_hold("stop").stdout
        self.assertIn("pause check: background", audit)
        self.assertIn("pause confirmed for com.google.android.gms", audit)
        self.assertIn("unfreeze 204", self.calls.read_text().splitlines())

    def new_process(self, uid, pid, name, adj=500):
        self.stat(pid, pid)
        (self.root / f"proc/{pid}/oom_score_adj").write_text(f"{adj}\n")
        group = self.root / f"cgroup/uid_{uid}/pid_{pid}"
        group.mkdir(parents=True)
        (group / "cgroup.freeze").write_text("0\n")
        with (self.root / "new-processes").open("a") as table:
            table.write(f"{uid} {pid} 1 {name}\n")
        return group

    def test_catches_new_apps_without_pausing_google_when_the_game_is_a_client(self):
        self.start_hold()
        self.wait_for((self.work / "prepared").exists)
        self.new_process(10111, 207, "com.google.android.gms")
        self.new_process(10400, 206, "com.example.quiet")
        self.wait_for(lambda: "freeze 206" in self.calls.read_text())
        self.assertNotIn("freeze 207", self.calls.read_text())
        self.run_hold("stop")
        self.assertIn("unfreeze 206", self.calls.read_text())

    def test_pauses_a_restarted_google_process_once_and_allows_android_to_wake_it(self):
        self.env["GOOGLE_CLIENT"] = ""
        self.start_hold()
        self.wait_for((self.work / "prepared").exists)
        group = self.new_process(10111, 207, "com.google.android.gms")
        self.wait_for(lambda: "pause confirmed for com.google.android.gms (PID 207)" in (self.work / "report").read_text())
        (group / "cgroup.freeze").write_text("0\n")
        time.sleep(0.15)
        self.run_hold("stop")
        self.assertEqual(self.calls.read_text().splitlines().count("freeze 207"), 1)
        self.assertIn("unfreeze 207", self.calls.read_text())

    def test_rechecks_other_services_after_a_binding_ends_at_the_same_priority(self):
        (self.root / "extra-plan").write_text("10815 com.vendor.calendar system\n")
        binding = self.root / "bindings-com.vendor.calendar"
        binding.write_text("ConnectionRecord{client}\n")
        self.new_process(10815, 208, "com.vendor.calendar")
        self.start_hold()
        self.wait_for(lambda: "com.vendor.calendar pid=208 oomAdj=500 result=ineligible" in
                      (self.work / "report").read_text())
        self.assertNotIn("freeze 208", self.calls.read_text().splitlines())
        binding.unlink()
        self.wait_for(lambda: "pause confirmed for com.vendor.calendar" in (self.work / "report").read_text())
        self.run_hold("stop")
        self.assertIn("unfreeze 208", self.calls.read_text().splitlines())

    def test_finds_an_independently_owned_process_with_a_different_name(self):
        (self.root / "extra-plan").write_text("10815 com.vendor.package system\n")
        self.new_process(10815, 208, "com.other.runtime")
        self.start_hold()
        self.wait_for(lambda: "pause confirmed for com.other.runtime (PID 208)" in
                      (self.work / "report").read_text())
        self.run_hold("stop")
        self.assertIn("unfreeze 208", self.calls.read_text().splitlines())

    def test_does_not_assign_an_unknown_system_uid_process_to_one_package(self):
        (self.root / "extra-plan").write_text("1000 com.vendor.shared shared\n")
        self.new_process(1000, 208, "com.other.system", adj=950)
        self.start_hold()
        self.wait_for((self.work / "prepared").exists)
        time.sleep(0.1)
        self.run_hold("stop")
        self.assertNotIn("freeze 208", self.calls.read_text().splitlines())

    def test_retries_an_unconfirmed_request_after_backoff(self):
        self.start_hold()
        self.wait_for((self.work / "prepared").exists)
        am = self.root / "am"
        am.write_text(am.read_text().replace('case "$*" in', '''case "$*" in
  "freeze 208") if [ ! -e acknowledge ]; then exit 0; fi
    echo 1 > cgroup/uid_10400/pid_208/cgroup.freeze
    echo 'frozen 1' > cgroup/uid_10400/pid_208/cgroup.events ;;''', 1))
        group = self.new_process(10400, 208, "com.example.quiet:helper")
        self.wait_for(lambda: "freeze 208" in self.calls.read_text().splitlines())
        self.assertEqual(group.joinpath("cgroup.freeze").read_text(), "0\n")
        self.assertNotIn("208 208 com.example.quiet:helper", (self.work / "confirmed").read_text())
        (self.root / "acknowledge").touch()
        (self.root / "proc/uptime").write_text("116.00 0\n")
        self.wait_for(lambda: "208 208 com.example.quiet:helper" in (self.work / "confirmed").read_text())
        self.run_hold("stop")
        self.assertEqual(self.calls.read_text().splitlines().count("unfreeze 208"), 1)

    def test_repeated_unconfirmed_pauses_back_off_without_delaying_new_processes(self):
        self.start_hold()
        self.wait_for((self.work / "prepared").exists)
        am = self.root / "am"
        am.write_text(am.read_text().replace('case "$*" in', 'case "$*" in\n  "freeze 208") exit 0 ;;', 1))
        self.new_process(10400, 208, "com.example.quiet:helper")
        def attempts():
            return self.calls.read_text().splitlines().count("freeze 208")
        def uptime(seconds):
            next_clock = self.root / "proc/uptime.new"
            next_clock.write_text(f"{seconds}.00 0\n")
            next_clock.replace(self.root / "proc/uptime")
        self.wait_for(lambda: attempts() == 1)
        uptime(116)
        self.wait_for(lambda: attempts() == 2)
        self.run_hold("renew")
        # Beyond the old 15-second retry interval, the same process is
        # quiet. A newly launched process gets checked during that sweep.
        uptime(134)
        self.new_process(10400, 207, "com.example.quiet:new")
        self.wait_for(lambda: "freeze 207" in self.calls.read_text().splitlines())
        time.sleep(0.25)
        self.assertEqual(attempts(), 2)
        self.run_hold("renew")
        uptime(147)
        self.wait_for(lambda: attempts() == 3)
        # A changed priority makes the process eligible for a fresh check.
        (self.root / "proc/208/oom_score_adj").write_text("900\n")
        self.wait_for(lambda: attempts() == 4)
        self.run_hold("stop")

    def test_aggressive_play_holds_the_observed_processes_and_releases_on_engine_exit(self):
        self.env["GOOGLE_CLIENT"] = ""
        google_clients = self.root / "bindings-com.google.android.gms"
        google_clients.write_text("      -> ProcessRecord{abc 110:jp.konami.pesam/u0a69}\n")
        pkg = "com.transsion.aivoiceassistant"
        (self.root / "extra-plan").write_text(f"1000 {pkg} shared\n1000 com.vendor.other shared\n")
        store = self.root / "package-store"
        package_script = ASSET.with_name("prime-match-freeze.sh").read_text().replace(
            "/data/local/tmp/peerlink-match-freeze-v1", str(store)).replace("/proc/", str(self.root / "proc") + "/")
        (self.root / "package-freeze.sh").write_text(package_script)
        self.command("settings", '''case "$*" in
  "get global boot_count") echo 17 ;;
  "--user 0 get secure voice_interaction_service") echo com.transsion.aivoiceassistant/.Voice ;;
  *) exit 1 ;;
esac''')
        self.command("cmd", "exit 1")
        self.command("am", '''echo "$*" >> calls
case "$1" in
  help) echo 'freeze [--sticky]' ;;
  get-current-user) echo 0 ;;
  get-uid-state) echo '2 (TOP)' ;;
  freeze|unfreeze)
    pid=$2; [ "$pid" != --sticky ] || pid=$3
    if [ "$pid" = 204 ]; then
      # The phone acknowledged its request while this process kept running.
      if [ "$1" = freeze ] && [ ! -f google_can_pause ]; then exit 0; fi
      state=false; [ "$1" != freeze ] || state=true
      sed -i "s/isFrozen=[a-z]*/isFrozen=$state/" owner-com.google.android.gms
      exit 0
    fi
    for g in cgroup/uid_*/pid_"$pid" cgroup/apps/uid_*/pid_"$pid"; do
      [ -d "$g" ] || continue
      value=0; [ "$1" != freeze ] || value=1
      # This process wakes during promotion. Check that PeerLink clears
      # the sticky flag and verifies a fresh ordinary pause afterward.
      if [ "$pid" = 209 ] && [ "$2" = --sticky ] && [ ! -f raced ]; then
        touch raced; value=0
      fi
      echo "$value" > "$g/cgroup.freeze"
      echo "frozen $value" > "$g/cgroup.events"
    done ;;
  *) exit 1 ;;
esac''')
        processes = [(10111, 204, "com.google.android.gms", 100), (1000, 208, pkg, 100),
                     (1000, 209, pkg + ":voiceinteractionservice", 0),
                     (10111, 210, "com.google.android.gms:persistent", -800),
                     (1000, 211, "com.vendor.other", 0)]
        for uid, pid, name, priority in processes:
            if pid != 204:
                self.new_process(uid, pid, name)
            (self.root / f"proc/{pid}/oom_score_adj").write_text(f"{priority}\n")
            owner = name.split(":")[0]
            with (self.root / f"owner-{owner}").open("a") as f:
                f.write(f"  *APP* UID {uid} ProcessRecord{{abc {pid}:{name}/{uid}}}\n    packageList={{{owner}}}\n")
                if pid == 204:
                    f.write("    hasPendingCompaction=false isFreezeExempt=false isPendingFreeze=false isFrozen=false\n")
        # Android's framework reports this state even when the OEM hides the leaf.
        (self.root / "cgroup/uid_10111/pid_204/cgroup.freeze").unlink()
        # Exercise a vendor whose per-process freezer is mounted under apps/.
        alternate = self.root / "cgroup/apps/uid_1000"
        alternate.mkdir(parents=True)
        (self.root / "cgroup/uid_1000/pid_209").rename(alternate / "pid_209")
        (self.root / "proc/209/cgroup").write_text("0::/apps/uid_1000/pid_209\n")
        self.run_hold("start")
        self.wait_for((self.work / "prepared").exists)
        self.assertFalse(any(line.startswith("freeze") for line in self.calls.read_text().splitlines()))
        self.run_hold("playing")
        self.wait_for(lambda: "pid=204 oomAdj=100 result=google_dependency" in
                      (self.work / "report").read_text())
        self.assertNotIn("freeze 204", self.calls.read_text().splitlines())
        google_clients.unlink()
        self.wait_for(lambda: "com.google.android.gms pid=204 oomAdj=100 result=unconfirmed" in
                      (self.work / "report").read_text())
        self.assertNotIn("freeze --sticky 204", self.calls.read_text().splitlines())
        self.wait_for(lambda: "pid=209 oomAdj=0 result=sticky_unconfirmed" in (self.work / "report").read_text())
        calls = self.calls.read_text().splitlines()
        raced = calls.index("freeze --sticky 209")
        self.assertIn("freeze 209", calls[raced + 1:])
        # A first refusal is retried early, even before the old 15-second delay.
        (self.root / "google_can_pause").touch()
        (self.root / "proc/uptime").write_text("104.00 0\n")
        self.wait_for(lambda: "204 204 com.google.android.gms" in (self.work / "confirmed").read_text())
        self.assertEqual(self.calls.read_text().splitlines().count("freeze --sticky 209"), 1)
        (self.root / "proc/uptime").write_text("116.00 0\n")
        self.wait_for(lambda: len((self.work / "confirmed").read_text().splitlines()) == 3)
        # The main Google process can also restart in the middle of play.
        self.new_process(10111, 212, "com.google.android.gms", adj=0)
        self.wait_for(lambda: "212 212 com.google.android.gms" in (self.work / "confirmed").read_text())
        (self.root / "proc/110/stat").unlink()
        self.wait_for(lambda: not self.work.exists())
        calls = self.calls.read_text().splitlines()
        held = {"204", "208", "209", "212"}
        self.assertEqual({c.split()[-1] for c in calls if c.startswith("freeze --sticky")}, held)
        for pid in held:
            self.assertLess(calls.index("freeze " + pid), calls.index("freeze --sticky " + pid))
        self.assertEqual({c.split()[-1] for c in calls if c.startswith("unfreeze")}, held)
        self.assertIn("isFrozen=false", (self.root / "owner-com.google.android.gms").read_text())
        self.assertFalse(list(store.glob("pid.*")))

    def test_checks_individual_service_state_for_new_system_uid_processes(self):
        (self.root / "extra-plan").write_text("1000 com.vendor.late shared\n1000 com.vendor.bound shared\n")
        self.start_hold()
        self.wait_for((self.work / "prepared").exists)
        (self.root / "lru").write_text(
            "  # 0: vis TOP LCMNF 110:com.peerlink.app:botengine/u0a319\n"
            "  # 1: svc SVC ------ 208:com.vendor.late/1000\n"
            "  # 2: svc SVC ------ 209:com.vendor.bound/1000\n"
        )
        for pid, pkg in ((208, "com.vendor.late"), (209, "com.vendor.bound")):
            (self.root / f"owner-{pkg}").write_text(
                f"  *APP* UID 1000 ProcessRecord{{abc {pid}:{pkg}/1000}}\n"
                f"    packageList={{{pkg}}}\n"
            )
        (self.root / "bindings-com.vendor.bound").write_text("ConnectionRecord{abc}\n")
        self.new_process(1000, 209, "com.vendor.bound")
        self.new_process(1000, 208, "com.vendor.late")
        self.wait_for(lambda: "pause confirmed for com.vendor.late" in (self.work / "report").read_text())
        self.run_hold("stop")
        calls = self.calls.read_text().splitlines()
        self.assertIn("unfreeze 208", calls)
        self.assertNotIn("freeze 209", calls)
        self.assertNotIn("get-uid-state 1000", calls)

    def test_checks_live_system_processes_and_proves_ownership_for_system_uid(self):
        packages = [
            (10812, 211, "com.vendor.cache", "CEM", 900, "system"),
            (10813, 212, "com.vendor.unbound", "SVC", 500, "system"),
            (10814, 213, "com.vendor.bound", "SVC", 500, "system"),
            (10815, 214, "com.vendor.provider", "SVC", 500, "system"),
            (1000, 215, "com.vendor.voice:helper", "CEM", 950, "shared"),
            (1000, 216, "com.vendor.mixed", "CEM", 950, "shared"),
            (1000, 217, "com.vendor.persistent", "CEM", 950, "shared"),
            (10816, 218, "com.vendor.visible", "TOP", 0, "system"),
            (10817, 219, "com.vendor.noaccess", "CEM", 950, "system"),
            (1000, 220, "com.vendor.sync:worker", "SVC", 500, "shared"),
            (1000, 221, "com.vendor.dependency", "SVC", 500, "shared"),
        ]
        lru = self.root / "lru"
        lru.write_text("  # 0: vis TOP LCMNF 110:com.peerlink.app:botengine/u0a319\n")
        with (self.root / "extra-plan").open("w") as plan:
            for uid, pid, name, state, adj, kind in packages:
                pkg = name.split(":")[0]
                plan.write(f"{uid} {pkg} {kind}\n")
                self.stat(pid, pid)
                if pid != 219:
                    (self.root / f"proc/{pid}/oom_score_adj").write_text(f"{adj}\n")
                group = self.root / f"cgroup/uid_{uid}/pid_{pid}"
                group.mkdir(parents=True)
                (group / "cgroup.freeze").write_text("0\n")
                (group / "cgroup.events").write_text("populated 1\nfrozen 0\n")
                previous = ", android" if pid == 216 else ""
                label = "*PERS*" if pid == 217 else "*APP*"
                (self.root / f"owner-{pkg}").write_text(
                    f"  {label} UID {uid} ProcessRecord{{abc {pid}:{name}/{uid}}}\n"
                    f"    packageList={{{pkg}{previous}}}\n")
        (self.root / "bindings-com.vendor.dependency").write_text("ConnectionRecord{abc}\n")
        (self.root / "bindings-com.vendor.bound").write_text("ConnectionRecord{abc}\n")
        (self.root / "providers-com.vendor.provider").write_text(
            "  * ContentProviderRecord{abc u0 com.vendor.provider/.Provider}\n"
            "    Connections:\n      -> ProcessRecord{a}\n")
        self.command("am", """printf '%s\\n' "$*" >> calls
case "$1" in
  freeze|unfreeze)
    for group in cgroup/uid_*/pid_"$2"; do
      [ "$1" = unfreeze ] && value=0 || value=1
      echo "$value" > "$group/cgroup.freeze"
      printf 'populated 1\\nfrozen %s\\n' "$value" > "$group/cgroup.events"
    done ;;
  *) exit 1 ;;
esac
""")
        with lru.open("a") as table:
            for uid, pid, name, state, _, _ in packages:
                printed_uid = str(uid) if uid < 10000 else f"u0a{uid-10000}"
                table.write(f"  #{pid}: cch {state} ------ {pid}:{name}/{printed_uid}\n")
        self.run_hold("start")
        self.wait_for(lambda: "pause confirmed for com.vendor.voice:helper" in (self.work / "report").read_text())
        self.run_hold("stop")
        calls = self.calls.read_text().splitlines()
        expected = {"211", "212", "215", "220"}
        self.assertEqual({line.split()[1] for line in calls if line.startswith("freeze ")}, expected)
        self.assertEqual({line.split()[1] for line in calls if line.startswith("unfreeze ")}, expected)
        self.assertFalse(any(line.startswith("get-uid-state") for line in calls))

    def test_match_hold_leaves_packages_enabled_and_restores_on_engine_death(self):
        package_script = ASSET.with_name("prime-match-freeze.sh").read_text().replace(
            "/data/local/tmp/peerlink-match-freeze-v1", str(self.root / "package-store")).replace(
            "/proc/", str(self.root / "proc") + "/")
        (self.root / "package-freeze.sh").write_text(package_script)
        (self.root / "selection.sh").write_text('''room_packages() {
          echo "plan $1" >> calls
          [ "$1" = quiet-plan ] && echo '10253 com.zhiliaoapp.musically.go app'
        }''')
        boot = self.root / "proc/sys/kernel/random/boot_id"
        boot.parent.mkdir(parents=True)
        boot.write_text("test-boot\n")
        self.command("pm", 'echo "unexpected pm $*" >> calls; exit 1')
        self.command("cmd", "exit 1")
        self.run_hold("start")
        self.wait_for((self.work / "prepared").exists)
        self.assertTrue((self.root / "package-store/pid.201").exists())
        self.assertIn("prepared", self.run_hold("renew").stdout)
        self.assertEqual(self.calls.read_text().count("plan quiet-plan"), 1)
        (self.root / "proc/110/stat").unlink()
        self.wait_for(lambda: not self.work.exists())
        self.assertNotIn("unexpected pm", self.calls.read_text())
        self.assertFalse((self.root / "package-store/pid.201").exists())
        self.assertIn("unfreeze 201", self.calls.read_text())

    def test_aggressive_mode_holds_optional_system_helpers_and_restores_on_engine_death(self):
        store = self.root / "package-store"
        package_script = ASSET.with_name("prime-match-freeze.sh").read_text().replace(
            "/data/local/tmp/peerlink-match-freeze-v1", str(store)).replace(
            "/proc/", str(self.root / "proc") + "/")
        (self.root / "package-freeze.sh").write_text(package_script)
        (self.root / "selection.sh").write_text('''room_packages() {
  printf '%s\\n' '10400 com.example.late app' '10401 com.example.visible app' \\
    '10402 com.example.helper app' '10406 com.vendor.newhelper system' \\
    '10407 com.vendor.privileged system' '10408 com.vendor.connected system' \\
    '10409 com.vendor.off system' \\
    '10404 com.example.bound app' '10405 com.android.core system' \\
    '10111 com.google.android.gms google' '1000 com.transsion.aivoiceassistant shared'
}''')
        (self.root / "helper-state").write_text("1\n")
        (self.root / "vendor-state").write_text("0\n")
        for uid, pid, name in (
            (10402, 220, "com.example.helper"),
            (10404, 221, "com.example.bound"),
            (10406, 222, "com.vendor.newhelper.runtime"),
            (10407, 223, "com.vendor.privileged"),
            (10408, 224, "com.vendor.connected"),
        ):
            self.new_process(uid, pid, name, adj=100)
        (self.root / "providers-com.vendor.newhelper").write_text(
            "  * ContentProviderRecord{abc u0 com.android.settings/.Settings}\n"
            "    Connections:\n      -> ProcessRecord{system}\n")
        (self.root / "providers-com.vendor.connected").write_text(
            "  * ContentProviderRecord{abc u0 com.vendor.connected/.Provider}\n"
            "    Connections:\n      -> ProcessRecord{game}\n")
        (self.root / "bindings-com.example.bound").write_text("ConnectionRecord{bound}\n")
        (self.root / "bindings-com.vendor.newhelper").write_text(
            "  Last ANR service:\n"
            "ServiceRecord{dead u0 jp.konami.pesam/.OldService}\n"
            "      ConnectionRecord{old}\n\n"
            "  User 0 active services:\n"
            "  * ServiceRecord{live u0 com.vendor.newhelper/.Worker}\n"
            "      * Client AppBindRecord{abc ProcessRecord{abc 222:com.vendor.newhelper.runtime/u0a406}}\n"
            "        ConnectionRecord{a1b2 u0 CR com.vendor.newhelper/.Worker:@aabb}\n"
            "  Connection bindings to services:\n"
            "  * ConnectionRecord{a1b2 u0 CR com.vendor.newhelper/.Worker:@aabb}\n")
        (self.root / "assistant-service").write_text("com.transsion.aivoiceassistant/.Voice\n")
        (self.root / "assistant-choice").write_text("com.transsion.aivoiceassistant/.Choose\n")
        self.command("settings", '''case "$*" in
  "get global boot_count") echo 17 ;;
  "--user 0 get secure assistant") cat assistant-choice ;;
  "--user 0 get secure voice_interaction_service") cat assistant-service ;;
  "--user 0 put secure voice_interaction_service "*)
    printf 'voice %s\\n' "$6" >> calls
    printf '%s\\n' "$6" > assistant-service ;;
  *) exit 1 ;;
esac''')
        self.command("cmd", '''if [ "$1 $2" = 'package query-activities' ]; then
  case "$*" in
    *' -p '*) ;;
    *) printf '%s\\n' 'com.example.visible/.Home' 'com.android.core/.Settings'; exit 0 ;;
  esac
  for pkg; do :; done
  if [ "$pkg" = com.example.visible ]; then echo 'com.example.visible/.Home'
  else echo 'No activities found'; fi
  exit 0
fi
[ "$1 $3 $4 $5 $6" = 'appops --user 0 com.example.late RUN_ANY_IN_BACKGROUND' ] || exit 1
case "$2" in
  get) if [ -f late ]; then echo "RUN_ANY_IN_BACKGROUND: $(cat late); time=+1s"
         else printf 'No operations.\\nDefault mode: allow\\n'; fi ;;
  set) printf 'appops %s %s\\n' "$5" "$7" >> calls
       printf '%s\\n' "$7" > late ;;
  *) exit 1 ;;
esac''')
        self.command("pm", '''case "$*" in
  'list packages -s -U --user 0'|'list packages -U --user 0')
    printf '%s\\n' 'package:com.example.late uid:10400' 'package:com.example.visible uid:10401' \\
      'package:com.example.helper uid:10402' 'package:com.example.bound uid:10404' \\
      'package:com.android.core uid:10405' ;;
  'disable-user --user 0 com.example.helper')
    echo 3 > helper-state
    echo 'Package com.example.helper new state: disabled-user' ;;
  'enable --user 0 com.example.helper')
    echo 1 > helper-state
    echo 'Package com.example.helper new state: enabled' ;;
  'disable-user --user 0 com.vendor.newhelper')
    echo 3 > vendor-state
    echo 'Package com.vendor.newhelper new state: disabled-user' ;;
  'default-state --user 0 com.vendor.newhelper')
    echo 0 > vendor-state
    echo 'Package com.vendor.newhelper new state: default' ;;
  'disable-user --user 0 com.example.late') exit 1 ;;
  *) echo "unexpected pm $*" >> calls; exit 1 ;;
esac''')
        dumpsys = self.root / "dumpsys"
        dumpsys.write_text(dumpsys.read_text().replace('case "$4" in', '''case "$4" in
  packages|com.example.*|com.vendor.*|com.google.android.gms)
    echo "$4" >> package-queries
    echo Packages:
    echo '  Package [com.peerlink.app] (0):'
    echo '    User 0: installed=true enabled=0'
    echo '  Package [com.example.helper] (0):'
    echo "    User 0: installed=true enabled=$(cat helper-state)"
    echo '  Package [com.vendor.newhelper] (0):'
    echo "    User 0: installed=true enabled=$(cat vendor-state)"
    echo '  Package [com.vendor.privileged] (0):'
    echo '    privatePkgFlags=[ PRIVILEGED ]'
    echo '    User 0: installed=true enabled=0'
    echo '  Package [com.vendor.connected] (0):'
    echo '    User 0: installed=true enabled=0'
    echo '  Package [com.vendor.off] (0):'
    echo '    User 0: installed=true enabled=0'
    for app in late visible bound; do
      echo "  Package [com.example.$app] (0):"
      echo '    User 0: installed=true enabled=0'
    done
    ;;''', 1))
        self.command("am", '''case "$1" in
  help) echo 'freeze [--sticky]' ;;
  get-current-user) echo 0 ;;
  unfreeze) exit 0 ;;
  *) exit 1 ;;
esac''')
        self.run_hold("start-aggressive")
        self.wait_for((self.work / "prepared").exists)
        report = (self.work / "report").read_text()
        self.assertNotIn("packages", (self.root / "package-queries").read_text().splitlines())
        self.assertIn("system software disabled=2 backgroundRestricted=1 unverified=0", report)
        self.assertIn("com.example.visible reason=launcher_or_unknown", report)
        self.assertIn("com.example.bound reason=services_bound", report)
        self.assertIn("com.vendor.connected reason=provider_in_use_or_unknown", report)
        self.assertIn("com.vendor.privileged reason=privileged", report)
        self.assertNotIn("com.vendor.off", report)
        self.assertEqual((self.root / "late").read_text().strip(), "ignore")
        self.assertEqual((self.root / "helper-state").read_text().strip(), "3")
        self.assertEqual((self.root / "vendor-state").read_text().strip(), "3")
        self.assertTrue((self.root / "assistant-service").read_text().strip())
        self.run_hold("playing")
        self.wait_for(lambda: "binding cleared" in (self.work / "report").read_text())
        self.assertEqual((self.root / "assistant-service").read_text().strip(), "")
        self.new_process(10400, 219, "com.example.late")
        self.assertEqual((self.root / "late").read_text().strip(), "ignore")
        (self.root / "proc/110/stat").unlink()
        self.wait_for(lambda: not self.work.exists())
        self.assertEqual((self.root / "late").read_text().strip(), "default")
        self.assertEqual((self.root / "helper-state").read_text().strip(), "1")
        self.assertEqual((self.root / "vendor-state").read_text().strip(), "0")
        self.assertEqual((self.root / "assistant-service").read_text().strip(), "com.transsion.aivoiceassistant/.Voice")
        self.assertFalse(list(store.glob("background.*")))
        self.assertFalse((store / "voice").exists())
        calls = self.calls.read_text()
        self.assertNotIn("unexpected pm ", calls)
        self.assertEqual([line for line in calls.splitlines() if line.startswith("appops ")],
                         ["appops com.example.late ignore", "appops com.example.late default"])

    def test_package_hold_leaves_state_alone_if_setup_window_ends_during_dependency_check(self):
        self.work.mkdir()
        (self.work / "live").write_text("10406 222 1 com.vendor.helper.runtime 120000\n")
        (self.work / "plan").write_text("10406 com.vendor.helper system\n")
        self.command("am", "echo 0")
        self.command("cmd", "echo 'No activities found'")
        asset = ASSET.with_name("prime-match-freeze.sh").read_text().replace("/proc/", str(self.root / "proc") + "/")
        script = self.root / "setup-window.sh"
        script.write_text(asset + """
active() { return 0; }
secure_voice_setting() { echo null; }
package_states() { echo 'com.vendor.helper 0 0 0'; }
service_clients() {
  case "$1:$2" in 'com.vendor.helper:10406') ;; *) return 1 ;; esac
  if [ "$WINDOW" = kickoff ]; then : > "$work/playing"
  else echo '111.00 0' > proc/uptime; fi
  echo background
}
providers_idle() { echo 'provider queried' >> calls; }
set_package_state() { echo 'package changed' >> calls; }
work="$1"
freeze_store=store
mkdir -p "$freeze_store"
hold_optional_system_work
""")
        for state in ("deadline", "kickoff"):
            with self.subTest(state=state):
                (self.root / "proc/uptime").write_text("100.00 0\n")
                result = subprocess.run([SHELL, str(script), str(self.work)], cwd=self.root,
                                        env=dict(self.env, WINDOW=state), capture_output=True, text=True, timeout=5)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("checked=1 runningCandidates=1 windowEnded=1", result.stdout)
                self.assertEqual(self.calls.read_text(), "")
                self.assertFalse(list((self.root / "store").glob("pkg.*")))

    def test_play_services_hold_allows_game_service_binding_and_checks_hard_dependencies(self):
        store = self.root / "package-store"
        package_script = ASSET.with_name("prime-match-freeze.sh").read_text().replace(
            "/data/local/tmp/peerlink-match-freeze-v1", str(store)).replace("/proc/", str(self.root / "proc") + "/")
        (self.root / "package-freeze.sh").write_text(package_script)
        (self.root / "selection.sh").write_text('''room_packages() {
  echo "10111 com.google.android.gms $(cat google-kind)"
}
''')
        (self.root / "kickoff-controls").touch()
        self.new_process(10569, 230, "jp.konami.pesam", adj=0)
        (self.root / "google-state").write_text("0\n")
        (self.root / "service-details").write_text("    service details\n" * 10000)
        self.command("ps", '''echo 'UID PID PPID NAME RSS'
if [ "$(cat google-kind)" = google-shared ]; then echo '10111 231 1 com.example.sibling 4096'; fi
if [ "$(cat google-state)" = 0 ]; then echo '10111 204 1 com.google.android.gms.runtime 4096'; fi
cat new-processes
''')
        self.command("am", 'case "$1" in get-current-user) echo 0 ;; *) exit 1 ;; esac')
        self.command("cmd", "[ \"$1 $2\" = 'package query-activities' ] || exit 1\necho 'No activities found'")
        self.command("settings", 'case "$*" in "get global boot_count") echo 17 ;; *) echo null ;; esac')
        self.command("pm", '''case "$*" in
  'list packages -U --user 0 jp.konami.pesam') echo 'package:jp.konami.pesam uid:10569' ;;
  'disable-user --user 0 com.google.android.gms')
    echo 3 > google-state; echo 'Package com.google.android.gms new state: disabled-user' ;;
  'default-state --user 0 com.google.android.gms')
    echo 0 > google-state; echo 'Package com.google.android.gms new state: default' ;;
  *) exit 1 ;;
esac''')
        self.command("dumpsys", '''case "$3 $4 $5" in
  'package packages '|'package com.google.android.gms ')
    echo 'Packages:'
    echo '  Package [com.peerlink.app] (0):'
    echo '    User 0: installed=true enabled=0'
    echo '  Package [com.google.android.gms] (0):'
    echo "    User 0: installed=true enabled=$(cat google-state)" ;;
  'activity processes jp.konami.pesam')
    echo '  *APP* UID 10569 ProcessRecord{a1 230:jp.konami.pesam/u0a569}'
    [ ! -f package-dependencies ] || cat package-dependencies ;;
  'activity services com.google.android.gms')
    echo 'ACTIVITY MANAGER SERVICES (dumpsys activity services)'
    echo '  User 0 active services:'
    echo '  * ServiceRecord{a2 u0 com.google.android.gms/.Worker}'
    cat service-details
    echo '      * Client AppBindRecord{a3 ProcessRecord{b1 204:com.google.android.gms.runtime/u0a111}}'
    echo '        ConnectionRecord{a4 u0 CR com.google.android.gms/.Worker:@a6}'
    [ ! -f sibling-binding ] || cat sibling-binding
    echo '      * Client AppBindRecord{a3 ProcessRecord{a1 230:jp.konami.pesam/u0a569}}'
    echo '        ConnectionRecord{a4 u0 CR com.google.android.gms/.Worker:@a5}' ;;
  'activity processes com.google.android.gms')
    echo 'ACTIVITY MANAGER RUNNING PROCESSES (dumpsys activity processes)'
    if [ "$(cat google-state)" = 0 ]; then
      echo '  *APP* UID 10111 ProcessRecord{b1 204:com.google.android.gms.runtime/u0a111}'
      echo "    packageList={$(cat google-packages)}"
    fi ;;
  'activity providers com.google.android.gms')
    echo 'ACTIVITY MANAGER CONTENT PROVIDERS (dumpsys activity providers)'
    [ ! -f providers ] || cat providers ;;
  *) exit 1 ;;
esac''')
        scenarios = (
            ("package", "google", "Android lists eFootball as a package dependent"),
            ("provider", "google-shared", "reason=provider_in_use_or_unknown"),
            ("cohosted", "google-shared", "it hosts another package in the same process"),
            ("sibling", "google-shared", "reason=services_bound"),
            ("service", "google", "Match package hold readback: com.google.android.gms processesRemaining=0"),
            ("service", "google-shared", "Match package hold readback: com.google.android.gms processesRemaining=0"),
        )
        for index, (case, kind, expected) in enumerate(scenarios):
            with self.subTest(case=case, kind=kind):
                self.id = f"1795981361637-0123456789{index:02x}"
                self.work = self.root / f"peerlink-room-quiet-{self.id}"
                (self.root / "google-kind").write_text(kind + "\n")
                packages = "com.google.android.gms"
                if case == "cohosted":
                    packages += ", com.example.sibling"
                (self.root / "google-packages").write_text(packages + "\n")
                if case == "package":
                    (self.root / "package-dependencies").write_text("    packageDependencies={other, com.google.android.gms}\n")
                if case == "provider":
                    (self.root / "providers").write_text(
                        "  * ContentProviderRecord{abc u0 com.google.android.gms/.Provider}\n"
                        "    Connections:\n      -> 230:jp.konami.pesam/u0a569 s1/1 u0/0\n")
                if case == "sibling":
                    (self.root / "sibling-binding").write_text(
                        "      * Client AppBindRecord{a3 ProcessRecord{b2 231:com.example.sibling/u0a111}}\n"
                        "        ConnectionRecord{a4 u0 CR com.google.android.gms/.Worker:@a7}\n")
                self.run_hold("start-aggressive")
                self.wait_for((self.work / "prepared").exists)
                self.assertEqual((self.root / "google-state").read_text().strip(), "0")
                self.run_hold("pre-kickoff")
                self.wait_for(lambda: expected in (self.work / "report").read_text())
                if case == "service":
                    self.assertEqual((self.root / "google-state").read_text().strip(), "3")
                    if kind == "google-shared":
                        (self.root / "proc/230/stat").unlink()
                        self.wait_for(lambda: not self.work.exists())
                    else:
                        self.run_hold("stop")
                else:
                    self.run_hold("stop")
                    self.wait_for(lambda: not self.work.exists())
                self.assertEqual((self.root / "google-state").read_text().strip(), "0")
                (self.root / "package-dependencies").unlink(missing_ok=True)
                (self.root / "providers").unlink(missing_ok=True)
                (self.root / "sibling-binding").unlink(missing_ok=True)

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
  -3) printf '%s\\n' 'package:com.example.other' 'package:com.peerlink.app.enginetest' \
       'package:com.peerlink.app.preview.enginetest' ;;
  -U)
    echo "package:com.peerlink.app uid:$PEERLINK_UID"
    echo 'package:com.peerlink.app.enginetest uid:10821'
    echo 'package:com.peerlink.app.preview.enginetest uid:10822'
    echo 'package:jp.konami.pesam uid:10569'
    echo 'package:com.instagram.android uid:10240'
    echo 'package:com.google.android.gms uid:10111'
    echo 'package:com.example.other uid:10717'
    echo 'package:com.vendor.unlisted uid:10812'
    echo 'package:com.transsion.aivoiceassistant uid:1000'
    echo 'package:android uid:1000'
    echo 'package:com.vendor.daemon uid:1001'
    echo 'package:com.otherprofile.tool uid:110812'
    ;;
  *) exit 1 ;;
esac
""")
        self.command("cmd", "echo 'No components found'\n")
        self.command("settings", "echo null\n")
        expected = {"10111 com.google.android.gms google", "10717 com.example.other app",
                    "10812 com.vendor.unlisted system", "1000 com.transsion.aivoiceassistant shared"}
        for peerlink_uid, candidates in (("10319", expected | {"10240 com.instagram.android app"}),
                                         ("10240", expected)):
            with self.subTest(peerlink_uid=peerlink_uid):
                plan = subprocess.run([SHELL, str(ASSET), "quiet-plan"], cwd=self.root,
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
            result = subprocess.run([SHELL, str(ASSET.with_name("prime-system-reclaim.sh"))],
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
