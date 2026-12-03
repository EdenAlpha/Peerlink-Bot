# eFootball 11.2 squad shape observer

Use only on the disposable Android lab profile set up through the signed game's normal UI. It needs the lab's existing authorized Frida connection and a running `jp.konami.pesam` process. This setup does not need a KONAMI account transfer. The observer verifies the ARM64 engine's GNU build ID and exact parser prologue before installing its single observation point.

Copy `stock-squad-shape-1120.js` and `run-stock-squad-shape-1120.py` into the same directory on the lab controller. With the lab Frida service already forwarded to the controller's local port, run this on the controller.

```sh
python3 run-stock-squad-shape-1120.py --disposable-profile --adb-device SERIAL --port 27042 --timeout 120
```

Wait for `observer_ready`. Open the disposable profile's own Game Plan using the normal game UI, with no friendly room, other user profile, or opponent open. The observer only reports the exact squad parser if the game calls it. Opening Game Plan is a candidate trigger. A timeout alone provides no evidence about the server response. The observer neither sends requests nor proves whether the parser's target equals the active account. The diagnostic record is deliberately labeled `squad_shape`.

On a successful parse it reports ten counters. For the selected roster to pass the parameter shape check, `selected` must be 11–40 and equal `valid`. The other selected-outcome counts must be zero. `roster` counts all rows in the top-level roster rather than counting only selected cards. A valid selected card has one matching roster row and exactly 149 values within the signed engine's per-field bounds.

The controller filters every message again before writing JSON. It keeps only fixed status names and bounded counters. Identifiers are compared inside the observed process and never emitted. No raw response, bytes or parameter values are exported. The observer exits after its first `NOERR` shape result or a terminal error. Formation, tactics, ownership and a complete DTO encode or live match need separate verification.

The two scripts can be checked offline without connecting to a phone.

```sh
node --check stock-squad-shape-1120.js
node test-stock-squad-shape-1120.js /path/to/libUE4-11.2.0.so
python3 -m py_compile run-stock-squad-shape-1120.py
```
