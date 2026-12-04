set -euo pipefail
# Disposable cloud lab only: invokes original UE APIs after the restart request.
work=/tmp/peerlink-state-observer
for pid in $(pgrep -f '^python3 -u /tmp/peerlink-state-observer/original-task-experiment[.]py$' || true); do kill "$pid"; done
cat > "$work/original-task-experiment.js" <<'JS'
'use strict';
let armed=false;
function arm() {
 if (armed) return;
 const mod=Process.findModuleByName('libUE4.so'); if (!mod) return;
 try {
  const base=mod.base;
  const expected='fc7a6e42483eda80872b784c69f7b5e4';
  const actual=Array.from(new Uint8Array(base.add(0x318).readByteArray(16)),x=>x.toString(16).padStart(2,'0')).join('');
  if (actual!==expected) throw new Error('unsupported game build');
  const p=base.add(0x6b9b074);
  if (p.readU32()!==0xa9bd7bfd || base.add(0x6acdd60).readU32()!==0xd100c3ff) throw new Error('unexpected restart instructions');
  const create=new NativeFunction(base.add(0x3493648),'pointer',[]);
  const start=new NativeFunction(base.add(0x3493c3c),'void',['pointer','pointer','uint8']);
  const chars=Memory.allocUtf16String('EVENT_001_HALF');
  const fstr=Memory.alloc(16); fstr.writePointer(chars); fstr.add(8).writeS32(15); fstr.add(12).writeS32(15);
  let sawHalf=false,pending=false,done=false;
  function match(){return base.add(0xa7eec10).readPointer();}
  function phase(){try{const m=match();return m.isNull()?-1:m.add(0x138).readU8();}catch(_){return -1;}}
  setInterval(()=>{if(phase()===21 && !sawHalf){sawHalf=true;send({kind:'lab-half-seen'});}},250);
  Interceptor.attach(base.add(0x6acdd60),{
   onEnter(args){
    try {
     if(done || !sawHalf || phase()!==17) return;
     if(args[2].toUInt32()!==0x1050023 || !this.returnAddress.equals(base.add(0x6b9b0f4))) return;
     pending=true;send({kind:'lab-restart-request',threadId:this.threadId});
    } catch(e) {send({kind:'error',message:String(e)});}
   }
  });
  Interceptor.attach(base.add(0x6b9b074),{
   onLeave(){
    if(!pending || done || phase()!==17)return;
    pending=false;done=true;
    try {
     // Captured from both successful controls; use native UE creation and StartDemo.
     const obj=create();send({kind:'lab-original-create',present:!obj.isNull(),threadId:this.threadId});
     if(obj.isNull())return;
     start(obj,fstr,2);
     send({kind:'lab-original-start',value:'EVENT_001_HALF',mode:2});
     if(chars.isNull())send({kind:'error',message:'unexpected string lifetime'});
    } catch(e) {send({kind:'error',message:String(e)});}
   }
  });
  armed=true;send({kind:'lab-original-task-armed'});
 } catch(e){armed=true;send({kind:'error',message:String(e)});}
}
setInterval(arm,250);arm();
JS
cat > "$work/original-task-experiment.py" <<'PY'
import json,pathlib,subprocess,time
import frida
work=pathlib.Path('/tmp/peerlink-state-observer')
d=frida.get_device_manager().add_remote_device('127.0.0.1:27042')
s=work.joinpath('original-task-experiment.js').read_text()
sessions={};end=time.monotonic()+900
print('Disposable test mutation observer ready.',flush=True)
while time.monotonic()<end:
 for proc in d.enumerate_processes():
  if proc.pid in sessions or proc.name not in {'PeerLink','PeerLink Test','com.peerlink.app.enginetest','com.peerlink.app.enginetest:botengine'}:continue
  try:
   result=subprocess.run(['adb','-s','127.0.0.1:15557','shell','cat',f'/proc/{proc.pid}/cmdline'],capture_output=True,timeout=3)
   name=result.stdout.split(b'\0',1)[0].strip()
   if result.returncode or name not in (b'com.peerlink.app.enginetest',b'com.peerlink.app.enginetest:botengine'):continue
   session=d.attach(proc.pid);script=session.create_script(s)
   def callback(msg,data,pid=proc.pid):
    if msg.get('type')=='send':print(json.dumps({'pid':pid,'timestampMs':int(time.time()*1000),**msg['payload']}),flush=True)
    elif msg.get('type')=='error':print(json.dumps({'pid':pid,'kind':'error','message':msg.get('description')}),flush=True)
   script.on('message',callback);script.load();sessions[proc.pid]=(session,script)
  except Exception as exc:
   print(json.dumps({"pid":proc.pid,"kind":"attach-retry","error":type(exc).__name__}),flush=True)
 time.sleep(.5)
PY
nohup env PYTHONPATH="$work/python" python3 -u "$work/original-task-experiment.py" > "$work/original-task-experiment.log" 2>&1 </dev/null &
echo 'Started disposable original-task experiment.'
