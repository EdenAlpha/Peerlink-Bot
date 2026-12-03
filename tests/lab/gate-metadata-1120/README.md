# Gate metadata observer for the disposable 11.2 lab

The observer waits for the signed ARM64 engine's normal login writer and reports one record with `client_version` and `legacy_keyword_equal`. It verifies the GNU build ID, both callers' full instruction windows, their frame setup, and the original conversion function. Frida executes the original conversion through its function-entry trampoline. The observer leaves the conversion arguments and result intact.

The controller verifies the supplied ELF SHA-256 and requires the application identifier and PID to agree on the authorized local Frida connection. The comparison covers the effective bytes the stock C-string conversion consumes. A comparison value of `false` says the observed bytes differ from the legacy reference for the reported version.

## Input for the lab controller

Use `run_with_legacy_reference.py` to derive the legacy comparison from the existing public codec template and pass only its length and digest to the observer through a private anonymous pipe. The built-in comparison supports `6.1.1` and `6.2.0`; other numeric versions are still reported with an unavailable comparison. The underlying keyword is never printed or written to a file.

The runner takes `--disposable-profile`, the authorized loopback Frida `--port`, the stock guest `--pid`, and the verified host copy `--elf`. The optional `--timeout` is 20 seconds by default and can be set up to 60. An optional `--ready-file` receives a fixed readiness marker after attachment. Invoke the underlying runner without a reference pipe to read only the public version without reading keyword bytes. It prints the result only when both call sites are observed in the same login. Any valid three-component numeric version without a legacy reference is reported with `legacy_keyword_equal` set to `null`. Exit status 2 indicates input, image, or observer setup failure. Exit status 3 indicates that the run produced no valid result. The runner does not start or interact with the app's UI.

## Offline verification

```sh
node --check gate_observer.js
node test_gate_observer.js /path/to/verified/libUE4-11.2.0.so
PYTHONDONTWRITEBYTECODE=1 python -m unittest -v test_gate_runner test_legacy_reference
```

The tests exercise equality and mismatch with synthetic values, pairing the two fields, output filtering, and rejection of altered build and instruction checks against the signed host ELF. Runtime attachment and timing require an authorized disposable lab session and have not been tested here.
