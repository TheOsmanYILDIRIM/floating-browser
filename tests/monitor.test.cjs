const test=require('node:test');
const assert=require('node:assert/strict');
const vm=require('node:vm');
const fs=require('node:fs');
const source=fs.readFileSync('app/src/main/assets/browser.js','utf8');
function fixture(initialUrl='https://chatgpt.com/c/1',bridge=true,mediaDevices=undefined){
 let state='IDLE',now=0,next=1,observer,periodic;
 const timers=new Map(),out=[],mediaErrors=[];
 const el={getClientRects:()=>[{}],innerText:'network error'};
 const loc={hostname:'chatgpt.com',href:initialUrl,origin:'https://chatgpt.com'};
 class Anchor{click(){}}
 const w={FloatingBridge:{postMessage:v=>{const o=JSON.parse(v);if(o.kind==='phase')out.push(o.value);if(o.kind==='media-error')mediaErrors.push(o)}}};w.top=w;if(!bridge)delete w.FloatingBridge;
 const ctx={window:w,location:loc,navigator:{mediaDevices},HTMLAnchorElement:Anchor,
  document:{documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes('stop-button'))return state==='BUSY'?[el]:[];
   if(s==='[role="alert"]')return state==='ERROR'?[el]:[];
   if(s==='[role="dialog"] button')return state==='ACTION'?[{...el,innerText:'Confirm'}]:[];
   if(s.includes('prompt-textarea'))return ['UNKNOWN','UNKNOWN_REPLY','UNKNOWN_TERMINAL'].includes(state)?[]:[el];
   if((s==='[data-message-author-role]'&&['UNKNOWN_REPLY','UNKNOWN_TERMINAL'].includes(state))||(s==='[data-message-role]'&&state==='NEW_REPLY'))return [{...el,innerText:'A new assistant response',textContent:'A new assistant response',getAttribute:k=>k==='data-message-author-role'&&state!=='NEW_REPLY'||k==='data-message-role'&&state==='NEW_REPLY'?'assistant':'msg-1',closest:()=>({querySelector:()=>state==='UNKNOWN_TERMINAL'?el:null})}];
   if(s.includes('form[data-chatgpt-composer] button')&&state==='NEW_STOP')return [{...el,innerText:'',getAttribute:k=>k==='aria-label'?'Stop':null}];
   if(s.includes('data-stream-active')&&state==='STREAM_ATTR')return [el];
   return[];
  }},
  MutationObserver:class{constructor(cb){observer=cb}observe(){}},
  setTimeout:(cb,delay)=>{const id=next++;timers.set(id,{cb,due:now+delay});return id},
  clearTimeout:id=>timers.delete(id),setInterval:cb=>{periodic=cb;return 1}
 };
 vm.runInNewContext(source,ctx);
 function advance(ms){const until=now+ms;while(true){const match=[...timers.entries()].filter(([,v])=>v.due<=until).sort((a,b)=>a[1].due-b[1].due)[0];if(!match)break;timers.delete(match[0]);now=match[1].due;match[1].cb();}now=until;}
 return{out,loc,mediaErrors,readReply:()=>w.__floatingReadReply(),prepare:(url,revision,text)=>w.__floatingQuickPrepare(url,revision,text),snapshot:()=>w.__floatingPhase(),change(s){state=s;observer();advance(180)},advance,tick(){periodic()}};
}
test('only confirmed idle after active generation is ready',()=>{
 const f=fixture();assert.deepEqual(f.out,['IDLE']);f.change('BUSY');f.change('UNKNOWN');f.advance(2000);
 assert.deepEqual(f.out,['IDLE','BUSY','UNKNOWN']);f.change('IDLE');f.advance(1799);
 assert.equal(f.out.at(-1),'UNKNOWN');f.advance(1);assert.equal(f.out.at(-1),'READY');
});
test('error does not become false completion',()=>{const f=fixture();f.change('BUSY');f.change('ERROR');f.change('IDLE');f.advance(2000);assert.deepEqual(f.out,['IDLE','BUSY','ERROR','IDLE'])});
test('return to busy cancels pending completion',()=>{const f=fixture();f.change('BUSY');f.change('IDLE');f.advance(900);f.change('BUSY');f.advance(2000);assert.equal(f.out.at(-1),'BUSY');f.change('IDLE');f.advance(1800);assert.equal(f.out.at(-1),'READY')});
test('navigation clears pending completion',()=>{const f=fixture();f.change('BUSY');f.change('IDLE');f.loc.href='https://chatgpt.com/c/2';f.tick();f.advance(2000);assert.equal(f.out.at(-1),'IDLE')});
test('approval is a distinct state',()=>{const f=fixture();f.change('BUSY');f.change('ACTION');f.advance(3000);assert.equal(f.out.at(-1),'ACTION')});

