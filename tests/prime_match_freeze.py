"""Exercise package, native-work and crash restoration using Android command fixtures."""
import os
from pathlib import Path
import time
import subprocess
import tempfile
import unittest

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
SHELL = os.environ.get("PEERLINK_TEST_SHELL", "sh")


class MatchFreezeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.env = dict(os.environ, PATH=f"{self.root}:{os.environ['PATH']}")
        self.store = self.root / "store"
        self.work = self.root / "work"
        self.work.mkdir()
        self.calls = self.root / "calls"
        self.calls.touch()
        self.states = self.root / "states"
        self.states.mkdir()
        for name, state in (("default", 0), ("enabled", 1), ("off", 3), ("denied", 0),
                            ("persistent", 0), ("required", 0), ("manifestoff", 0)):
            (self.states / f"test.{name}").write_text(str(state))
        self.sh = self.root / "holder"
        data = (ASSETS / "prime-match-freeze.sh").read_text().replace(
            "/data/local/tmp/peerlink-match-freeze-v1", str(self.store))
        self.sh.write_text(data + '''
work="$PWD/work"
active() { [ ! -e stopped ]; }
room_packages() {
  for file in states/test.*; do printf '%s %s\\n' "${file##*/}" 10141; done
}
case "$1" in
 start) lock_freeze_store && restore_freeze_store && hold_packages ;;
 recover) recover_match_freeze ;;
 owns) lock_freeze_store || exit 1; : > busy; read -r value ;;
esac
''')
        self.cmd("am", '''if [ "$1" = get-current-user ]; then echo 0; else echo "$*" >> calls; fi''')
        self.cmd("ps", '''printf 'UID PID NAME\\n10141 889 native_media_helper\\n1000 1707 system_server\\n' ''')
        self.cmd("dumpsys", '''[ "$*" = "-t 12 package packages" ] || exit 1
[ ! -f no_dump ] || exit 1
echo Packages:
echo '  Package [com.peerlink.app] (0):'
echo '    User 0: installed=true enabled=0'
for f in states/*; do
  pkg=${f##*/}
  echo "  Package [$pkg] (0):"
  case "$pkg" in
    test.persistent) echo '    pkgFlags=[ SYSTEM PERSISTENT ]' ;;
    test.required) echo '    privateFlags=[ REQUIRED_FOR_SYSTEM_USER ]' ;;
  esac
  echo "    User 0: installed=true enabled=$(cat "$f")"
  echo '    User 10: installed=true enabled=1'
done
echo 'Hidden system packages:'
echo '  Package [test.off] (old):'
echo '    User 0: installed=true enabled=0'
''')
        self.cmd("pm", '''case "$1" in
 list) for f in states/*; do [ "${f##*/}" = test.manifestoff ] || echo "package:${f##*/}"; done ;;
 bg-dexopt-job)
   echo "$*" >> calls
   case "$2" in --disable) rm -f scheduled ;; --enable) touch scheduled ;; *) exit 1 ;; esac ;;
 *)
   [ "$2 $3" = "--user 0" ] && [ -f "states/$4" ] || exit 1
   echo "$1 $4" >> calls
   case "$1" in
     disable-user) [ "$4" != test.denied ] || { echo 'Permission denied'; exit 0; }; state=3; result=disabled-user ;;
     default-state) [ ! -f refuse_restore ] || exit 1; state=0; result=default ;;
     enable) state=1; result=enabled ;;
     *) exit 1 ;;
   esac
   echo "$state" > "states/$4"
   echo "Package $4 new state: $result" ;;
esac''')
        self.cmd("cmd", '''[ "$*" = "jobscheduler get-job-state -u 0 android 27873780" ] && [ -f scheduled ]''')

    def cmd(self, name, body):
        file = self.root / name
        file.write_text("#!/bin/sh\n" + body + "\n")
        file.chmod(0o700)

    def call(self, mode, ok=True):
        r = subprocess.run([SHELL, str(self.sh), mode], cwd=self.root, env=self.env,
                           capture_output=True, text=True, timeout=12)
        if ok:
            self.assertEqual(r.returncode, 0, r.stderr or r.stdout)
        return r

    def state(self, name):
        return int((self.states / f"test.{name}").read_text())

    def test_one_hold_uses_package_state_and_native_group_and_restores_exact_states(self):
        (self.root / "scheduled").touch()
        result = self.call("start")
        self.assertIn("Android confirmed 2, unconfirmed 1", result.stdout)
        self.assertEqual([self.state(k) for k in ("default", "enabled", "off", "persistent", "required", "manifestoff")],
                         [3, 3, 3, 0, 0, 0])
        self.assertFalse((self.root / "scheduled").exists())
        self.assertIn("stop-app --user 0 test.", self.calls.read_text())
        self.assertNotIn("system_server", self.calls.read_text())
        result = self.call("recover")
        self.assertIn("Package states restored: 2", result.stdout)
        self.assertTrue((self.root / "scheduled").exists())
        self.assertEqual([self.state(k) for k in ("default", "enabled", "off")], [0, 1, 3])
        before = self.calls.read_text()
        self.call("recover")
        self.assertEqual(self.calls.read_text(), before)

    def test_preserves_user_changes_and_retries_failed_restore(self):
        self.call("start")
        (self.states / "test.enabled").write_text("0")
        (self.root / "refuse_restore").touch()
        self.assertNotEqual(self.call("recover", ok=False).returncode, 0)
        self.assertTrue((self.store / "pkg.0.test.default").exists())
        self.assertEqual(self.state("enabled"), 0)
        (self.root / "refuse_restore").unlink()
        self.call("recover")
        self.assertEqual(self.state("default"), 0)
        self.assertNotIn("bg-dexopt-job", self.calls.read_text())

    def test_unreadable_package_state_keeps_restore_record(self):
        self.call("start")
        (self.root / "no_dump").touch()
        self.assertNotEqual(self.call("recover", ok=False).returncode, 0)
        self.assertTrue((self.store / "pkg.0.test.enabled").exists())

    def test_native_batch_jobs_use_boot_and_start_identity_for_release(self):
        proc = self.root / "proc"
        boot = proc / "sys/kernel/random/boot_id"
        boot.parent.mkdir(parents=True)
        boot.write_text("test-boot\n")

        def task(pid, start, policy=3, state="R"):
            file = proc / str(pid) / "stat"
            file.parent.mkdir(exist_ok=True)
            fields = ["0"] * 40
            fields[0], fields[19], fields[38] = state, str(start), str(policy)
            file.write_text(f"{pid} (test native) " + " ".join(fields) + "\n")

        for pid in (500, 501, 502, 503, 504, 505):
            task(pid, pid, policy=0 if pid == 503 else 3, state="T" if pid == 504 else "R")
        self.cmd("ps", """cat <<'ROWS'
UID PID PPID NAME
2000 500 1 peerlink_prime
2000 501 500 offline
2000 502 1 offline
2000 503 1 normal
2000 504 1 stopped
1000 505 1 system_server
ROWS""")
        helpers = """
boot_id=test-boot
start_ticks() { IFS= read -r row < "/proc/$1/stat" || return 1; set -- ${row##*) }; process_start=${20}; }
kill() { printf '%s %s\\n' "$1" "$2" >> calls; }
"""
        text = self.sh.read_text().replace('case "$1" in\n start)', helpers + 'case "$1" in\n native) lock_freeze_store && hold_native_jobs ;;\n start)')
        self.sh.write_text(text.replace('/proc/', str(proc) + '/'))
        self.call("native")
        self.assertEqual(self.calls.read_text().splitlines(), ["-STOP 502"])
        task(502, 999)
        self.call("recover")
        self.assertEqual(self.calls.read_text().splitlines(), ["-STOP 502"])
        self.call("native")
        self.call("recover")
        self.assertEqual(self.calls.read_text().splitlines()[-2:], ["-STOP 502", "-CONT 502"])

    def test_package_selection_handles_preinstalled_apps_and_preserves_shared_and_role_owners(self):
        self.cmd("pm", """case "$3" in
          -3) echo package:test.game; echo package:test.sms; echo package:test.ime; echo package:test.adm ;;
          -U) printf 'package:%s\\n' 'test.game uid:10001' 'test.sms uid:10002' 'test.ime uid:10003' \\
             'test.adm uid:10004' 'com.vendor.weather uid:10005' 'com.vendor.native uid:10006' \\
             'com.vendor.core uid:1000' 'android uid:1000' 'com.peerlink.app uid:10007'
             ;;
        esac""")
        self.cmd("dumpsys", "printf 'Known Packages:\\n  System:\\n    android\\n'")
        self.cmd("cmd", """case "$*" in
          *query-activities*) echo com.vendor.weather/.Weather; echo com.vendor.core/.Home ;;
          *DEVICE_ADMIN_ENABLED*) echo test.adm/.Admin ;;
          *get-role-holders*SMS) echo 'test.sms;test.other' ;;
        esac""")
        self.cmd("settings", """case "$*" in *enabled_input_methods*) echo 'test.ime/.IME' ;; *) echo null ;; esac""")
        plan = subprocess.run([SHELL, "-c", '. "$1"; room_packages freeze-plan 0', "sh",
                               str(ASSETS / "prime-room-packages.sh")], cwd=self.root, env=self.env,
                              capture_output=True, text=True, check=True)
        self.assertEqual(set(plan.stdout.splitlines()), {"test.game 10001 private", "com.vendor.weather 10005 private", "com.vendor.core 1000 shared"})

    def test_recovery_does_not_thaw_another_active_match(self):
        self.call("start")
        with subprocess.Popen([SHELL, str(self.sh), "owns"], cwd=self.root, env=self.env,
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              text=True) as owner:
            for _ in range(100):
                if (self.root / "busy").exists():
                    break
                time.sleep(0.01)
            self.assertTrue((self.root / "busy").exists())
            self.assertIn("busy", self.call("recover").stdout)
            self.assertEqual(self.state("default"), 3)
            owner.communicate("\n", timeout=3)
        self.call("recover")
        self.assertEqual(self.state("default"), 0)


if __name__ == "__main__":
    unittest.main()
