"""Run the read-only observer on a forwarded, disposable stock-game lab."""
from argparse import ArgumentParser
import json
from pathlib import Path
import subprocess
from threading import Event

PACKAGE = "jp.konami.pesam"
SUMMARY_KEYS = (
    "selected", "roster", "invalidSelected", "duplicateSelected",
    "missingRoster", "duplicateRoster", "valid", "wrongCount",
    "outOfBounds", "unreadableBank",
)
ONE_FIELD = {"observer_ready", "unsupported_engine", "observer_failed", "unreadable_response"}
TERMINAL = {"unsupported_engine", "observer_failed", "unreadable_response", "squad_shape"}
STATUS = {"failed", "empty", "squad_unavailable", "other"}


def record(event):
    print(json.dumps(event, separators=(",", ":")), flush=True)


def filtered_message(message, binary):
    if type(message) is not dict:
        return None
    payload = message.get("payload")
    if binary is not None or message.get("type") != "send" or type(payload) is not dict:
        return None
    event = payload.get("event")
    keys = set(payload)
    if type(event) is not str:
        return None
    if event in ONE_FIELD and keys == {"event"}:
        return {"event": event}
    if event == "parser_status" and keys == {"event", "status"}:
        status = payload.get("status")
        if type(status) is str and status in STATUS:
            return {"event": event, "status": status}
    if event == "squad_shape" and keys == {"event", *SUMMARY_KEYS}:
        data = {"event": event}
        for key in SUMMARY_KEYS:
            value = payload[key]
            limit = 4096 if key == "roster" else 40
            if type(value) is not int or not 0 <= value <= limit:
                return None
            data[key] = value
        if sum(data[key] for key in SUMMARY_KEYS[2:]) == data["selected"]:
            return data
    return None


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("--disposable-profile", action="store_true", required=True,
                        help="Confirm this is the isolated test profile with no imported user account.")
    parser.add_argument("--port", type=int, default=27042)
    parser.add_argument("--adb-device", default="127.0.0.1:15557")
    parser.add_argument("--timeout", type=int, default=120)
    args = parser.parse_args()
    if not 1 <= args.port <= 65535 or not 1 <= args.timeout <= 600:
        parser.error("Port or timeout out of range.")

    done = Event()
    finished = None

    def receive(message, binary):
        nonlocal finished
        event = filtered_message(message, binary)
        if event is None:
            event = {"event": "observer_failed"}
        if done.is_set():
            return
        record(event)
        if event["event"] in TERMINAL:
            finished = event["event"]
            done.set()

    def detached(_reason, _crash):
        nonlocal finished
        if not done.is_set():
            finished = "observer_detached"
            record({"event": finished})
            done.set()

    try:
        import frida
        device = frida.get_device_manager().add_remote_device(f"127.0.0.1:{args.port}")
        process_id = int(subprocess.check_output(
            ["adb", "-s", args.adb_device, "shell", "pidof", "-s", PACKAGE],
            text=True, timeout=5).strip())
        if not any(process.pid == process_id for process in device.enumerate_processes()):
            raise RuntimeError()
        session = device.attach(process_id)
    except Exception:
        record({"event": "observer_unavailable"})
        return 1

    try:
        session.on("detached", detached)
        source = Path(__file__).with_name("stock-squad-shape-1120.js").read_text(encoding="utf-8")
        script = session.create_script(source)
        script.on("message", receive)
        script.load()
        if not done.wait(args.timeout):
            record({"event": "observer_timeout"})
            return 2
        return 0 if finished == "squad_shape" else 1
    except Exception:
        record({"event": "observer_failed"})
        return 1
    finally:
        done.set()
        try:
            session.detach()
        except Exception:
            pass


if __name__ == "__main__":
    raise SystemExit(main())
