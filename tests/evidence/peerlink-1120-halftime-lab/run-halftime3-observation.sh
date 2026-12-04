set -euo pipefail
for pid in $(pgrep -f "^python3 -u /tmp/peerlink-state-observer/restart-flush(-main)?[.]py$" || true); do kill "$pid"; done
for pid in $(pgrep -f "^python3 -u /tmp/peerlink-state-observer/halftime-observer[.]py$" || true); do kill "$pid"; done
work=/tmp/peerlink-state-observer
for pid in $(pgrep -f '^python3 -u /tmp/peerlink-state-observer/input-observer.py$' || true); do kill "$pid"; done
if pgrep -f '^bash /tmp/peerlink-1120-test/run-normal-halftime3.sh$' >/dev/null; then echo 'Previous match test is still running.'; exit 1; fi
cat > "$work/input-observer.js" <<'JAVASCRIPT'
'use strict';
let installed = false, base = null, previous = '', seconds = 0;
function inputState() {
  try {
    const match = base.add(0xa7eec10).readPointer();
    const sim = base.add(0xa848b98).readPointer();
    const phase = match.isNull() ? -1 : match.add(0x138).readU8();
    const cursors = sim.isNull() ? ptr(0) : sim.add(0x340).readPointer();
    const slots = [];
    if (!cursors.isNull()) for (let i=0; i<24; i++) {
      const c=cursors.add(i*0xd0), pad=c.add(8).readU32(), player=c.add(0x10).readU32();
      if (pad<4 || player<22) slots.push({slot:i,pad,player});
    }
    const bank=base.add(0xa84b710), balls=bank.add(0x168).readPointer();
    const ball=balls.isNull()?ptr(0):balls.add(0x30).readPointer();
    let coordinates=null, velocity=null;
    if (!ball.isNull()) {
      coordinates=[ball.add(0x30).readFloat(),ball.add(0x34).readFloat(),ball.add(0x38).readFloat()];
      velocity=[ball.add(0x3c).readFloat(),ball.add(0x40).readFloat(),ball.add(0x44).readFloat()];
    }
    return {phase,simPresent:!sim.isNull(),cursorsPresent:!cursors.isNull(),slots,
      optionalSettingsPresent:!sim.isNull() && !sim.add(0x570).readPointer().isNull(), coordinates,velocity};
  } catch(e) { return {error:String(e)}; }
}
function install() {
  if (installed) return;
  const engine=Process.findModuleByName('libUE4.so'), android=Process.findModuleByName('libandroid.so');
  if (engine===null || android===null) return;
  base=engine.base;
  const type=new NativeFunction(android.getExportByName('AInputEvent_getType'),'int',['pointer']);
  const source=new NativeFunction(android.getExportByName('AInputEvent_getSource'),'int',['pointer']);
  const device=new NativeFunction(android.getExportByName('AInputEvent_getDeviceId'),'int',['pointer']);
  const key=new NativeFunction(android.getExportByName('AKeyEvent_getKeyCode'),'int',['pointer']);
  const action=new NativeFunction(android.getExportByName('AKeyEvent_getAction'),'int',['pointer']);
  const axis=new NativeFunction(android.getExportByName('AMotionEvent_getAxisValue'),'float',['pointer','int','ulong']);
  let lastMotion='';
  function gamepad() {
    try {
      let node=base.add(0xa7e8ca8).readPointer();
      for(let i=0;i<50 && !node.isNull();i++) {
        const id=node.add(0x1c).readS32();
        if(id===4242) return {present:true,buttons:Array.from(new Uint8Array(node.add(0x20).readByteArray(16)))};
        node=node.add(id>4242?0:8).readPointer();
      }
    } catch (_) {}
    return {present:false};
  }
  Interceptor.attach(base.add(0x68c5124), {
    onEnter(args) {
      const eventType=type(args[0]);
      if(eventType===2 && device(args[0])===4242) {
        const values=[axis(args[0],0,0),axis(args[0],1,0),axis(args[0],22,0)];
        const current=values.map(v=>v.toFixed(2)).join(',');
        if(current!==lastMotion && values.some(v=>Math.abs(v)>0.01)) send({kind:'motion-event',frame:frameNow(),values});
        lastMotion=current;
        return;
      }
      if(eventType!==1) return;
      const keyCode=key(args[0]);
      if(![96,97,99,100,102,103].includes(keyCode)) return;
      this.event={key:keyCode,source:source(args[0]),device:device(args[0]),action:action(args[0]),before:gamepad(),state:inputState()};
    },
    onLeave(_) {if(this.event!==undefined) send({kind:'button-event',event:this.event,after:gamepad()});}
  });
  function frameNow() {
    try {
      const service=base.add(0x9cf6bd8).readPointer();
      const inner=service.isNull()?ptr(0):service.add(8).readPointer();
      const c=inner.isNull()?ptr(0):inner.add(0xa0).readPointer();
      return c.isNull()?0:c.add(0x30).readU32();
    } catch (_) {return 0;}
  }
  Interceptor.attach(base.add(0x68c39b4), {
    onEnter(args) { this.pad=args[0]; },
    onLeave(_) {
      try {
        if(this.pad.add(4).readU32()!==0) return;
        const mask=this.pad.add(0xc).readU32();
        if(mask & 1) send({kind:'engine-poll-button',frame:frameNow(),pad:0,mask});
      } catch (_) {}
    }
  });
  for (const item of [{addr:0x68c3cb8, name:'held'}, {addr:0x68c3d3c, name:'pressed'}]) {
    Interceptor.attach(base.add(item.addr), {
      onEnter(args) { this.pad=args[0]; this.which=args[1].toInt32(); },
      onLeave(result) {
        try {
          if(this.which===0 && result.toInt32()!==0 && this.pad.add(4).readU32()===0)
            send({kind:'engine-query-button',query:item.name,frame:frameNow(),caller:this.returnAddress.sub(base).toString()});
        } catch (_) {}
      }
    });
  }
  let batches=[], firstMoved=false, frames=0, errors=0, tacticalSamples=0;
  function flush() { if(batches.length) send({kind:'command-batch',frames:batches.splice(0)}); }
  setInterval(flush,1000);
  Interceptor.attach(base.add(0x716ec04), {
    onEnter(args) {
      try {
        if(args[0].isNull() || !args[0].readPointer().equals(base.add(0x9b45b90))) return;
        const frame=args[0].add(0x30).readU32();
        if(frame<30 || frame>4000) return;
        frames++;
        if ((frame % 2) === 0 && tacticalSamples < 1000) {
          try {
            const observed=inputState();
            const sim=base.add(0xa848b98).readPointer();
            const world=sim.isNull()?ptr(0):sim.add(0x4d0).readPointer();
            if (observed.phase===17 && observed.coordinates && observed.velocity && !world.isNull()) {
              const players=[];
              for(let n=0;n<22;n++) {
                const player=base.add(0xa84b710+0x170+n*8).readPointer();
                if(player.isNull() || !player.readPointer().equals(base.add(0x9b490f8)) || player.add(0x18).readU32()!==n) {
                  players.push(null,null); continue;
                }
                players.push(Math.trunc(player.add(0x5dc).readFloat()*1000),Math.trunc(player.add(0x5e4).readFloat()*1000));
              }
              send({kind:'tactical-raw',frame,ball:observed.coordinates.map(x=>Math.trunc(x*1000)),
                velocity:observed.velocity.map(x=>Math.trunc(x*1000)),players,
                world:[world.add(0x36b4).readU32(),world.add(0x384c).readU32(),world.add(0x3850).readU32()]});
              tacticalSamples++;
            }
          } catch (_) {}
        }
        const raw=new Uint8Array(args[1].readByteArray(24*0xb4));
        const commands=[];
        for(let seat=0;seat<24;seat++) for(let part=0;part<11;part++) {
          const off=seat*0xb4+part*0x10, head=raw[off];
          if(head>=0xf8) continue;
          const type=head&0x7f;
          if(type===0 || type===0x4f) continue;
          commands.push({seat,part,type,bytes:Array.from(raw.slice(off,off+16))});
        }
        if(commands.length) batches.push({frame,commands});
        if(batches.length>=20) flush();
        if(!firstMoved) {
          const state=inputState();
          const p=state.coordinates;
          if(p && (Math.abs(p[0])>=0.3 || Math.abs(p[2])>=0.3)) {
            firstMoved=true; flush();
            send({kind:'original-first-ball-motion',frame,coordinates:p,framesObserved:frames});
          }
        }
      } catch(e) {
        if(errors++===0) send({kind:'command-observer-error',message:String(e)});
      }
    }
  });
  const halftimeCounts = new Map();
  Interceptor.attach(base.add(0x6ac768c), {
    onEnter(args) {
      try {
        const match=base.add(0xa7eec10).readPointer();
        if(match.isNull() || !args[0].equals(match)) return;
        this.match=match; this.before=match.add(0x138).readU8(); this.requested=args[1].toInt32() & 255;
      } catch (_) {}
    },
    onLeave(_) {
      try {
        if(!this.match) return;
        const after=this.match.add(0x138).readU8();
        if(this.before===21 || this.requested===21 || (this.before===21 && after===17))
          send({kind:'half-phase-change',before:this.before,requested:this.requested,after});
      } catch (_) {}
    }
  });
  Interceptor.attach(base.add(0x6bd5370), {
    onEnter(args) {
      try {
        const match=base.add(0xa7eec10).readPointer();
        if(match.isNull() || !args[0].equals(match) || args[2].isNull()) return;
        const phase=match.add(0x138).readU8();
        if(phase!==21) return;
        const event=args[2].readU32();
        if(event<0x1050000 || event>0x10501ff) return;
        const n=(halftimeCounts.get(event)||0)+1; halftimeCounts.set(event,n);
        if(n<=4 || n%300===0) send({kind:'half-match-event',event,phase,occurrence:n});
      } catch (_) {}
    }
  });
  send({kind:'command-observer-attached'});
  installed=true;
  send({kind:'input-observer-attached'});
}
function observe() {
  install();
  if(!installed) return;
  const state=inputState();
  if(state.phase!==17) return;
  seconds++;
  const key=JSON.stringify({sim:state.simPresent,cursors:state.cursorsPresent,slots:state.slots,settings:state.optionalSettingsPresent});
  if(key!==previous || seconds===1 || seconds%10===0) send({kind:'kickoff-input-state',sample:seconds,...state});
  previous=key;
}
setInterval(observe,1000);
observe();
JAVASCRIPT
cat > "$work/input-observer.py" <<'PYTHON'
import json
import pathlib
import signal
import sys
import time

