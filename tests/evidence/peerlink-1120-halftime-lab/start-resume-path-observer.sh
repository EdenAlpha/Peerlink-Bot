set -euo pipefail
work=/tmp/peerlink-state-observer
mkdir -p "$work"
for pid in $(pgrep -f '^python3 -u /tmp/peerlink-state-observer/tick-gate-observer[.]py$' || true); do kill "$pid"; done
cat > "$work/tick-gate-observer.js" <<'JS'
'use strict';
let armed = false;
function arm() {
  if (armed) return;
  const mod = Process.findModuleByName('libUE4.so');
  if (!mod) return;
  const base = mod.base;
  let sawHalf = false;
  let gateOwner = null;
  let lastKey = '';
  let lastTime = 0;
  const current = new Map();
  const hooked = new Set();
  const lastSent = new Map();
  let lastDetail = '', lastDetailAt = 0;
  function phase() {
    try {
      const m=base.add(0xa7eec10).readPointer();
      return m.isNull() ? -1 : m.add(0x138).readU8();
    } catch (_) { return -1; }
  }
  function attachProvider(obj) {
    if (obj.isNull()) return;
    const callback = obj.readPointer().add(0x150).readPointer();
    const key = callback.toString();
    const callbackModule = Process.findModuleByAddress(callback);
    if (hooked.has(key) || !callbackModule || callbackModule.name !== mod.name) return;
    Interceptor.attach(callback, {
      onEnter() { this.slot=current.get(this.threadId); },
      onLeave(value) { if (this.slot) this.slot.providerResult=value.toInt32(); }
    });
    hooked.add(key);
    send({kind:'provider-hook', offset:callback.sub(base).toString()});
  }
  setInterval(() => {
    try {
      const match=base.add(0xa7eec10).readPointer();
      if (match.isNull()) return;
      const p=match.add(0x138).readU8();
      if (p===21) sawHalf=true;
      if (!sawHalf || p!==17) return;
      const core=match.add(0x2f8).readPointer();
      const detail={phase:p,block:match.add(0x148).readU8(),core:core.isNull() ? -1 : core.add(8).readU32(),state:match.add(0x2cc).readU32(),waiting:match.add(0x2d0).readU8(), mode:match.add(0x2d1).readU8(),subphase:match.add(0x139).readU8()};
      const key=JSON.stringify(detail), now=Date.now();
      if(key!==lastDetail || now-lastDetailAt>=3000) {
        send({kind:'restart-prerequisites',...detail}); lastDetail=key; lastDetailAt=now;
      }
    } catch (_) {}
  },500);
  Interceptor.attach(base.add(0x6b9c274), {
    onEnter(args) {
      try {
        if (!sawHalf || phase()!==17) return;
        const match=args[0], core=match.add(0x2f8).readPointer();
        const block=match.add(0x148).readU8(), state=core.isNull() ? -1 : core.add(8).readU32();
        const key='restart-sender:'+block+':'+state, now=Date.now();
        if(!lastSent.has(key) || now-lastSent.get(key)>=3000) {
          send({kind:'restart-sender-called',phase:17,block,core:state}); lastSent.set(key,now);
        }
      } catch (_) {}
    }
  });

  for (const [offset, kind] of [[0x6ac762c, 'resume-block-set'], [0x6ac7638, 'resume-block-cleared']]) {
    Interceptor.attach(base.add(offset), {
      onEnter(args) {
        try {
          if (!sawHalf) return;
          const match=base.add(0xa7eec10).readPointer();
          if (match.isNull() || !args[0].equals(match)) return;
          this.match=match; this.caller=this.returnAddress.sub(base).toString();
        } catch (_) {}
      },
      onLeave() {
        if (!this.match) return;
        try {
          send({kind,phase:phase(),block:this.match.add(0x148).readU8(),state:this.match.add(0x2cc).readU32(),waiting:this.match.add(0x2d0).readU8(),mode:this.match.add(0x2d1).readU8(),caller:this.caller});
        } catch (_) {}
      }
    });
  }
  Interceptor.attach(base.add(0x6b9b074), {
    onEnter(args) {
      try {
        if (!sawHalf || phase()!==17) return;
        const match=base.add(0xa7eec10).readPointer();
        if (!args[0].equals(match)) return;
        const state=match.add(0x2cc).readU32(), waiting=match.add(0x2d0).readU8(), mode=match.add(0x2d1).readU8();
        const key='resume-state:'+state+':'+waiting+':'+mode, now=Date.now();
        if(!lastSent.has(key) || now-lastSent.get(key)>=3000) {
          send({kind:'resume-state-tick',phase:17,state,waiting,mode}); lastSent.set(key,now);
        }
      } catch (_) {}
    }
  });
  Interceptor.attach(base.add(0x6b9e26c), {
    onEnter() { this.inState=!!sawHalf && phase()===17 && this.returnAddress.equals(base.add(0x6b9b114)); },
    onLeave(value) {
      if (!this.inState) return;
      const result=value.toInt32(), key='resume-condition:'+result, now=Date.now();
      if(!lastSent.has(key) || now-lastSent.get(key)>=3000) {
        send({kind:'resume-condition-result',phase:17,result}); lastSent.set(key,now);
      }
    }
  });
  Interceptor.attach(base.add(0x6cb5ba4), {
    onEnter(args) {
      try {
        const p=phase();
        if (p===21) sawHalf=true;
        gateOwner=args[0].toString();
        if (!sawHalf) return;
        const owner=args[0];
        const obj=base.add(0x9cf6bd8).readPointer();
        const slot={phase:p,owner:owner.toString(),flags:owner.isNull() ? -1 : owner.readU32(),
          providerPresent:!obj.isNull(),providerResult:null};
        this.slot=slot;
        current.set(this.threadId,slot);
        try { attachProvider(obj); } catch (_) {}
      } catch (_) {}
    },
    onLeave() {
      if (!this.slot) return;
      try {
        this.slot.phase=phase();
        this.slot.gate=base.add(0xa7fc5c0).readU8();
        const key=JSON.stringify(this.slot);
        const now=Date.now();
        if (key!==lastKey || now-lastTime>=3000) {
          send({kind:'tick-gate',...this.slot});
          lastKey=key; lastTime=now;
        }
      } catch (_) {}
      current.delete(this.threadId);
    }
  });
  Interceptor.attach(base.add(0x6cb59d8), {
    onEnter(args) {
      try {
        if (!sawHalf) return;
        this.owner=args[0];
        if (!gateOwner || this.owner.toString()!==gateOwner) return;
        this.flags=this.owner.readU32();
        this.event=args[2].isNull() ? -1 : args[2].readU32();
        this.caller=this.returnAddress.sub(base).toString();
        if (this.event===0x1050001 || this.event===0x1050003) {
          this.stack=Thread.backtrace(this.context,Backtracer.ACCURATE).slice(0,12).map(a => {
            const owner=Process.findModuleByAddress(a);
            return owner && owner.name===mod.name ? a.sub(base).toString() : null;
          });
        }
      } catch (_) {}
    },
    onLeave() {
      if (this.flags===undefined) return;
      try {
        const flags=this.owner.readU32();
        if (flags!==this.flags) send({kind:'owner-flags-changed',phase:phase(),owner:this.owner.toString(),before:this.flags,after:flags,event:this.event,caller:this.caller,stack:this.stack || []});
      } catch (_) {}
    }
  });
  Interceptor.attach(base.add(0x8461a38), {
    onEnter(args) {
      try {
        const event=args[1].toUInt32();
        if (event!==0x1050001 && event!==0x1050003) return;
        const caller=this.returnAddress.sub(base).toString();
        const p=phase(), key=event+':'+caller+':'+p, now=Date.now();
        if (!lastSent.has(key) || now-lastSent.get(key)>=3000) {
          send({kind:'readiness-event-enqueued',phase:p,event,caller});
          lastSent.set(key,now);
        }
      } catch (_) {}
    }
  });
  for (const site of [0x6abb160,0x6abb1c8]) Interceptor.attach(base.add(site), {
    onEnter(args) {
      try {
        const event=args[1].toUInt32();
        let embedded=0;
        if (event===0x1060001 && !args[2].isNull() && args[3].toUInt32()>=4) embedded=args[2].readU32();
        if (![0x1050001,0x1050003].includes(event) && ![0x1050001,0x1050003].includes(embedded)) return;
        const caller=this.returnAddress.sub(base).toString();
        const p=phase(), key='broadcast:'+site+':'+event+':'+embedded+':'+caller+':'+p, now=Date.now();
        if (!lastSent.has(key) || now-lastSent.get(key)>=3000) {
          const stack=Thread.backtrace(this.context,Backtracer.ACCURATE).slice(0,10).map(a => {
            const owner=Process.findModuleByAddress(a);
            return owner && owner.name===mod.name ? a.sub(base).toString() : null;
          });
          send({kind:'readiness-broadcast',site:'0x'+site.toString(16),phase:p,event,embedded,caller,stack});
          lastSent.set(key,now);
        }
      } catch (_) {}
    }
  });
  armed=true;
  send({kind:'tick-gate-armed'});
}
setInterval(arm,250);
arm();
JS
cat > "$work/tick-gate-observer.py" <<'PY'
import json,pathlib,time
import frida
device=frida.get_device_manager().add_remote_device('127.0.0.1:27042')
source=pathlib.Path('/tmp/peerlink-state-observer/tick-gate-observer.js').read_text()
names={'PeerLink','PeerLink Test','com.peerlink.app.enginetest','com.peerlink.app.enginetest:botengine'}
sessions={}
print('Passive tick-gate observer ready.',flush=True)
end=time.monotonic()+900
while time.monotonic()<end:
 for proc in device.enumerate_processes():
  if proc.name not in names or proc.pid in sessions: continue
  try:
   session=device.attach(proc.pid)
   script=session.create_script(source)
   def message(value,data,name=proc.name,pid=proc.pid):
    if value.get('type')=='send': print(json.dumps({'process':name,'pid':pid,**value['payload']},sort_keys=True),flush=True)
    elif value.get('type')=='error': print(json.dumps({'process':name,'pid':pid,'kind':'error','message':value.get('description','')}),flush=True)
   script.on('message',message)
   script.load()
   sessions[proc.pid]=(session,script)
   print(json.dumps({'process':proc.name,'pid':proc.pid,'kind':'watching'}),flush=True)
  except (frida.ProcessNotFoundError,frida.InvalidOperationError): pass
 time.sleep(.5)
PY
nohup env PYTHONPATH="$work/python" python3 -u "$work/tick-gate-observer.py" > "$work/tick-gate-resume-path.log" 2>&1 </dev/null &
echo 'Started the read-only tick-gate observer for the isolated test.'