test('new composer stop and explicit streaming attributes are busy',()=>{const f=fixture();f.change('NEW_STOP');assert.equal(f.snapshot(),'BUSY');f.change('STREAM_ATTR');assert.equal(f.snapshot(),'BUSY');f.change('IDLE');f.advance(1800);assert.equal(f.snapshot(),'READY')});
test('native polling can recover status even without the message bridge',()=>{const f=fixture('https://chatgpt.com/c/1',false);assert.equal(f.snapshot(),'IDLE');f.change('BUSY');assert.equal(f.snapshot(),'BUSY');f.change('IDLE');f.advance(1800);assert.equal(f.snapshot(),'READY');assert.deepEqual(f.out,[])});
test('new conversation URL preserves an active first response',()=>{const f=fixture('https://chatgpt.com/');f.change('BUSY');f.loc.href='https://chatgpt.com/c/new';f.change('IDLE');f.advance(1800);assert.equal(f.snapshot(),'READY')});
test('continuous mutations cannot indefinitely defer state observation',()=>{const f=fixture();f.change('BUSY');assert.equal(f.snapshot(),'BUSY')});

test('missing composer after generation completes with stable assistant content',()=>{const f=fixture();f.change('BUSY');f.change('UNKNOWN_REPLY');f.advance(4499);assert.notEqual(f.snapshot(),'READY');f.advance(1);assert.equal(f.snapshot(),'READY');f.change('UNKNOWN');assert.equal(f.snapshot(),'READY')});
test('terminal assistant controls allow completion even when composer disappears',()=>{const f=fixture();f.change('BUSY');f.change('UNKNOWN_TERMINAL');f.advance(1800);assert.equal(f.snapshot(),'READY')});
test('query and hash changes do not discard active response',()=>{const f=fixture();f.change('BUSY');f.loc.href+='?view=1#end';f.change('IDLE');f.advance(1800);assert.equal(f.snapshot(),'READY')});
test('no composer and no assistant evidence is not a completion',()=>{const f=fixture();f.change('BUSY');f.change('UNKNOWN');f.advance(8000);assert.notEqual(f.snapshot(),'READY')});

test('capture failures preserve original promise and expose only an allowlisted name',async()=>{
 const error=Object.assign(new Error('private recording details'),{name:'NotReadableError'});
 const original=Promise.reject(error);
 const media={getUserMedia(){return original}};
 const f=fixture('https://chatgpt.com/c/1',true,media);
 const result=media.getUserMedia({audio:true});
 assert.equal(result,original);await assert.rejects(result,error);
 assert.deepEqual(f.mediaErrors,[{kind:'media-error',code:'NotReadableError'}]);
});
test('WebView microphone manifest declares normal audio-routing permission',()=>{
 const manifest=fs.readFileSync('app/src/main/AndroidManifest.xml','utf8');
 assert.match(manifest,/android:name="android.permission.MODIFY_AUDIO_SETTINGS"/);
 assert.match(manifest,/android:name="android.permission.RECORD_AUDIO"/);
});

test('new message-role transcript produces a completed reply once',()=>{
 const f=fixture();f.change('BUSY');f.change('NEW_REPLY');f.advance(1800);
 const r=f.readReply();assert.equal(r.text,'A new assistant response');assert.equal(r.revision,1);
 assert.equal(f.readReply().revision,1);
 assert.equal(f.prepare('https://chatgpt.com/c/other',1,'Devam et'),'STALE');
 f.loc.href='https://chatgpt.com/c/2';f.tick();assert.equal(f.readReply(),null);
});