import frida

device = frida.get_device_manager().add_remote_device('127.0.0.1:27042')
source = pathlib.Path('/tmp/peerlink-state-observer/input-observer.js').read_text()
processes = {'PeerLink', 'com.peerlink.app.enginetest', 'com.peerlink.app.enginetest:botengine'}
sessions = {}


def observe(pid, name):
    try:
        session = device.attach(pid)
        script = session.create_script(source)
        def message(value, _data):
            if value.get('type') == 'send':
                print(json.dumps({'process': name, **value['payload']}, sort_keys=True), flush=True)
            else:
                print(json.dumps({'process': name, 'kind': 'script-error', 'message': value.get('description', '')}), flush=True)
        script.on('message', message)
        script.load()
        sessions[pid] = (session, script)
        print(json.dumps({'process': name, 'kind': 'watching'}), flush=True)
    except (frida.ProcessNotFoundError, frida.InvalidOperationError):
        pass


print('Input observer ready.', flush=True)
end = time.monotonic() + 800
while time.monotonic() < end:
    for proc in device.enumerate_processes():
        if proc.name in processes and proc.pid not in sessions:
            observe(proc.pid, proc.name)
    time.sleep(0.25)
print('Input observer finished.', flush=True)
PYTHON
nohup env PYTHONPATH="$work/python" python3 -u "$work/input-observer.py" > "$work/input-observer.log" 2>&1 </dev/null &
for attempt in $(seq 1 20); do
  if grep -q 'Input observer ready.' "$work/input-observer.log"; then break; fi
  sleep 1
