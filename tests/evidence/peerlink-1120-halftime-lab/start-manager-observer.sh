set -euo pipefail
work=/tmp/peerlink-state-observer
for pid in $(pgrep -f '^python3 -u /tmp/peerlink-state-observer/restart-manager[.]py$' || true); do kill "$pid"; done
cat > "$work/restart-manager.js" <<'JS'
'use strict';
let sawHalf=false, previous='', lastAt=0;
setInterval(() => {
 try {
  const mod=Process.findModuleByName('libUE4.so'); if(!mod) return;
  const base=mod.base, m=base.add(0xa7eec10).readPointer(); if(m.isNull())return;
  const phase=m.add(0x138).readU8(); if(phase===21)sawHalf=true;
  if(!sawHalf || (phase!==21 && phase!==23 && phase!==17)) return;
  const manager=base.add(0xa8591c0).readPointer();
  let managerState=-1, actorPresent=false;
  if(!manager.isNull()) {
   const range=Process.findRangeByAddress(manager);
   if(range && range.protection.indexOf('r')>=0 && manager.add(0x5a0).compare(range.base.add(range.size))<=0) {
    managerState=manager.add(0x59c).readS32(); actorPresent=!manager.add(0x70).readPointer().isNull();
   }
  }
  const value={kind:'restart-manager',phase,present:!manager.isNull(),managerState,actorPresent};
  const key=JSON.stringify(value),now=Date.now();
  if(key!==previous || now-lastAt>=3000){send(value);previous=key;lastAt=now;}
 } catch (_) {}
},500);
JS
cat > "$work/restart-manager.py" <<'PY'
import json,pathlib,time
import frida
d=frida.get_device_manager().add_remote_device('127.0.0.1:27042')
s=pathlib.Path('/tmp/peerlink-state-observer/restart-manager.js').read_text()
names={'PeerLink','PeerLink Test','com.peerlink.app.enginetest','com.peerlink.app.enginetest:botengine'}
sessions={};print('Manager observer ready.',flush=True);end=time.monotonic()+900
while time.monotonic()<end:
 for p in d.enumerate_processes():
  if p.pid in sessions or p.name not in names:continue
  try:
   session=d.attach(p.pid);script=session.create_script(s)
   def callback(msg,data,pid=p.pid):
    if msg.get('type')=='send':print(json.dumps({'pid':pid,**msg['payload']}),flush=True)
    elif msg.get('type')=='error':print(json.dumps({'pid':pid,'kind':'error','message':msg.get('description')}),flush=True)
   script.on('message',callback);script.load();sessions[p.pid]=(session,script)
  except (frida.ProcessNotFoundError,frida.InvalidOperationError):pass
 time.sleep(.5)
PY
nohup env PYTHONPATH="$work/python" python3 -u "$work/restart-manager.py" > "$work/restart-manager.log" 2>&1 </dev/null &
echo 'Started read-only manager observation.'
