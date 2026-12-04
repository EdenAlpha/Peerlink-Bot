set -euo pipefail
work=/tmp/peerlink-state-observer
for pid in $(pgrep -f '^python3 -u /tmp/peerlink-state-observer/resume-event-observer[.]py$' || true); do kill "$pid"; done
cat > "$work/resume-event-observer.js" <<'JS'
'use strict';
let armed=false;
function arm() {
 if (armed) return;
 const mod=Process.findModuleByName('libUE4.so');
 if (!mod) return;
 const base=mod.base, events=new Map();
 function match() { return base.add(0xa7eec10).readPointer(); }
 function ph(m) { return m.add(0x138).readU8(); }
 Interceptor.attach(base.add(0x6bd5370), {
  onEnter(args) {
   try {
    const m=match(); if (m.isNull() || !args[0].equals(m) || args[2].isNull()) return;
    this.event=args[2].readU32(); events.set(this.threadId,this.event);
   } catch (_) {}
  },
  onLeave() { if(this.event!==undefined) events.delete(this.threadId); }
 });
 for (const [offset,index] of [[0x8461a38,1],[0x6abb160,1],[0x6abb1c8,1],[0x6acb6f8,2],[0x6acdd60,2]]) {
  Interceptor.attach(base.add(offset), {
   onEnter(args) {
    try {
     const event=args[index].toUInt32();
     let embedded=0;
     if(event===0x1060001) {
      const payloadIndex=(offset===0x6abb160 || offset===0x6abb1c8) ? 2 : ((offset===0x6acb6f8) ? 3 : -1);
      if(payloadIndex>=0 && !args[payloadIndex].isNull() && args[payloadIndex+1].toUInt32()>=4) embedded=args[payloadIndex].readU32();
     }
     if(![0x1050023,0x1050024].includes(event) && ![0x1050023,0x1050024].includes(embedded)) return;
     const m=match(), phase=m.isNull() ? -1 : ph(m);
     const stack=Thread.backtrace(this.context,Backtracer.ACCURATE).slice(0,10).map(a => {
      const owner=Process.findModuleByAddress(a);
      return owner && owner.name===mod.name ? a.sub(base).toString() : null;
     });
     send({kind:'resume-event-sender',event,embedded,phase,site:'0x'+offset.toString(16),caller:this.returnAddress.sub(base).toString(),stack});
    } catch (_) {}
   }
  });
 }
 for (const [offset,kind] of [[0x6b9e238,'resume-ready'],[0x6b9e1fc,'resume-wait-start'],[0x6b9b180,'resume-wait-flag']]) {
  Interceptor.attach(base.add(offset), {
   onEnter(args) {
    try {
     const m=match(); if(m.isNull() || !args[0].equals(m)) return;
     this.data={kind,phase:ph(m),event:events.get(this.threadId),argument:args[1].toInt32(),caller:this.returnAddress.sub(base).toString()};
    } catch (_) {}
   },
   onLeave() { if(this.data) send(this.data); }
  });
 }
 armed=true; send({kind:'resume-event-observer-armed'});
}
setInterval(arm,250); arm();
JS
cat > "$work/resume-event-observer.py" <<'PY'
import json, pathlib, time
import frida
device=frida.get_device_manager().add_remote_device('127.0.0.1:27042')
source=pathlib.Path('/tmp/peerlink-state-observer/resume-event-observer.js').read_text()
names={'PeerLink','PeerLink Test','com.peerlink.app.enginetest','com.peerlink.app.enginetest:botengine'}
sessions={}
print('Resume event observer ready.',flush=True)
end=time.monotonic()+900
while time.monotonic()<end:
 for proc in device.enumerate_processes():
  if proc.pid in sessions or proc.name not in names: continue
  try:
   session=device.attach(proc.pid)
   script=session.create_script(source)
   def on_message(msg, data, pid=proc.pid):
    if msg.get('type')=='send': print(json.dumps({'pid':pid,**msg['payload']}),flush=True)
    elif msg.get('type')=='error': print(json.dumps({'pid':pid,'kind':'error','message':msg.get('description')}),flush=True)
   script.on('message',on_message)
   script.load()
   sessions[proc.pid]=(session,script)
  except (frida.ProcessNotFoundError,frida.InvalidOperationError): pass
 time.sleep(.5)
PY
nohup env PYTHONPATH="$work/python" python3 -u "$work/resume-event-observer.py" > "$work/resume-event-observer.log" 2>&1 </dev/null &
echo 'Started read-only event observer.'