done
grep -q 'Input observer ready.' "$work/input-observer.log"
echo 'Read-only input observation ready.'
set -euo pipefail
work=/tmp/peerlink-1120-test
device=127.0.0.1:15557
adb -s "$device" shell mkdir -p /sdcard/Android/data/com.peerlink.app.enginetest/files
adb -s "$device" push "$work/dt870-1120.cpk" /sdcard/Android/data/com.peerlink.app.enginetest/files/dt870-1120.cpk >/dev/null
cat > "$work/run-normal-halftime3.sh" <<'RUNTEST'
#!/usr/bin/env bash
set -uo pipefail
work=/tmp/peerlink-1120-test
device=127.0.0.1:15557
rm -f "$work/normal-halftime3-passed" "$work/normal-halftime3-failed"
timeout 40 adb -s "$device" shell am instrument -w -r \
  -e class 'com.peerlink.app.bot.TwoEngineRelayPhoneTest' \
  com.peerlink.app.enginetest.test/androidx.test.runner.AndroidJUnitRunner >"$work/normal-halftime3-ferry-test.log" 2>&1
status=$?
if [ "$status" != 0 ] || ! grep -Fq 'OK (1 test)' "$work/normal-halftime3-ferry-test.log"; then
  touch "$work/normal-halftime3-failed"
  exit 1
