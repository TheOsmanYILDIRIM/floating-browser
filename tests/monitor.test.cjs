const test=require('node:test');
const assert=require('node:assert/strict');
const vm=require('node:vm');
const fs=require('node:fs');
const source=fs.readFileSync('app/src/main/assets/browser.js','utf8');
function fixture(initialUrl='https://chatgpt.com/c/1',bridge=true,mediaDevices=undefined){
 let state='IDLE',now=0,next=1,observer,periodic,clipped=false,dropTimers=false;
 const timers=new Map(),out=[],mediaErrors=[],events={};let queries=0,rects=0;
 const el={getClientRects:()=>{rects++;return clipped?[]:[{}]},innerText:'network error'};
 const loc={hostname:'chatgpt.com',href:initialUrl,origin:'https://chatgpt.com'};
 class Anchor{click(){}}
 const w={FloatingBridge:{postMessage:v=>{const o=JSON.parse(v);if(o.kind==='phase')out.push(o.value);if(o.kind==='media-error')mediaErrors.push(o)}}};w.top=w;if(!bridge)delete w.FloatingBridge;
 const ctx={window:w,location:loc,navigator:{mediaDevices},HTMLAnchorElement:Anchor,
  Date:{now:()=>now},
  document:{documentElement:{},addEventListener(name,fn){events[name]=fn},querySelectorAll(s){
   queries++;
   if(s==='[data-message-author-role]'&&state==='USER_TURN')return [{...el,textContent:'New prompt',getAttribute:k=>k==='data-message-author-role'?'user':k==='data-message-id'?'u-new':null}];
   if(s==='[data-message-author-role]'&&['INFERRED_PARTIAL','INFERRED_TERMINAL'].includes(state))return [{...el,textContent:'New response',getAttribute:k=>k==='data-message-author-role'?'assistant':k==='data-message-id'?'a-new':null,closest:()=>({querySelector:()=>state==='INFERRED_TERMINAL'?el:null})}];
   if(s==='[data-message-author-role]'&&state==='LONG_REPLY')return Array.from({length:500},(_,i)=>({...el,textContent:'Response '+i,getAttribute:k=>k==='data-message-author-role'?'assistant':null}));
   if(s.includes('stop-button'))return state==='BUSY'?[el]:[];
   if(s==='[role="alert"]')return state==='ERROR'?[el]:[];
   if(s==='[role="dialog"] button')return state==='ACTION'?[{...el,innerText:'Confirm'}]:[];
   if(s.includes('prompt-textarea'))return ['UNKNOWN','UNKNOWN_REPLY','UNKNOWN_TERMINAL'].includes(state)?[]:[el];
   if((s==='[data-message-author-role]'&&['UNKNOWN_REPLY','UNKNOWN_TERMINAL'].includes(state))||(s==='[data-message-role]'&&state==='NEW_REPLY'))return [{...el,innerText:'A new assistant response',textContent:'A new assistant response',getAttribute:k=>k==='data-message-author-role'&&state!=='NEW_REPLY'||k==='data-message-role'&&state==='NEW_REPLY'?'assistant':k==='data-message-id'?'msg-1':null,closest:()=>({querySelector:()=>state==='UNKNOWN_TERMINAL'?el:null})}];
   if(s.includes('form[data-chatgpt-composer] button')&&state==='NEW_STOP')return [{...el,innerText:'',getAttribute:k=>k==='aria-label'?'Stop':null}];
   if(s.includes('data-stream-active')&&state==='STREAM_ATTR')return [el];
   return[];
  }},
  MutationObserver:class{constructor(cb){observer=cb}observe(){}},
  setTimeout:(cb,delay)=>{const id=next++;if(!dropTimers)timers.set(id,{cb,due:now+delay});return id},
  clearTimeout:id=>timers.delete(id),setInterval:cb=>{periodic=cb;return 1}
 };
 vm.runInNewContext(source,ctx);
 function advance(ms){const until=now+ms;while(true){const match=[...timers.entries()].filter(([,v])=>v.due<=until).sort((a,b)=>a[1].due-b[1].due)[0];if(!match)break;timers.delete(match[0]);now=match[1].due;match[1].cb();}now=until;}
 return{out,loc,mediaErrors,readReply:()=>w.__floatingReadReply(),prepare:(url,revision,text)=>w.__floatingQuickPrepare(url,revision,text),snapshot:()=>w.__floatingPhase(),nativeSnapshot:(force=false,token="",mini=false)=>w.__floatingSnapshot(undefined,force,token,mini),clip(){clipped=true},dropTimers(){dropTimers=true;timers.clear()},counts:()=>({queries,rects}),
 input(){events.input({target:{closest:()=>true}});observer()},
 submit(){events.submit()},change(s){state=s;observer();advance(180)},advance,tick(){periodic()}};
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

function sendFixture(){
 let state="idle",time=0,id=0,clicks=0,insertions=0;
 const timers=new Map();
 const loc={hostname:"chatgpt.com",href:"https://chatgpt.com/c/1",origin:"https://chatgpt.com"};
 const attrs=(obj)=>k=>obj[k]??null;
 const visible=()=>[{}];
 const reply={id:"a1",getClientRects:visible,getAttribute:attrs({"data-message-role":"assistant"}),innerText:"Yeni cevap",textContent:"Yeni cevap"};
 const user={id:"u2",getClientRects:visible,getAttribute:attrs({"data-message-role":"user"}),innerText:"",textContent:""};
 let attachment=false,buttonEnabled=true;
 const send={getClientRects:visible,get disabled(){return !buttonEnabled},getAttribute:attrs({"data-testid":"composer-submit-button","aria-label":"Send message"}),click(){clicks++;user.innerText=user.textContent=editor.innerText;editor.innerText="";state="sent"}};
 const area={querySelectorAll:()=>[send],querySelector:()=>attachment?{}:null};
 const editor={tagName:"DIV",getClientRects:visible,getAttribute:attrs({}),innerText:"",focus(){},closest:()=>area};
 const w={};w.top=w;
 const doc={documentElement:{},title:"Test",addEventListener(){},querySelectorAll(s){
   if(s==="[data-message-role]")return state==="idle"||state==="busy"?[]:state==="sent"?[reply,user]:[reply];
   if(s.includes("stop-button"))return state==="busy"?[{getClientRects:visible}]:[];
   if(s.includes("prompt-textarea"))return [editor];
   return [];
 },execCommand(cmd,ui,text){if(cmd!=="insertText")return false;insertions++;editor.innerText=text;return true}};
 class Anchor{click(){}}
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,HTMLAnchorElement:Anchor,Date:{now:()=>time},
   MutationObserver:class{observe(){}},setInterval(){return 1},setTimeout(fn,ms){timers.set(++id,{fn,at:time+ms});return id},clearTimeout(i){timers.delete(i)}});
 function advance(ms){const end=time+ms;while(true){const hit=[...timers.entries()].filter(([,x])=>x.at<=end).sort((a,b)=>a[1].at-b[1].at)[0];if(!hit)break;timers.delete(hit[0]);time=hit[1].at;hit[1].fn()}time=end}
 state="busy";w.__floatingPhase();state="reply";w.__floatingPhase();advance(1800);
 const r=w.__floatingReadReply();
 return {r,w,editor,loc,setAttachment(v){attachment=v},setButton(v){buttonEnabled=v},counts:()=>({clicks,insertions}),prepare:(msg)=>w.__floatingQuickPrepare(loc.href,r.revision,msg)};
}
test("quick send verifies exact draft and clicks only once",()=>{
 const f=sendFixture();assert.equal(f.r.text,"Yeni cevap");assert.equal(f.prepare("Devam et"),"PREPARED");
 f.setButton(false);assert.equal(f.w.__floatingQuickCommit(),"WAIT_BUTTON");assert.equal(f.counts().clicks,0);
 f.setButton(true);assert.equal(f.w.__floatingQuickCommit(),"WAIT");assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.equal(f.w.__floatingQuickStatus(),"SENT");assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("quick send does not overwrite draft or attachment",()=>{
 const f=sendFixture();f.editor.innerText="Kendi taslağım";assert.equal(f.prepare("Devam et"),"DRAFT_EXISTS");
 f.editor.innerText="";f.setAttachment(true);assert.equal(f.prepare("Devam et"),"DRAFT_EXISTS");assert.deepEqual(f.counts(),{clicks:0,insertions:0});
});
test("quick send refuses a changed draft after insertion",()=>{
 const f=sendFixture();assert.equal(f.prepare("Devam et"),"PREPARED");f.editor.innerText="Başka metin";
 assert.equal(f.w.__floatingQuickCommit(),"STALE");assert.equal(f.counts().clicks,0);
});

test('large download protocol uses a bounded pipeline and reserves before headers',()=>{
 assert.match(source,/CHUNK=binary\?768\*1024:192\*1024,WINDOW=binary\?2:4/);
 assert.match(source,/120000/);
 assert.ok(source.indexOf('begin=settle(send({kind:"begin"')<source.indexOf('const response=await responsePromise'));
 assert.match(source,/kind:"end",id,total:offset,expected/);
});

async function downloadFixture({size=5*1024*1024+137,breakAt=0,truncate=false,blob=false,rejectChunk=false,firstFails=false,noEtag=false,cancelAt=0,binary=false,stallFirst=false,html=false,allFail=false,captured=false,revoked=false}={}){
 const data=Buffer.alloc(size);
 for(let i=0;i<data.length;i++)data[i]=(i*31+(i>>>8))&255;
 const loc={hostname:"colab.research.google.com",href:"https://colab.research.google.com/test",origin:"https://colab.research.google.com"};
 const records=[],output=[],ranges=[],reasons=[],metrics=[];let outstanding=0,maxOutstanding=0,received=0,resolveHeaders,rejectHeaders,fetchCount=0,binaryCount=0;
 const initialHeaders=new Promise((resolve,reject)=>{resolveHeaders=resolve;rejectHeaders=reject});
 const headers=(items)=>({get:key=>items[key.toLowerCase()]??null});
 function response(start,fail){
   let pos=start;
   return {ok:true,status:start?206:200,redirected:false,url:loc.origin+"/file",
     headers:headers({"content-type":html?"text/html; charset=utf-8":"application/zip","content-length":String(size-start),"etag":noEtag?null:'"stable"',"content-range":start?"bytes "+start+"-"+(size-1)+"/"+size:null}),
     body:{getReader(){return {async read(){
       if(fail&&pos>=breakAt)throw new TypeError("network interruption");
       const end=truncate?size-1:size;
       if(pos>=end)return {done:true};
       const next=Math.min(pos+37001,end,fail?breakAt:end);
       const value=data.subarray(pos,next);pos=next;return {value,done:false};
     },async cancel(){},releaseLock(){}}},async cancel(){}}};
 }
 const bridge={postMessage(raw){
   let o;
   if(typeof raw==="string")o=JSON.parse(raw);
   else{
     binaryCount++;
     const frame=Buffer.from(raw),end=frame.indexOf(10);
     const [magic,id,offset,ack]=frame.subarray(0,end).toString("ascii").split("|");
     assert.equal(magic,"FB1");assert.ok(end>0&&end<160);
     o={kind:"chunk",id,offset:Number(offset),ack,raw:frame.subarray(end+1)};
   }
   records.push(o.kind);
   if(["diag","abort","end"].includes(o.kind))metrics.push(o);
   if(o.kind==="restart"){received=0;output.length=0;}
   if(o.kind==="abort")reasons.push(o.reason);
   if(o.kind==="chunk"){outstanding++;maxOutstanding=Math.max(maxOutstanding,outstanding);
     assert.equal(o.offset,received);const bytes=o.raw||Buffer.from(o.data,"base64");
     received+=bytes.length;output.push(bytes);
     if(cancelAt&&received>=cancelAt)w.__floatingCancelDownload(o.id);
   }
   if(o.ack)setImmediate(()=>{
     if(o.kind==="chunk")outstanding--;
     bridge.onmessage({data:o.ack+"|"+(rejectChunk&&o.kind==="chunk"?"0":"1")});
   });
   if(o.kind==="end")assert.equal(o.total,received);
 }};
 const w={FloatingBridge:bridge};w.top=w;class Anchor{click(){}}
 class PageURL extends URL {}
 let objectUrlRevoked=false;
 PageURL.createObjectURL=()=> "blob:"+loc.origin+"/captured";
 PageURL.revokeObjectURL=()=>{objectUrlRevoked=true;};
 vm.runInNewContext(binary?source.replace("/* NATIVE_BINARY */ false","true"):source,{window:w,location:loc,navigator:{},document:{addEventListener(){}},HTMLAnchorElement:Anchor,
   URL:PageURL,Blob,AbortController,Uint8Array,Date,btoa:s=>{assert.ok(!binary,"Base64 must not be used in binary mode");return Buffer.from(s,"binary").toString("base64")},
   setTimeout:(fn,ms)=>setTimeout(fn,ms===120000?10000:ms===60000?40:Math.min(ms,5)),clearTimeout,
   fetch:(url,opt)=>{
     if(!opt.headers){fetchCount++;if(objectUrlRevoked)return Promise.reject(new TypeError("revoked URL"));return fetchCount===1?initialHeaders:allFail?Promise.reject(new TypeError("failed")):Promise.resolve(response(0,false));}
     const start=Number(opt.headers.Range.match(/bytes=(\d+)-/)[1]);
     assert.equal(opt.headers["If-Range"],'"stable"');ranges.push(start);
     return Promise.resolve(response(start,false));
   }});
 let url=blob?"blob:"+loc.origin+"/id":loc.origin+"/file";
 if(captured){url=PageURL.createObjectURL(new Blob([data],{type:html?"text/html":"application/zip"}));if(revoked)PageURL.revokeObjectURL(url);}
 const promise=w.__floatingDownload(url,"test.zip");
 assert.equal(records[0],"begin");
 if(!captured){if(firstFails||allFail)rejectHeaders(new TypeError("first request failed"));else if(!stallFirst)resolveHeaders(response(0,breakAt>0));}
 await promise;
 return {records,output:Buffer.concat(output),data,ranges,maxOutstanding,fetchCount,reasons,binaryCount,metrics};
}
test("large transfer streams exact bytes with bounded acknowledgements",async()=>{
 const f=await downloadFixture();assert.deepEqual(f.output,f.data);assert.equal(f.records.at(-1),"end");assert.equal(f.maxOutstanding,4);
});
test("interrupted HTTP stream resumes at exact byte with ETag and Range",async()=>{
 const f=await downloadFixture({breakAt:700123});
 assert.deepEqual(f.ranges,[700123]);assert.deepEqual(f.output,f.data);assert.equal(f.records.at(-1),"end");
});
test("truncated blob is never published",async()=>{
 const f=await downloadFixture({blob:true,truncate:true});
 assert.equal(f.records.at(-1),"abort");assert.ok(!f.records.includes("end"));assert.deepEqual(f.ranges,[]);
});
test("native rejection aborts instead of publishing partial file",async()=>{
 const f=await downloadFixture({rejectChunk:true});assert.equal(f.records.at(-1),"abort");assert.ok(!f.records.includes("end"));
});

test("first HTTP request failure automatically retries without duplicate output",async()=>{
 const f=await downloadFixture({firstFails:true});assert.equal(f.fetchCount,2);
 assert.equal(f.records.filter(x=>x==="begin").length,1);assert.equal(f.records.filter(x=>x==="restart").length,1);
 assert.deepEqual(f.output,f.data);assert.equal(f.records.at(-1),"end");
});
test("interrupted server without ETag restarts a clean destination",async()=>{
 const f=await downloadFixture({breakAt:700123,noEtag:true});assert.equal(f.fetchCount,2);
 assert.equal(f.records.filter(x=>x==="restart").length,1);assert.deepEqual(f.output,f.data);
 assert.equal(f.records.at(-1),"end");
});

test("user cancellation aborts transfer without retry or publishing partial output",async()=>{
 const f=await downloadFixture({cancelAt:192*1024});
 assert.equal(f.fetchCount,1);assert.deepEqual(f.reasons,["cancelled"]);
 assert.equal(f.records.at(-1),"abort");assert.ok(!f.records.includes("end"));
 assert.ok(!f.records.includes("restart"));
});

test("raw ArrayBuffer streams exact bytes without Base64 and retains bounded acknowledgements",async()=>{
 const f=await downloadFixture({binary:true,size:24*1024*1024+137});assert.deepEqual(f.output,f.data);assert.equal(f.records.at(-1),"end");assert.equal(f.binaryCount,Math.ceil(f.data.length/(768*1024)));assert.equal(f.maxOutstanding,2);
});
test("binary range resume preserves bytes",async()=>{
 const f=await downloadFixture({binary:true,size:12*1024*1024+137,breakAt:10*1024*1024+123});assert.deepEqual(f.ranges,[10*1024*1024+123]);assert.deepEqual(f.output,f.data);assert.equal(f.records.at(-1),"end");
});
test("binary cancellation never publishes",async()=>{
 const f=await downloadFixture({binary:true,cancelAt:192*1024});assert.deepEqual(f.reasons,["cancelled"]);assert.ok(!f.records.includes("end"));assert.equal(f.fetchCount,1);
});
test("stalled initial headers time out and retry",async()=>{
 const f=await downloadFixture({binary:true,stallFirst:true});assert.equal(f.fetchCount,2);assert.deepEqual(f.output,f.data);assert.equal(f.records.at(-1),"end");
});
test("HTML authentication/error response is not saved as ZIP",async()=>{
 const f=await downloadFixture({binary:true,html:true});assert.deepEqual(f.reasons,["unexpected response"]);assert.equal(f.output.length,0);assert.ok(!f.records.includes("end"));
});

test("diagnostics identify a header failure before any WebView or bridge bytes",async()=>{
 const f=await downloadFixture({binary:true,allFail:true});const m=f.metrics.at(-1);
 assert.equal(m.kind,"abort");assert.equal(m.reason,"network headers");assert.equal(m.requests,3);
 assert.equal(m.webBytes,0);assert.equal(m.sentBytes,0);assert.equal(m.httpStatus,0);
});
test("diagnostics preserve cumulative read and sent bytes across clean retries",async()=>{
 const f=await downloadFixture({binary:true,breakAt:900123,noEtag:true});const m=f.metrics.at(-1);
 assert.equal(m.kind,"end");assert.equal(m.requests,2);assert.equal(m.webBytes,f.data.length+900123);
 assert.equal(m.sentBytes,f.data.length+768*1024);assert.equal(m.httpStatus,200);
 assert.equal(m.previousFailure,"network body");assert.deepEqual(f.output,f.data);
});
test("diagnostics distinguish read bytes from queued bytes on a truncated blob",async()=>{
 const f=await downloadFixture({binary:true,blob:true,truncate:true,size:100000});const m=f.metrics.at(-1);
 assert.equal(m.kind,"abort");assert.equal(m.stage,"body");assert.equal(m.webBytes,99999);assert.equal(m.sentBytes,0);
});

test("revoked original Blob downloads 24 MiB without any second fetch",async()=>{
 const f=await downloadFixture({binary:true,captured:true,revoked:true,size:24*1024*1024+137});const m=f.metrics.at(-1);
 assert.equal(m.kind,"end");assert.equal(m.source,"blob-direct");assert.equal(m.requests,0);assert.equal(m.httpStatus,0);
 assert.equal(f.fetchCount,0);assert.equal(m.webBytes,f.data.length);assert.deepEqual(f.output,f.data);
});
test("revoked original Blob works over legacy Base64 and cancellation is honored",async()=>{
 const f=await downloadFixture({captured:true,revoked:true});assert.equal(f.fetchCount,0);assert.deepEqual(f.output,f.data);
 const c=await downloadFixture({binary:true,captured:true,revoked:true,cancelAt:768*1024});
 assert.equal(c.fetchCount,0);assert.deepEqual(c.reasons,["cancelled"]);assert.ok(!c.records.includes("end"));
});
test("uncaptured Blob failure is labeled separately from HTTP failure",async()=>{
 const f=await downloadFixture({binary:true,blob:true,allFail:true});const m=f.metrics.at(-1);
 assert.equal(m.source,"blob-url");assert.equal(m.reason,"blob unavailable");assert.equal(m.requests,1);assert.equal(m.webBytes,0);
});

test('continuous typing defers expensive scans but observes state within a bound',()=>{
 const f=fixture(),before=f.counts().queries;
 for(let i=0;i<12;i++){f.input();f.nativeSnapshot();f.advance(100);}
 // One title lookup is allowed on the first native snapshot, no full scan.
 assert.ok(f.counts().queries-before<=1);
 for(let i=0;i<6;i++){f.input();f.nativeSnapshot();f.advance(100);}
 assert.ok(f.counts().queries-before>1);
 f.submit();f.change('BUSY');assert.equal(f.out.at(-1),'BUSY');
});
test('long history checks visibility only for the latest matching message',()=>{
 const f=fixture();const before=f.counts().rects;f.change('LONG_REPLY');
 assert.ok(f.counts().rects-before<12);
});
test('native snapshots reuse the observer result instead of rescanning',()=>{
 const f=fixture();f.nativeSnapshot();const before=f.counts().queries;
 for(let i=0;i<30;i++)f.nativeSnapshot();
 assert.equal(f.counts().queries,before);
 f.advance(1000);f.nativeSnapshot();assert.ok(f.counts().queries>before);
});
test('old-turn rendering uses non-destructive CSS and leaves recent turns live',()=>{
 assert.match(source,/:nth-last-child\(n\+9 of /);
 assert.match(source,/content-visibility: auto; contain-intrinsic-block-size: auto 320px/);
 assert.match(source,/if\(!enabled\)\{renderStyle\?\.remove\(\)/);
});

test('new submitted user turn tracks generation even without a stop button',()=>{
 const f=fixture();f.submit();f.change('USER_TURN');assert.equal(f.out.at(-1),'BUSY');
 f.advance(8000);f.change('INFERRED_PARTIAL');f.advance(8000);assert.equal(f.snapshot(),'BUSY');
 f.change('INFERRED_TERMINAL');f.advance(1799);assert.equal(f.out.at(-1),'BUSY');
 f.advance(1);assert.equal(f.out.at(-1),'READY');assert.equal(f.readReply().revision,1);
});
test('a forced native mini snapshot bypasses the cached status',()=>{
 const f=fixture();const before=f.counts().queries;
 f.nativeSnapshot(true);assert.ok(f.counts().queries>before);
});
test('an unrelated navigation does not report a previous inferred completion',()=>{
 const f=fixture();f.submit();f.change('USER_TURN');f.loc.href='https://chatgpt.com/c/other';
 f.change('INFERRED_TERMINAL');f.advance(5000);assert.notEqual(f.out.at(-1),'READY');
});

test('mini monitor detects semantic controls without layout rectangles',()=>{
 const f=fixture();f.clip();f.nativeSnapshot(true,"doc",true);f.change('BUSY');
 assert.equal(f.nativeSnapshot(true,"doc",true).phase,'BUSY');
 f.change('IDLE');f.advance(1800);
 const s=f.nativeSnapshot(true,"doc",true);assert.equal(s.phase,'READY');assert.equal(s.token,'doc');assert.ok(s.sequence>=3);
});
test('native polling finishes a stable response when JS timers are suspended',()=>{
 const f=fixture();f.change('BUSY');f.change('IDLE');f.dropTimers();
 f.advance(1800);assert.equal(f.nativeSnapshot(true,"doc",true).phase,'READY');
});
test('fast assistant response after send is not missed when user turn was not sampled',()=>{
 const f=fixture();f.submit();f.change('INFERRED_TERMINAL');assert.equal(f.out.at(-1),'BUSY');
 f.advance(1800);assert.equal(f.snapshot(),'READY');assert.equal(f.readReply().revision,1);
});

test('status diagnostics report semantic evidence without transcript or URL',()=>{
 const f=fixture();f.submit();f.change('USER_TURN');
 const d=f.nativeSnapshot(true,"doc",true).diagnostic;
 assert.equal(d.role,"user");assert.equal(d.sendCount,1);assert.equal(d.busySeen,true);
 assert.equal(d.composer,true);assert.equal(d.mini,true);
 assert.ok(!JSON.stringify(d).includes("New prompt"));
 assert.ok(!JSON.stringify(d).includes("u-new"));
 assert.ok(!JSON.stringify(d).includes("https://"));
});
test('a user message is not evidence of an assistant reply',()=>{
 const f=fixture();f.submit();f.change('USER_TURN');
 assert.equal(f.nativeSnapshot(true).diagnostic.responseSeen,false);
});
