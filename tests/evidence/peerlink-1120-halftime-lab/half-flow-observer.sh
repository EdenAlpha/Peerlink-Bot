set -euo pipefail
work=/tmp/peerlink-state-observer
cat > "$work/half-flow-observer.js" <<'JS'
'use strict';
let armed=false;
function arm() {
  if (armed) return;
  const m=Process.findModuleByName('libUE4.so');
  if (!m) return;
  const base=m.base;
  try {
    const match=base.add(0xa7eec10).readPointer();
    if (match.isNull() || match.add(0x138).readU8()!==21) return;
    armed=true;
    const counts=new Map();
    Interceptor.attach(base.add(0x8461a38),{
      onEnter(args) {
        try {
          const p=base.add(0xa7eec10).readPointer();
          if (p.isNull() || p.add(0x138).readU8()!==21) return;
          const id=args[1].toUInt32();
          if (id<0x1050000 || id>0x10501ff) return;
          const caller=this.returnAddress.sub(base).toString();
          const key=id.toString(16)+':'+caller;
          const n=(counts.get(key)||0)+1; counts.set(key,n);
          if (n<=4 || n%300===0) send({kind:'half-enqueue',event:id,caller,occurrence:n});
        } catch (_) {}
      }
    });
    Interceptor.attach(base.add(0x6bf9944),{
      onEnter(args) {
        try {
          const p=base.add(0xa7eec10).readPointer();
          if (p.isNull() || p.add(0x138).readU8()!==21 || args[1].isNull()) return;
          const scene=args[1].readCString(128);
          if (scene && scene.startsWith('Match/')) send({kind:'half-route',scene,caller:this.returnAddress.sub(base).toString()});
        } catch (_) {}
      }
    });
    send({kind:'half-flow-armed'});
  } catch (_) {}
}
setInterval(arm,200);
arm();
JS
cat > "$work/half-flow-observer.py" <<'PY'
import json
import pathlib
import time
import frida
dev=frida.get_device_manager().add_remote_device('127.0.0.1:27042')
src=pathlib.Path('/tmp/peerlink-state-observer/half-flow-observer.js').read_text()
names={'PeerLink','com.peerlink.app.enginetest','com.peerlink.app.enginetest:botengine'}
sessions={}
print('Half flow observer ready.',flush=True)
end=time.monotonic()+480
while time.monotonic()<end:
 for proc in dev.enumerate_processes():
  if proc.name not in names or proc.pid in sessions: continue
  try:
   session=dev.attach(proc.pid)
   script=session.create_script(src)
   def message(value,data,name=proc.name):
    if value.get('type')=='send':
     print(json.dumps({'process':name,**value['payload']},sort_keys=True),flush=True)
    elif value.get('type')=='error':
     print(json.dumps({'process':name,'kind':'error','message':value.get('description','')}),flush=True)
   script.on('message',message)
   script.load()
   sessions[proc.pid]=(session,script)
   print(json.dumps({'process':proc.name,'kind':'watching'}),flush=True)
  except (frida.ProcessNotFoundError,frida.InvalidOperationError): pass
 time.sleep(.5)
PY
nohup env PYTHONPATH="$work/python" python3 -u "$work/half-flow-observer.py" > "$work/half-flow-observer.log" 2>&1 </dev/null &
echo 'Passive halftime-flow observer started.'