fi
# This is a disposable lab guest. Start a fresh capture so an older result cannot satisfy this run.
adb -s "$device" logcat -c
timeout 750 adb -s "$device" shell am instrument -w -r \
  -e updatedArchive true -e localDiscovery true -e localClient true -e verifyPeerInput true -e verifySessionInput true -e secondEngine true -e connectTwo true -e verifyDataChannels true -e verifyMetadata true -e verifyUserSync true -e inspectMatchContext true -e bindLoginUid true -e expectAutoLoginUid true -e verifyMatchResources true -e verifyMatchContext true -e verifyMatchRules true -e inspectSettingsSync true -e inspectMatchReporting true -e inspectPreMenu true -e authenticatedPair true -e inspectPreview true -e inspectIntro true -e inspectKickoff true -e inspectPass true -e normalSetupProbe true -e normalFlowProbe true -e tacticalProbe true -e automationProbe true -e automationDurationSec 420 -e halftimeProbe true \
  -e class 'com.peerlink.app.bot.UpdatedEngineStartupPhoneTest#initializesUpdatedEngineAndDatabase' \
  com.peerlink.app.enginetest.test/androidx.test.runner.AndroidJUnitRunner >"$work/normal-halftime3-test.log" 2>&1
status=$?
adb -s "$device" logcat -d -v threadtime >"$work/normal-halftime3-logcat.log" 2>&1
if [ "$status" = 0 ] && grep -Fq 'OK (1 test)' "$work/normal-halftime3-test.log" && \
   grep -Fq 'UPDATED_PAIR_HALFTIME_RESUMED' "$work/normal-halftime3-logcat.log"; then
  touch "$work/normal-halftime3-passed"
else
  touch "$work/normal-halftime3-failed"
fi
adb -s "$device" shell am force-stop com.peerlink.app.enginetest >/dev/null 2>&1 || true
RUNTEST
chmod 700 "$work/run-normal-halftime3.sh"
nohup "$work/run-normal-halftime3.sh" >"$work/normal-halftime3-launch.log" 2>&1 </dev/null &
echo 'Started authenticated two-engine pass test.'
