const test=require('node:test');
const assert=require('node:assert/strict');
const vm=require('node:vm');
const fs=require('node:fs');
const source=fs.readFileSync('app/src/main/assets/browser.js','utf8');
function fixture(initialUrl='https://chatgpt.com/c/1',bridge=true,mediaDevices=undefined){
 let state='IDLE',now=0,next=1,observer,periodic,agentUser=null,agentResponse=null;
 const timers=new Map(),out=[],mediaErrors=[];
 const el={getClientRects:()=>[{}],innerText:'network error'};
 const loc={hostname:'chatgpt.com',href:initialUrl,origin:'https://chatgpt.com'};
 class Anchor{click(){}}
 const w={FloatingBridge:{postMessage:v=>{const o=JSON.parse(v);if(o.kind==='phase')out.push(o.value);if(o.kind==='media-error')mediaErrors.push(o)}}};w.top=w;if(!bridge)delete w.FloatingBridge;
 const ctx={window:w,location:loc,navigator:{mediaDevices},HTMLAnchorElement:Anchor,
  Date:{now:()=>now},
  document:{documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s==='[data-message-author-role]'&&agentUser&&['AGENT_REPLY','AGENT_REPLY_NO_TERMINAL','AGENT_TEAM_REPLY'].includes(state)){
     const response=agentResponse??(state==='AGENT_TEAM_REPLY'?'Ready\n[FB_TEAM:0123456789abcdef0123456789abcdef:READY:{}]':'Working\n[FB_START:0123456789abcdef0123456789abcdef:WAKE:10]');
     return [agentUser,{...el,innerText:response,textContent:response,getAttribute:k=>k==='data-message-author-role'?'assistant':k==='data-message-id'?'assistant-new':null,closest:()=>({querySelector:()=>state==='AGENT_REPLY'?el:null})}];
   }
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
  setTimeout:(cb,delay)=>{const id=next++;timers.set(id,{cb,due:now+delay});return id},
  clearTimeout:id=>timers.delete(id),setInterval:cb=>{periodic=cb;return 1}
 };
 vm.runInNewContext(source,ctx);
 function advance(ms){const until=now+ms;while(true){const match=[...timers.entries()].filter(([,v])=>v.due<=until).sort((a,b)=>a[1].due-b[1].due)[0];if(!match)break;timers.delete(match[0]);now=match[1].due;match[1].cb();}now=until;}
 return{out,loc,mediaErrors,v2:()=>w.__floatingV2Snapshot(),diagnostics:()=>w.__floatingDiagnostics(),scanStatus:()=>w.__floatingSnapshot().agentScanStatus,identity:(ticket)=>w.__floatingSnapshot(false,false,ticket).identity,readReply:(key)=>w.__floatingReadReply(key),setAgent:(key)=>w.__floatingSetPromptHook({scope:'chatgpt.com'+loc.href.replace(/^https:\/\/[^/]+/,'').split(/[?#]/)[0].replace(/\/$/,'').replace(/^$/,'/'),prefix:'',suffix:'',agentKey:key}),agentResponse(text){agentResponse=text},agentUser(text,attrs={}){agentUser={...el,innerText:text,textContent:text,getAttribute:k=>k==='data-message-author-role'?'user':attrs[k]??null,compareDocumentPosition:()=>4};},prepare:(url,revision,text)=>w.__floatingQuickPrepare(url,revision,text),snapshot:()=>w.__floatingPhase(),change(s){state=s;observer();advance(180)},advance,tick(){periodic()}};
}
test('diagnostic export reports command type without transcript or capability',()=>{
 const f=fixture(),key='0123456789abcdef0123456789abcdef';
 f.setAgent(key);f.agentUser('private user text [FB_CAP:'+key+']');
 f.agentResponse('private assistant text\nFB SIGNAL secret note');
 f.change('AGENT_REPLY');
 const result=f.diagnostics(),encoded=JSON.stringify(result);
 assert.equal(result.command,'SIGNAL');
 assert.equal(result.grant,true);
 assert.ok(!encoded.includes(key)&&!encoded.includes('private')&&!encoded.includes('secret note'));
 assert.ok(Array.isArray(result.nodes));
});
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

test('AI grant recognizes flattened marker and a stable turn id',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task [FB_CAP:'+key+'] protocol',{'data-turn-id':'turn-1'});
 f.change('BUSY');f.change('AGENT_REPLY');f.advance(1800);
 const reply=f.readReply(key);assert.equal(reply.agentGrant,true);assert.equal(reply.userMessageId,'turn-1');
 assert.equal(f.readReply('ffffffffffffffffffffffffffffffff').agentGrant,false);
});
test('AI terminal reply recovers without busy only after fresh matching grant',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task\n[FB_CAP:'+key+']\nprotocol');
 f.change('AGENT_REPLY');assert.equal(f.readReply(key),null);
 f.advance(1800);f.tick();const reply=f.readReply(key);
 assert.equal(reply.agentGrant,true);assert.match(reply.userMessageId,/^content:/);
 assert.equal(f.readReply(key).revision,reply.revision);
});
test('AI exact command recovers with idle composer and no terminal controls',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task [FB_CAP:'+key+'] protocol',{'data-turn-id':'turn-fresh'});
 f.change('AGENT_REPLY_NO_TERMINAL');f.advance(4499);assert.equal(f.readReply(key),null);
 f.advance(1);f.tick();const reply=f.readReply(key);
 assert.equal(reply.agentGrant,true);assert.equal(reply.revision,1);
});
test('status exposes verification during existing response stability window without authorizing early',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task [FB_CAP:'+key+'] protocol',{'data-turn-id':'visible-progress'});
 f.change('BUSY');f.change('AGENT_TEAM_REPLY');
 assert.match(f.scanStatus(),/:settling$/);
 assert.equal(f.readReply(key),null);
 f.advance(1800);assert.ok(f.readReply(key));
 assert.doesNotMatch(f.scanStatus(),/:settling$/);
});
test('team command without action controls needs a fresh capability and stable completion',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task [FB_CAP:'+key+'] protocol',{'data-turn-id':'team-fresh'});
 f.change('AGENT_TEAM_REPLY');f.advance(4499);assert.equal(f.readReply(key),null);
 f.advance(1);f.tick();assert.equal(f.readReply(key).agentGrant,true);
 assert.match(f.readReply(key).text,/FB_TEAM/);
 const g=fixture();g.setAgent(key);g.agentUser('Task [FB_CAP:ffffffffffffffffffffffffffffffff] protocol');
 g.change('AGENT_TEAM_REPLY');g.advance(5000);g.tick();assert.equal(g.readReply(key),null);
});
test('compact command still requires a matching fresh grant',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task [FB_CAP:'+key+']',{'data-turn-id':'short-fresh'});
 f.agentResponse('FB HELP');f.change('AGENT_REPLY_NO_TERMINAL');f.advance(4500);f.tick();
 assert.equal(f.readReply(key).agentFreshUserGrant,true);
 const bad=fixture();bad.setAgent(key);bad.agentUser('Task without grant');bad.agentResponse('FB HELP');
 bad.change('AGENT_REPLY_NO_TERMINAL');bad.advance(5000);bad.tick();assert.equal(bad.readReply(key),null);
});
test('compact loop reply reports only matching wake step',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('[FB_WAKE:'+key+':7] Continue',{'data-turn-id':'wake7'});
 f.agentResponse('FB LOOP 60');f.change('AGENT_REPLY_NO_TERMINAL');f.advance(4500);f.tick();
 const reply=f.readReply(key);assert.equal(reply.wakeStep,7);assert.equal(reply.agentFreshUserGrant,false);
 assert.equal(f.readReply('ffffffffffffffffffffffffffffffff').wakeStep,-1);
});
test('old grant visible before configuration is not a fresh completion',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.agentUser('Task [FB_CAP:'+key+'] protocol');f.change('AGENT_REPLY');f.setAgent(key);
 f.advance(2500);f.tick();assert.equal(f.readReply(key),null);
});
test('terminal reply without matching grant cannot recover without busy',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task [FB_CAP:ffffffffffffffffffffffffffffffff] protocol');f.change('AGENT_REPLY');
 f.advance(2500);f.tick();assert.equal(f.readReply(key),null);
});

function sendFixture(initial="ready",initialUrl="https://chatgpt.com/c/1"){
 let state="idle",time=0,id=0,clicks=0,insertions=0;
 const timers=new Map(),listeners={};let boundary=null,selectionTarget=null;
 const loc={hostname:"chatgpt.com",href:initialUrl,origin:"https://chatgpt.com"};
 const attrs=(obj)=>k=>obj[k]??null;
 const visible=()=>[{}];
 const reply={id:"a1",getClientRects:visible,getAttribute:attrs({"data-message-role":"assistant"}),innerText:"Yeni cevap",textContent:"Yeni cevap"};
 const user={id:"u2",getClientRects:visible,getAttribute:attrs({"data-message-role":"user"}),innerText:"",textContent:""};
 let attachment=false,buttonEnabled=true,sendMode="normal",insertMode="normal",projectForm=false,submits=0,paired=false;
 const send={getClientRects:visible,get disabled(){return !buttonEnabled},getAttribute:k=>projectForm?({"data-composer-primary-action":"","type":"submit","aria-label":"Gönder"}[k]??null):({"data-testid":"composer-submit-button","aria-label":"Send message"}[k]??null),click(){clicks++;if(sendMode==="no-op")return;if(sendMode==="different"){user.innerText=user.textContent="Different";editor.innerText="";state="sent";return}if(sendMode==="hidden"){editor.innerText="";state="busy";return}if(sendMode==="silent"){editor.innerText="";state="idle";return}user.innerText=user.textContent=editor.innerText;editor.innerText="";state="sent"}};
 const area={querySelectorAll:()=>[send],querySelector:()=>attachment?{}:null,
   getAttribute:k=>projectForm?({"data-composer-placement":"home","data-chatgpt-composer":""}[k]??null):null,
   requestSubmit(button){assert.equal(button,send);submits++;if(sendMode==="no-op")return;user.innerText=user.textContent=editor.innerText;editor.innerText="";state="sent"}};

 let editor={tagName:"DIV",getClientRects:visible,getAttribute:attrs({}),innerText:"",focus(){},closest:()=>area};
 const errors=[];
 const w={FloatingBridge:{postMessage(v){const o=JSON.parse(v);if(o.kind==="prompt-hook-error")errors.push(o.reason)}}};w.top=w;
 // Model a full DOM Range separately from a collapsed start/end caret.
 w.getSelection=()=>({removeAllRanges(){boundary=null;selectionTarget=null},addRange(r){selectionTarget=r.target;boundary=r.collapsed?r.start:"all"},rangeCount:selectionTarget?1:0});
 const doc={documentElement:{},title:"Test",addEventListener(name,fn){(listeners[name]??=[]).push(fn)},createRange(){return {target:null,collapsed:false,selectNodeContents(target){this.target=target;this.collapsed=false},collapse(start){this.collapsed=true;this.start=start}}},querySelectorAll(s){
   if(s==="[data-message-role]")return state==="idle"||state==="busy"?[]:state==="sent"?[reply,user]:paired?[user,reply]:[reply];
   if(s.includes("stop-button"))return state==="busy"?[{getClientRects:visible}]:[];
   if(s.includes("prompt-textarea"))return !projectForm||s.includes('form[data-chatgpt-composer]')?[editor]:[];
   if(projectForm&&s.includes('form[data-chatgpt-composer]')&&s.includes('contenteditable'))return [editor];
   return [];
 },execCommand(cmd,ui,text){if(cmd!=="insertText")return false;insertions++;if(selectionTarget)assert.equal(selectionTarget,editor);
   editor.innerText=boundary===null||boundary==="all"&&insertMode!=="selection-ignored"?text:boundary===true?text+editor.innerText:editor.innerText+text;boundary=null;selectionTarget=null;
   if(insertMode==="hook-paragraphs"){const lines=editor.innerText.split("\n");editor.nodeType=1;editor.childNodes=lines.map(line=>({nodeType:1,tagName:"P",childNodes:line?[{nodeType:3,nodeValue:line}]:[{nodeType:1,tagName:"BR",childNodes:[]}]}));editor.innerText=lines.join("\n\n");return false;}
   if(insertMode==="paragraphs"){const lines=text.split("\n");editor.nodeType=1;editor.childNodes=lines.map(line=>({nodeType:1,tagName:"P",childNodes:line?[{nodeType:3,nodeValue:line}]:[{nodeType:1,tagName:"BR",childNodes:[]}]}));editor.innerText=lines.join("\n\n");}
   if(insertMode==="false-but-inserted")return false;
   if(insertMode==="settles-later"){editor.innerText="Pending";timers.set(++id,{fn:()=>{editor.innerText=text},at:time+200});}
   return true}};
 class Anchor{click(){}}
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,HTMLAnchorElement:Anchor,Date:{now:()=>time},
   MutationObserver:class{observe(){}},setInterval(){return 1},setTimeout(fn,ms){timers.set(++id,{fn,at:time+ms});return id},clearTimeout(i){timers.delete(i)}});
 function advance(ms){const end=time+ms;while(true){const hit=[...timers.entries()].filter(([,x])=>x.at<=end).sort((a,b)=>a[1].at-b[1].at)[0];if(!hit)break;timers.delete(hit[0]);time=hit[1].at;hit[1].fn()}time=end}
 if(initial==="ready"){state="busy";w.__floatingPhase();state="reply";w.__floatingPhase();advance(1800);}else{state=initial;w.__floatingPhase();}
 const r=w.__floatingReadReply();
 function intent(kind,target,extra={}){let stopped=false,prevented=false;const ev={target,isTrusted:true,...extra,preventDefault(){prevented=true},stopImmediatePropagation(){stopped=true}};for(const fn of listeners[kind]||[]){fn(ev);if(stopped)break}if(!prevented&&(kind==="click"||kind==="submit"))send.click();return prevented}
 return {r,w,get editor(){return editor},pairUser(text){paired=true;user.innerText=user.textContent=text;},replaceEditor(text=editor.innerText){editor={...editor,innerText:text,childNodes:undefined}},errors,loc,user,setProjectForm(v){projectForm=v},submissions:()=>submits,click:()=>intent("click",send),submit:()=>intent("submit",area,{submitter:send}),key:(extra={})=>intent("keydown",editor,{key:"Enter",...extra}),setAttachment(v){attachment=v},setButton(v){buttonEnabled=v},setSendMode(v){sendMode=v},setInsertMode(v){insertMode=v},change(v){state=v;w.__floatingPhase()},advance,counts:()=>({clicks,insertions}),prepare:(msg)=>w.__floatingQuickPrepare(loc.href,r.revision,msg)};
}
test("quick send verifies exact draft and clicks only once",()=>{
 const f=sendFixture();assert.equal(f.r.text,"Yeni cevap");assert.equal(f.prepare("Devam et"),"PREPARED");
 f.setButton(false);assert.equal(f.w.__floatingQuickCommit(),"WAIT_BUTTON");assert.equal(f.counts().clicks,0);
 f.setButton(true);assert.equal(f.w.__floatingQuickCommit(),"WAIT");assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.equal(f.w.__floatingQuickStatus(),"SENT");assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("automated unanswered click expires without replay or clearing the draft",()=>{
 const f=sendFixture();f.setSendMode("no-op");
 assert.equal(f.prepare("First attempt"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");
 f.advance(11999);assert.equal(f.w.__floatingQuickStatus(),"WAIT");
 f.advance(1);assert.equal(f.w.__floatingQuickStatus(),"UNCERTAIN");
 assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.equal(f.editor.innerText,"First attempt");assert.equal(f.counts().clicks,1);
 assert.equal(f.prepare("Different request"),"DRAFT_EXISTS");
 f.editor.innerText="";assert.equal(f.prepare("Different request"),"PREPARED");
 assert.equal(f.counts().clicks,1);
});
test("quick multiline wake accepts exact paragraph text even when insertion reports false",()=>{
 const f=sendFixture();f.setInsertMode("hook-paragraphs");
 const msg="[FB_WAKE:"+"a".repeat(32)+":1] Kontrol et.\n\nA1: Bekliyor.\n\nA2: Bekliyor.";
 assert.equal(f.prepare(msg),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");
 // Simulate a visible new user turn with the actual plain-text content.
 f.user.innerText=f.user.textContent=msg;
 assert.equal(f.w.__floatingQuickStatus(),"SENT");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("quick multiline wake waits for exact delayed insertion without replay",()=>{
 const f=sendFixture();f.setInsertMode("settles-later");
 const msg="Kontrol et.\n\nA1: Bekliyor.";
 assert.equal(f.prepare(msg),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT_INSERT");
 assert.equal(f.counts().clicks,0);f.advance(200);
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");
 assert.equal(f.w.__floatingQuickStatus(),"SENT");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("quick multiline wake refuses a changed paragraph draft",()=>{
 const f=sendFixture();f.setInsertMode("paragraphs");
 assert.equal(f.prepare("One\nTwo"),"PREPARED");
 f.editor.innerText="Changed";f.editor.childNodes=[{nodeType:3,nodeValue:"Changed"}];
 assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.equal(f.counts().clicks,0);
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

async function downloadFixture({size=5*1024*1024+137,breakAt=0,truncate=false,blob=false,rejectChunk=false,firstFails=false,noEtag=false,cancelAt=0,binary=false,stallFirst=false,html=false,allFail=false,captured=false,revoked=false,delayedName="",host="colab.research.google.com",fileName="test.zip",blobMime="application/zip"}={}){
 const data=Buffer.alloc(size);
 for(let i=0;i<data.length;i++)data[i]=(i*31+(i>>>8))&255;
 const loc={hostname:host,href:"https://"+host+"/test",origin:"https://"+host};
 const records=[],output=[],ranges=[],reasons=[],metrics=[],names=[];let outstanding=0,maxOutstanding=0,received=0,resolveHeaders,rejectHeaders,fetchCount=0,binaryCount=0;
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
   records.push(o.kind);if(o.kind==="begin")names.push(o.name);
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
 if(captured){url=PageURL.createObjectURL(new Blob([data],{type:html?"text/html":blobMime}));if(revoked)PageURL.revokeObjectURL(url);}
 if(delayedName){const a=new Anchor();a.href=url;a.download=delayedName;a.click();}
 const promise=w.__floatingDownload(url,delayedName?"download.bin":fileName);
 assert.equal(records[0],"begin");
 if(!captured){if(firstFails||allFail)rejectHeaders(new TypeError("first request failed"));else if(!stallFirst)resolveHeaders(response(0,breakAt>0));}
 await promise;
 return {records,output:Buffer.concat(output),data,ranges,maxOutstanding,fetchCount,reasons,binaryCount,metrics,names};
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

test("delayed native download retains the original explicit anchor name",async()=>{
 const f=await downloadFixture({binary:true,captured:true,revoked:true,delayedName:"şehir-atlası.zip",size:1024});
 assert.deepEqual(f.names,["şehir-atlası.zip"]);assert.deepEqual(f.output,f.data);assert.equal(f.fetchCount,0);
});

test("context paste is staged in chunks and never clicks send",()=>{
 const f=sendFixture(),send=(op,extra={})=>f.w.__floatingContextPaste({op,id:"draft",url:f.loc.href,...extra});
 assert.equal(send("begin",{total:11}),"OK");
 assert.equal(send("chunk",{offset:0,text:"Merhaba "}),"OK");
 assert.equal(send("chunk",{offset:8,text:"dün"}),"OK");
 assert.equal(send("end"),"PASTED");
 assert.equal(f.editor.innerText,"Merhaba dün");assert.deepEqual(f.counts(),{clicks:0,insertions:1});
});
test("context paste refuses an existing draft and a draft edited during transfer",()=>{
 const f=sendFixture(),send=(op,extra={})=>f.w.__floatingContextPaste({op,id:"draft",url:f.loc.href,...extra});
 f.editor.innerText="Benim taslağım";assert.equal(send("begin",{total:3}),"DRAFT_OR_BUSY");
 f.editor.innerText="";assert.equal(send("begin",{total:3}),"OK");assert.equal(send("chunk",{offset:0,text:"abc"}),"OK");
 f.editor.innerText="Yeni taslak";assert.equal(send("end"),"DRAFT_OR_BUSY");assert.equal(f.editor.innerText,"Yeni taslak");
 assert.deepEqual(f.counts(),{clicks:0,insertions:0});
});
test("context paste rejects incorrect offsets and navigation",()=>{
 const f=sendFixture(),url=f.loc.href,send=(op,extra={})=>f.w.__floatingContextPaste({op,id:"draft",url,...extra});
 assert.equal(send("begin",{total:3}),"OK");assert.equal(send("chunk",{offset:1,text:"abc"}),"INVALID");
 f.loc.href="https://chatgpt.com/c/other";assert.equal(send("end"),"STALE");assert.equal(f.counts().clicks,0);
});

test("context source transfers acknowledged Unicode-safe chunks without network or downloads",async()=>{
 const records=[],loc={hostname:"chatgpt.com",href:"https://chatgpt.com/c/1",origin:"https://chatgpt.com"};
 const bridge={postMessage(raw){const o=JSON.parse(raw);if(o.kind.startsWith("context-")){records.push(o);Promise.resolve().then(()=>bridge.onmessage({data:o.ack+"|1"}));}}};
 const w={FloatingBridge:bridge};w.top=w;
 class Anchor{click(){}}
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},HTMLAnchorElement:Anchor,
   document:{documentElement:{},addEventListener(){},querySelectorAll(){return[];}},
   MutationObserver:class{observe(){}},setTimeout(){return 1},clearTimeout(){},setInterval(){return 1}});
 const text="a".repeat(16383)+"😀"+("Türkçe ".repeat(4000));
 await w.__floatingContextSend("ticket",loc.href,text);
 assert.equal(records[0].kind,"context-begin");assert.equal(records[0].total,text.length);
 const chunks=records.filter(o=>o.kind==="context-chunk");
 assert.equal(chunks[0].text.length,16383);assert.equal(chunks.map(o=>o.text).join(""),text);
 let offset=0;for(const chunk of chunks){assert.equal(chunk.offset,offset);assert.ok(chunk.text.length<=16384);offset+=chunk.text.length;}
 assert.equal(records.at(-1).kind,"context-end");
});

test("manual history clock resumes through native wake without firing JS timers",async()=>{
 const records=[],loc={hostname:"chatgpt.com",href:"https://chatgpt.com/c/1",origin:"https://chatgpt.com"};
 const bridge={postMessage(raw){const o=JSON.parse(raw);if(o.kind.startsWith("history-"))records.push(o);}};
 const w={FloatingBridge:bridge};w.top=w;
 class Anchor{click(){}}
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},HTMLAnchorElement:Anchor,
   document:{documentElement:{},addEventListener(){},querySelectorAll(){return[];}},
   MutationObserver:class{observe(){}},setTimeout(){return 1},clearTimeout(){},setInterval(){return 1}});
 const begin=w.__floatingHistoryClock("begin","ticket",loc.href);
 bridge.onmessage({data:records.at(-1).ack+"|1"});await begin;
 let completed=false;
 const wait=w.__floatingHistoryClock("wait","ticket",loc.href,350).then(()=>{completed=true});
 await Promise.resolve();assert.equal(completed,false);assert.equal(records.at(-1).ms,350);
 w.__floatingHistoryWake(records.at(-1).ack,true);await wait;assert.equal(completed,true);
 const end=w.__floatingHistoryClock("end","ticket",loc.href);bridge.onmessage({data:records.at(-1).ack+"|1"});await end;
 assert.deepEqual(records.map(o=>o.kind),["history-begin","history-wait","history-end"]);
});

test("Hy3D revoked GLB blob keeps filename and exact bytes without fetching again",async()=>{
 const f=await downloadFixture({host:"hy3d.dev",binary:true,captured:true,revoked:true,blobMime:"model/gltf-binary",delayedName:"hy3d-model.glb",size:2*1024*1024+13});
 assert.deepEqual(f.output,f.data);assert.equal(f.fetchCount,0);assert.equal(f.names[0],"hy3d-model.glb");assert.equal(f.records.at(-1),"end");
});
test("GLB blob MIME restores missing default filename and HTML is rejected",async()=>{
 const f=await downloadFixture({host:"hy3d.dev",binary:true,captured:true,revoked:true,blobMime:"model/gltf-binary",fileName:"download.bin",size:4096});
 assert.equal(f.names[0],"model.glb");assert.deepEqual(f.output,f.data);
 const bad=await downloadFixture({host:"hy3d.dev",binary:true,captured:true,revoked:true,html:true,fileName:"model.glb",size:256});
 assert.deepEqual(bad.reasons,["unexpected response"]);assert.ok(!bad.records.includes("end"));
});

test("unknown HTTPS sites support the same binary Blob transfer without chat tools",async()=>{
 const f=await downloadFixture({host:"arbitrary.example",binary:true,captured:true,revoked:true,delayedName:"asset.glb",blobMime:"model/gltf-binary",size:786437});
 assert.equal(f.names[0],"asset.glb");assert.equal(f.fetchCount,0);assert.deepEqual(f.output,f.data);
});
test("bridge script stays inactive on insecure documents and subframes",()=>{
 class Anchor{click(){}}
 for(const [href,main] of [["http://example.test/",true],["https://example.test/",false]]){
   const w={};w.top=main?w:{};
   vm.runInNewContext(source,{window:w,location:{href},HTMLAnchorElement:Anchor});
   assert.equal(w.__floatingBrowserInstalled,undefined);
   assert.equal(w.__floatingDownload,undefined);
 }
});

test("native input sends first message once and confirms new chat route",()=>{
 const f=sendFixture("idle","https://chatgpt.com/");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"First message\nTürkçe"),"PREPARED");
 assert.deepEqual(f.counts(),{clicks:0,insertions:1});
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");
 f.loc.href="https://chatgpt.com/c/first";
 assert.equal(f.w.__floatingQuickStatus(),"SENT");
 assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("native input refuses busy state, existing draft, attachment and changed route",()=>{
 const busy=sendFixture("busy");
 assert.equal(busy.w.__floatingNativePrepare(busy.loc.href,"Test"),"STALE");
 const f=sendFixture("idle");f.editor.innerText="Web draft";
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Test"),"DRAFT_EXISTS");
 f.editor.innerText="";f.setAttachment(true);
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Test"),"DRAFT_EXISTS");
 f.setAttachment(false);
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Test"),"PREPARED");
 f.loc.href="https://chatgpt.com/c/other";
 assert.equal(f.w.__floatingQuickCommit(),"STALE");assert.equal(f.counts().clicks,0);
});
test("manual native messages accept long text without weakening quick reply limits",()=>{
 const f=sendFixture();const message="x".repeat(16000);
 assert.equal(f.prepare(message),"STALE");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,message),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");assert.equal(f.w.__floatingQuickStatus(),"SENT");
});
test("manual send never confirms another existing conversation",()=>{
 const f=sendFixture("idle");assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Test"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");f.loc.href="https://chatgpt.com/c/other";
 assert.equal(f.w.__floatingQuickStatus(),"UNCERTAIN");
});

test("native send confirms a busy empty composer even when the user turn is not mounted",()=>{
 const f=sendFixture("idle");f.setSendMode("hidden");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Deneme","first"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("first"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("first"),"SENT");
 f.change("reply");f.advance(1800);
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Second","second"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("first"),"STALE");
 assert.equal(f.counts().clicks,1);
});
test("native send remembers busy acceptance across a short response",()=>{
 const f=sendFixture("idle");f.setSendMode("hidden");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Test","one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 f.change("busy");f.change("reply");f.advance(1800);
 assert.equal(f.w.__floatingQuickStatus("one"),"SENT");
});
test("uncertain native send releases only its own token without clicking again",()=>{
 const f=sendFixture("idle");f.setSendMode("silent");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"First","one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("one"),"WAIT");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Second","two"),"PENDING");
 assert.equal(f.w.__floatingNativeRelease("other"),false);
 assert.equal(f.w.__floatingNativeRelease("one"),true);
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Second","two"),"PREPARED");
 assert.equal(f.w.__floatingNativeRelease("one"),false);
 assert.equal(f.w.__floatingQuickCommit("one"),"STALE");
 assert.equal(f.counts().clicks,1);
});
test("native send does not mistake an unchanged draft or different user turn for acceptance",()=>{
 const f=sendFixture("idle");f.setSendMode("no-op");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Test","one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("one"),"WAIT");
 assert.equal(f.w.__floatingNativeRelease("one"),true);
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"New","two"),"DRAFT_EXISTS");
 const g=sendFixture("idle");g.setSendMode("different");
 assert.equal(g.w.__floatingNativePrepare(g.loc.href,"Test","one"),"PREPARED");
 assert.equal(g.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(g.w.__floatingQuickStatus("one"),"WAIT");
});

test("web hook prefixes actual user send once and preserves the verified native send path",()=>{
 const f=sendFixture("idle");
 assert.equal(f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"Instruction\n\n",suffix:""}),true);
 f.editor.innerText="Message";
 assert.equal(f.click(),true);assert.equal(f.editor.innerText,"Instruction\n\nMessage");
 assert.equal(f.counts().clicks,0);
 f.click();f.advance(40);
 assert.equal(f.user.innerText,"Instruction\n\nMessage");assert.equal(f.counts().clicks,1);
 const native=sendFixture();
 native.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"Instruction\n\n",suffix:""});
 assert.equal(native.prepare("FB_WAKE unchanged"),"PREPARED");
 assert.equal(native.w.__floatingQuickCommit(),"WAIT");
 assert.equal(native.user.innerText,"FB_WAKE unchanged");
});
test("web hook handles standard submit, Enter without forcing send, and retries without duplicates",()=>{
 const f=sendFixture("idle");
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"Before ",suffix:" after"});
 f.editor.innerText="Message";
 assert.equal(f.key({isComposing:true}),false);assert.equal(f.editor.innerText,"Message");
 assert.equal(f.key({shiftKey:true}),false);assert.equal(f.editor.innerText,"Message");
 assert.equal(f.key(),false);assert.equal(f.editor.innerText,"Message");
 assert.equal(f.counts().clicks,0);
 f.submit();f.advance(40);
 assert.equal(f.user.innerText,"Before Message after");assert.equal(f.counts().clicks,1);
});
test("dynamic agent context refresh freezes exactly one authorized hook per send intent",()=>{
 const f=sendFixture("idle"),scope="chatgpt.com/c/1",agentKey="a".repeat(32);
 const set=suffix=>f.w.__floatingSetPromptHook({scope,prefix:"Rule ",suffix,agentKey,policy:"static"});
 set(" [A: WAITING]");f.editor.innerText="Message";f.click();
 set(" [A: WORKING]");f.advance(40);
 assert.equal(f.user.innerText,"Rule Message [A: WAITING]");assert.equal(f.counts().clicks,1);
 const g=sendFixture("idle");
 g.w.__floatingSetPromptHook({scope,prefix:"Rule ",suffix:" [A: WAITING]",agentKey,policy:"static"});
 g.editor.innerText="Message";g.click();g.setButton(false);g.advance(3000);
 assert.equal(g.counts().clicks,0);
 g.w.__floatingSetPromptHook({scope,prefix:"Rule ",suffix:" [A: WORKING]",agentKey,policy:"static"});
 g.setButton(true);g.click();g.advance(40);
 assert.equal(g.user.innerText,"Rule Message [A: WAITING]");assert.equal(g.counts().clicks,1);
});
test("changing actual user hook policy cancels prepared send without duplicating old wrapper",()=>{
 const f=sendFixture("idle"),scope="chatgpt.com/c/1";
 f.w.__floatingSetPromptHook({scope,prefix:"Old ",suffix:"",policy:"old"});
 f.editor.innerText="Message";f.click();
 f.w.__floatingSetPromptHook({scope,prefix:"New ",suffix:"",policy:"new"});f.advance(40);
 assert.equal(f.counts().clicks,0);f.click();f.advance(40);
 assert.equal(f.counts().clicks,0);assert.equal(f.editor.innerText,"Old Message");
 assert.deepEqual(f.errors,["context-changed","stale-hook-draft"]);
});
test("web hook cancels replay if chat or draft changes and never crosses route",()=>{
 const f=sendFixture("idle");
 assert.equal(f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/other",prefix:"Before ",suffix:""}),false);
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"Before ",suffix:""});
 f.editor.innerText="Message";f.click();
 f.editor.innerText="Changed";f.advance(40);assert.equal(f.counts().clicks,0);
 f.loc.href="https://chatgpt.com/c/other";f.click();
 assert.equal(f.user.innerText,"Changed");
});

test("native multiline hook accepts exact paragraph serialization, not arbitrary whitespace",()=>{
 const f=sendFixture("idle");f.setInsertMode("paragraphs");
 const msg="[KURAL] Asıl isteği çöz.\n\nDeneme 3";
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,msg,"one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.counts().clicks,1);
 const g=sendFixture("idle");g.setInsertMode("paragraphs");
 assert.equal(g.w.__floatingNativePrepare(g.loc.href,msg,"two"),"PREPARED");
 g.editor.innerText="Different";g.editor.childNodes=[{nodeType:3,nodeValue:"Different"}];
 assert.equal(g.w.__floatingQuickCommit("two"),"STALE");
 assert.equal(g.counts().clicks,0);
});
test("native insertion can settle without inserting or sending twice",()=>{
 const f=sendFixture("idle");f.setInsertMode("settles-later");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Hook\n\nMessage","one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT_INSERT");
 assert.equal(f.counts().clicks,0);f.advance(200);
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("one"),"SENT");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("native insertion checks actual text if execCommand reports false after insertion",()=>{
 const f=sendFixture("idle");f.setInsertMode("false-but-inserted");
 assert.equal(f.w.__floatingNativePrepare(f.loc.href,"Hook\n\nMessage","one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("one"),"SENT");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});

test("web multiline hook replays once after paragraph rendering and delayed button readiness",()=>{
 const f=sendFixture("idle");f.setInsertMode("hook-paragraphs");
 const plan={scope:"chatgpt.com/c/1",prefix:"[KURAL] Asıl isteği çöz.\n\n",suffix:""};
 f.w.__floatingSetPromptHook(plan);f.editor.innerText="Deneme";
 assert.equal(f.click(),true);assert.equal(f.counts().insertions,1);
 f.setButton(false);f.advance(40);assert.equal(f.counts().clicks,0);
 f.w.__floatingSetPromptHook(plan); // identical refresh must not cancel intent
 f.advance(300);assert.equal(f.counts().clicks,0);
 f.setButton(true);f.advance(150);
 assert.equal(f.counts().clicks,1);assert.equal(f.counts().insertions,1);
 assert.match(f.user.innerText,/^\[KURAL\] Asıl isteği çöz\.\n+Deneme$/);
 f.advance(3000);assert.equal(f.counts().clicks,1);
});
test("web hook never replays after bounded readiness timeout",()=>{
 const f=sendFixture("idle");
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"Before ",suffix:""});
 f.editor.innerText="Message";f.click();f.setButton(false);f.advance(3000);
 f.setButton(true);f.advance(3000);assert.equal(f.counts().clicks,0);
 assert.equal(f.editor.innerText,"Before Message");
 f.click();assert.equal(f.counts().clicks,1);assert.equal(f.counts().insertions,1);
});

test("four isolated chat contexts recognize only their own fresh team turns",()=>{
 const project="https://chatgpt.com/g/g-p-team/c/";
 const keys=["a","b","c","d"].map(v=>v.repeat(32));
 const tabs=keys.map((key,i)=>{const f=fixture(project+i);assert.equal(f.setAgent(key),true);return f});
 const deliver=(i,op,payload,turn)=>{
   const f=tabs[i],key=keys[i];
   f.agentUser("Task [FB_CAP:"+key+"] protocol",{"data-turn-id":turn});
   f.agentResponse("[FB_TEAM:"+key+":"+op+":"+JSON.stringify(payload)+"]");
   f.change("BUSY");f.change("AGENT_TEAM_REPLY");f.advance(1800);
   const reply=f.readReply(key);assert.ok(reply);assert.equal(reply.agentGrant,true);
   for(const other of keys.filter(k=>k!==key))assert.equal(f.readReply(other).agentGrant,false);
   assert.equal(reply.url,project+i);assert.equal(reply.userMessageId,turn);
   return reply;
 };
 const plan=deliver(0,"PLAN",{agents:[{id:"A1",role:"Code",task:"Implement"},{id:"A2",role:"Research",task:"Check"},{id:"A3",role:"Review",task:"Review",after:["A1","A2"]}]},"plan");
 assert.equal(tabs[1].readReply(keys[1]),null);
 deliver(1,"READY",{},"ready-1");deliver(2,"READY",{},"ready-2");
 assert.equal(tabs[3].readReply(keys[3]),null);
 deliver(1,"DONE",{note:"commit"},"done-1");
 assert.equal(tabs[0].readReply(keys[0]).revision,plan.revision);
 deliver(2,"DONE",{note:"sources"},"done-2");
 deliver(3,"READY",{},"ready-3");deliver(3,"DONE",{note:"review"},"done-3");
 deliver(0,"DONE",{},"root-done");
 tabs[3].loc.href="https://chatgpt.com/g/g-p-other/c/x";tabs[3].tick();
 assert.equal(tabs[3].readReply(keys[3]),null);
});
test("first project send permits only its own project destination and never duplicates",()=>{
 const home="https://chatgpt.com/g/g-p-team/project";
 const key="a".repeat(32);
 const text="Identity check A1\n[FB_CAP:"+key+"] protocol";
 const f=sendFixture("idle",home);
 assert.equal(f.w.__floatingNativePrepare(home,text,"boot"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("boot"),"WAIT");
 f.loc.href="https://chatgpt.com/g/g-p-team/c/worker";
 assert.equal(f.w.__floatingQuickStatus("boot"),"SENT");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
 const other=sendFixture("idle",home);
 assert.equal(other.w.__floatingNativePrepare(home,text,"boot"),"PREPARED");
 assert.equal(other.w.__floatingQuickCommit("boot"),"WAIT");
 other.loc.href="https://chatgpt.com/g/g-p-other/c/worker";
 assert.equal(other.w.__floatingQuickStatus("boot"),"UNCERTAIN");
 assert.deepEqual(other.counts(),{clicks:1,insertions:1});
});
test("team message delivery isolates drafts and uncertain sends between tabs",()=>{
 const a=sendFixture("idle","https://chatgpt.com/g/g-p-team/c/a"),b=sendFixture("idle","https://chatgpt.com/g/g-p-team/c/b");
 a.editor.innerText="user draft";
 assert.equal(a.w.__floatingNativePrepare(a.loc.href,"Wake","a"),"DRAFT_EXISTS");
 b.setSendMode("no-op");
 assert.equal(b.w.__floatingNativePrepare(b.loc.href,"Wake","b"),"PREPARED");
 assert.equal(b.w.__floatingQuickCommit("b"),"WAIT");
 assert.equal(b.w.__floatingQuickCommit("b"),"STALE");
 assert.notEqual(b.w.__floatingQuickStatus("b"),"SENT");
 assert.deepEqual(b.counts(),{clicks:1,insertions:1});
 assert.deepEqual(a.counts(),{clicks:0,insertions:0});
 assert.equal(a.editor.innerText,"user draft");
});

test("long combined hook survives changed paragraph separators and editor replacement",()=>{
 const f=sendFixture("idle"),key="a".repeat(32);
 const prefix="[KURAL] Asıl isteği çöz.\n\n";
 const suffix="\n\n[FB_CAP:"+key+"]\nFloating Browser AI Smart Loop: "+("Kontrol et. ".repeat(80))+"\n\nSmart Agents: "+JSON.stringify({agents:[{id:"A1",role:"Code",task:"Test [x] (y) {z} $5"}]});
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix,suffix,agentKey:key});
 const original="Mesajı yolla.\nİkinci satır.";
 f.editor.innerText=original;assert.equal(f.click(),true);
 const rendered=prefix.replace(/\n+/g,"\n")+original+suffix.replace(/\n+/g,"\n");
 f.replaceEditor(rendered);
 f.advance(40);
 assert.deepEqual(f.errors,[]);assert.equal(f.user.innerText,rendered);
 assert.deepEqual(f.counts(),{clicks:1,insertions:2});
 f.advance(3000);assert.equal(f.counts().clicks,1);
});
test("formatted hook retry does not insert a second copy",()=>{
 const f=sendFixture("idle"),prefix="Rule\n\n",suffix="\n\n[FB_CAP:"+"b".repeat(32)+"]\n\nProtocol";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix,suffix});
 f.editor.innerText="Rule\nMessage\n[FB_CAP:"+"b".repeat(32)+"]\nProtocol";
 const expected=f.editor.innerText;f.click();f.advance(3000);
 assert.equal(f.user.innerText,expected);assert.deepEqual(f.counts(),{clicks:1,insertions:0});
});
test("hook must never send if original draft changes during editor replacement",()=>{
 const f=sendFixture("idle");
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"Rule\n\n",suffix:"\n\nProtocol"});
 f.editor.innerText="line one\n\nline two";f.click();
 f.replaceEditor("Rule\nline one\nline two\nProtocol");
 f.advance(3000);assert.equal(f.counts().clicks,0);assert.deepEqual(f.errors,["draft-changed"]);
});
test("hook accepts ProseMirror trailing break without treating it as a user newline",()=>{
 const f=sendFixture("idle");
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"",suffix:"\n\nProtocol"});
 f.editor.innerText="Message";f.editor.nodeType=1;
 f.editor.childNodes=[{nodeType:1,tagName:"P",childNodes:[{nodeType:3,nodeValue:"Message"},{nodeType:1,tagName:"BR",getAttribute:k=>k==="class"?"ProseMirror-trailingBreak":null}]}];
 f.click();f.replaceEditor("Message\nProtocol");f.advance(40);
 assert.equal(f.user.innerText,"Message\nProtocol");assert.deepEqual(f.errors,[]);
});

// Sanitized structure from the saved project-home DOM: plain URL became a
// span with data-rich-text-generated-autolink and a hidden SVG widget.
// No account data or original capability values are stored in this fixture.
function projectHomeDraftFixture({changedUrl=false,widgetText="",unknownWidget=false}={}){
 const home="https://chatgpt.com/g/g-p-fixture/project";
 const f=sendFixture("idle",home);
 const url="https://github.com/example/project";
 const lines=["[FB_TEAM_EVENT] Identity check: A1 | Test","Task: Verify a commit","Reference: "+url,"Checkpoint: ","Confirm READY only.","","[FB_CAP:"+"a".repeat(32)+"]","Floating Browser AI Smart Loop: test.","","Floating Browser Smart Agents: test.","Kimliğin A1 | Test."];
 const msg=lines.join("\n");
 const textNode=value=>({nodeType:3,nodeValue:value});
 const node=(tag,attrs={},children=[])=>({nodeType:1,tagName:tag,childNodes:children,getAttribute:k=>attrs[k]??null,textContent:children.map(n=>n.nodeValue??n.textContent??"").join("")});
 const icon=node("SPAN",{"aria-hidden":"true","contenteditable":"false","data-inline-url-icon":"","class":"icon ProseMirror-widget"},[node("SPAN",{},[node("SVG",{},[node("PATH")])]),...(widgetText?[textNode(widgetText)]:[])]);
 if(unknownWidget)icon.getAttribute=k=>k==="aria-hidden"?"true":null;
 const link=node("SPAN",{"data-rich-text-generated-autolink":"","text-link-href":changedUrl?"https://github.com/example/other":url},[node("SPAN",{},[icon,textNode(url)])]);
 f.setInsertMode("paragraphs");
 assert.equal(f.w.__floatingNativePrepare(home,msg,"project-first"),"PREPARED");
 f.editor.childNodes=lines.map((line,i)=>node("P",line?{}:{"data-empty-paragraph":"true"},i===2?[textNode("Reference: "),link]:line?[textNode(line)]:[node("BR",{"class":"ProseMirror-trailingBreak"})]));
 // Chromium's innerText has extra paragraph separators; exact DOM text
 // must be recovered without flattening or replacing the user's draft.
 f.editor.innerText=lines.join("\n\n");
 return {f,msg,home,url};
}
test("saved project-home DOM rich GitHub autolink can send the first agent message exactly once",()=>{
 const {f,home}=projectHomeDraftFixture();
 assert.equal(f.w.__floatingQuickCommit("project-first"),"WAIT");
 assert.equal(f.w.__floatingQuickCommit("project-first"),"STALE");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("project-home rich link rejects different target, nondecorative widget and unknown markup",()=>{
 for(const opts of [{changedUrl:true},{widgetText:"unexpected text"},{unknownWidget:true}]){
   const {f}=projectHomeDraftFixture(opts);
   assert.equal(f.w.__floatingQuickCommit("project-first"),"STALE");
   assert.deepEqual(f.counts(),{clicks:0,insertions:1});
 }
});

test("actual project home form without editor id submits short identity exactly once",()=>{
 const home="https://chatgpt.com/g/g-p-fixture/project",f=sendFixture("idle",home),key="a".repeat(32);
 f.setProjectForm(true);
 const msg="[FB_TEAM_EVENT] Identity check: A1 | Test\n[FB_CAP:"+key+"]\nDo not execute a task yet. Reply with only the exact final line below. Wait for the work message.\n[FB_TEAM:"+key+":READY:{}]";
 assert.equal(f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-fixture/project",prefix:"",suffix:"",agentKey:key}),true);
 assert.equal(f.w.__floatingNativePrepare(home,msg,"identity"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("identity"),"WAIT");
 assert.equal(f.w.__floatingQuickCommit("identity"),"STALE");
 assert.equal(f.w.__floatingQuickStatus("identity"),"SENT");
 assert.equal(f.submissions(),1);assert.deepEqual(f.counts(),{clicks:0,insertions:1});
});
test("uncertain home form submission never falls back to click",()=>{
 const home="https://chatgpt.com/g/g-p-fixture/project",f=sendFixture("idle",home);
 f.setProjectForm(true);f.setSendMode("no-op");
 assert.equal(f.w.__floatingNativePrepare(home,"Identity check","identity"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("identity"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("identity"),"WAIT");
 assert.equal(f.w.__floatingQuickCommit("identity"),"STALE");
 assert.equal(f.submissions(),1);assert.equal(f.counts().clicks,0);
});

test("fresh document after project submission confirms only the exact pending identity",()=>{
 const key="0123456789abcdef0123456789abcdef",source="https://chatgpt.com/g/g-p-fixture/project",dest="https://chatgpt.com/g/g-p-fixture/c/created-42";
 const message="[FB_TEAM_EVENT] Identity check: A1 | Test\nAttempt: unique-42\n[FB_CAP:"+key+"]\nWait.\n[FB_TEAM:"+key+":READY:{}]";
 const ticket={source,key,message};
 // A separate JS runtime represents the full document navigation; no
 // quick-send state, previous grant baseline, or busy transition survives.
 const f=fixture(dest);
 f.agentUser(message,{"data-message-id":"u-new"});f.agentResponse("[FB_TEAM:"+key+":READY:{}]");
 f.change("AGENT_TEAM_REPLY");f.setAgent(key);
 assert.equal(f.identity(ticket),null);f.advance(4499);assert.equal(f.identity(ticket),null);
 f.advance(1);const proof=f.identity(ticket);assert.equal(proof.id,"u-new");assert.equal(proof.text,"[FB_TEAM:"+key+":READY:{}]");
});
test("identity accepts prose followed by exactly one READY control line",()=>{
 const key="0123456789abcdef0123456789abcdef",source="https://chatgpt.com/g/g-p-fixture/project",dest="https://chatgpt.com/g/g-p-fixture/c/created-42";
 const message="Identity\nAttempt: new\n[FB_CAP:"+key+"]",ticket={source,key,message};
 const f=fixture(dest);f.setAgent(key);f.agentUser(message,{"data-message-id":"u"});
 f.agentResponse("Hazırım.\nFB READY");f.change("AGENT_TEAM_REPLY");
 assert.equal(f.identity(ticket),null);f.advance(5000);assert.equal(f.identity(ticket).text,"FB READY");
 f.agentResponse("FB DONE other\nFB READY");assert.equal(f.identity(ticket),null);
 f.agentResponse("Hazırım, görevimi bekliyorum.");f.change("AGENT_TEAM_REPLY");
 assert.equal(f.identity(ticket),null);f.advance(5000);assert.equal(f.identity(ticket).text,"Hazırım, görevimi bekliyorum.");
});
test("identity confirmation refuses old attempt, changed project, extra command and approval",()=>{
 const key="0123456789abcdef0123456789abcdef",source="https://chatgpt.com/g/g-p-fixture/project",dest="https://chatgpt.com/g/g-p-fixture/c/created-42";
 const message="Identity\nAttempt: new\n[FB_CAP:"+key+"]";
 const ticket={source,key,message};
 for(const item of [
   {url:dest,user:message.replace("new","old"),reply:"[FB_TEAM:"+key+":READY:{}]"},
   {url:dest.replace("g-p-fixture","g-p-other"),user:message,reply:"[FB_TEAM:"+key+":READY:{}]"},
   {url:dest,user:message,reply:"[FB_TEAM:"+key+":READY:{}]\n[FB_TEAM:"+key+":DONE:{}]"},
   {url:dest.replace("created-42","new"),user:message,reply:"[FB_TEAM:"+key+":READY:{}]"}
 ]){
   const f=fixture(item.url);f.agentUser(item.user,{"data-message-id":"u"});f.agentResponse(item.reply);f.change("AGENT_TEAM_REPLY");f.setAgent(key);
   assert.equal(f.identity(ticket),null);f.advance(6000);assert.equal(f.identity(ticket),null);
 }
 const f=fixture(dest);f.setAgent(key);f.agentUser(message,{"data-message-id":"u"});f.agentResponse("[FB_TEAM:"+key+":READY:{}]");f.change("AGENT_TEAM_REPLY");
 f.identity(ticket);f.advance(5000);f.change("ACTION");assert.equal(f.identity(ticket),null);
});

test("dedicated agent replaces old project draft with one verified message",()=>{
 const home="https://chatgpt.com/g/g-p-fixture/project",key="a".repeat(32),f=sendFixture("idle",home);
 const msg="[FB_TEAM_EVENT] Identity check\n[FB_CAP:"+key+"]";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-fixture/project",prefix:"",suffix:"",agentKey:key});
 f.editor.innerText="Old failed draft";
 assert.equal(f.w.__floatingAgentPrepare(home,msg,"new"),"PREPARED");
 assert.equal(f.editor.innerText,msg);
 assert.equal(f.w.__floatingQuickCommit("new"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("new"),"SENT");
 assert.equal(f.user.innerText,msg);assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("agent replacement preserves attachments, rejects stale scope and never retries pending send",()=>{
 const home="https://chatgpt.com/g/g-p-fixture/project",key="a".repeat(32),f=sendFixture("idle",home);
 const msg="[FB_TEAM_EVENT] Identity check\n[FB_CAP:"+key+"]";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-fixture/project",prefix:"",suffix:"",agentKey:key});
 f.editor.innerText="Old draft";f.setAttachment(true);
 assert.equal(f.w.__floatingAgentPrepare(home,msg,"new"),"DRAFT_EXISTS");
 assert.equal(f.editor.innerText,"Old draft");
 f.setAttachment(false);
 assert.equal(f.w.__floatingAgentPrepare(home,msg.replace(key,"b".repeat(32)),"new"),"STALE");
 assert.equal(f.w.__floatingAgentPrepare(home,msg,"new"),"PREPARED");
 f.setSendMode("no-op");
 assert.equal(f.w.__floatingQuickCommit("new"),"WAIT");
 assert.equal(f.w.__floatingAgentPrepare(home,msg,"other"),"PENDING");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("attachment or edit arriving after agent insertion prevents sending",()=>{
 const home="https://chatgpt.com/g/g-p-fixture/project",key="a".repeat(32),msg="[FB_TEAM_EVENT] Test\n[FB_CAP:"+key+"]";
 for(const attachment of [true,false]){
   const f=sendFixture("idle",home);
   f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-fixture/project",prefix:"",suffix:"",agentKey:key});
   f.editor.innerText="old";assert.equal(f.w.__floatingAgentPrepare(home,msg,"new"),"PREPARED");
   if(attachment)f.setAttachment(true);else f.editor.innerText="User edit";
   assert.equal(f.w.__floatingQuickCommit("new"),"STALE");
   assert.equal(f.counts().clicks,0);
 }
});

test("agent never sends when an editor ignores full selection and appends instead",()=>{
 const home="https://chatgpt.com/g/g-p-fixture/project",key="a".repeat(32),f=sendFixture("idle",home);
 const msg="[FB_TEAM_EVENT] Test\n[FB_CAP:"+key+"]";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-fixture/project",prefix:"",suffix:"",agentKey:key});
 f.editor.innerText="Old draft";f.setInsertMode("selection-ignored");
 assert.equal(f.w.__floatingAgentPrepare(home,msg,"new"),"PREPARED");
 assert.equal(f.editor.innerText,"Old draft"+msg);
 assert.equal(f.w.__floatingQuickCommit("new"),"WAIT_INSERT");
 assert.equal(f.counts().clicks,0);
});

test("team delivery confirms rendered collapsed user turn with unique header, not full editor text",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",key="a".repeat(32),f=sendFixture("idle",url);
 const header="[FB_TEAM_EVENT] Delivery: 12345678-1234-1234-1234-123456789abc",msg=header+"\nBegin A1\n\n[FB_CAP:"+key+"]";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/worker",prefix:"",suffix:"",agentKey:key});
 f.editor.innerText="old";
 assert.equal(f.w.__floatingTeamPrepare(url,msg,"one",true,header),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 f.user.innerText=f.user.textContent=header+"\nBegin A1…";
 assert.equal(f.w.__floatingQuickStatus("one"),"SENT");
 assert.equal(f.counts().clicks,1);
 assert.equal(f.w.__floatingTeamPrepare(url,msg,"two",true,header),"STALE");
});
test("team delivery proof rejects an old or different turn and preserves root drafts",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/root",key="a".repeat(32),f=sendFixture("idle",url);
 const header="[FB_TEAM_EVENT] Delivery: 12345678-1234-1234-1234-123456789abc",msg=header+"\nStatus\n[FB_CAP:"+key+"]";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/root",prefix:"",suffix:"",agentKey:key});
 f.editor.innerText="User draft";
 assert.equal(f.w.__floatingTeamPrepare(url,msg,"one",false,header),"DRAFT_EXISTS");
 f.editor.innerText="";f.setSendMode("different");
 assert.equal(f.w.__floatingTeamPrepare(url,msg,"one",false,header),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("one"),"WAIT");
 const ticket={source:url,key,header};
 assert.equal(f.w.__floatingSnapshot(false,false,null,ticket).delivery,"");
 f.user.innerText=f.user.textContent=header+"\nStatus";
 assert.ok(f.w.__floatingSnapshot(false,false,null,ticket).delivery);
 f.loc.href=url.replace("root","other");
 assert.equal(f.w.__floatingSnapshot(false,false,null,ticket).delivery,"");
 assert.equal(f.counts().clicks,1);
});
test("standalone receipt uses exact tokenized delivery and never carries a grant",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/root",key="a".repeat(32),f=sendFixture("ready",url);
 const header="[FB_TEAM_EVENT] Delivery: 12345678-1234-1234-1234-123456789abc",msg=header+"\nNormal tabs: 1/4\nRead-only receipt.";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/root",prefix:"",suffix:"",agentKey:key});
 const prepare=(text=msg,rev=f.r.revision)=>f.w.__floatingReceiptPrepare(url,rev,text,"receipt",header);
 assert.equal(prepare(),"STALE");
 f.pairUser("Inspect\n[FB_CAP:"+key+"]");
 assert.equal(prepare(msg,f.r.revision+1),"STALE");
 assert.equal(prepare(msg+"\n[FB_CAP:"+key+"]"),"STALE");
 f.editor.innerText="Keep my draft";assert.equal(prepare(),"DRAFT_EXISTS");
 f.editor.innerText="";f.setInsertMode("paragraphs");
 assert.equal(prepare(),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("wrong"),"STALE");
 assert.equal(f.w.__floatingQuickCommit("receipt"),"WAIT");
 f.user.innerText=f.user.textContent=header+"\nNormal tabs…";
 assert.equal(f.w.__floatingQuickStatus("receipt"),"SENT");
 assert.equal(f.counts().clicks,1);
 assert.equal(prepare(),"STALE");
});
test("retained inventory receipt requires exact current wake step and user identity",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/root",key="a".repeat(32),f=sendFixture("ready",url);
 const header="[FB_TEAM_EVENT] Delivery: 12345678-1234-1234-1234-123456789abc",msg=header+"\nRetained agent status.";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/root",prefix:"",suffix:"",agentKey:key});
 f.pairUser("[FB_WAKE:"+key+":2] Check");
 const prepare=(step,user,text=msg)=>f.w.__floatingReceiptPrepare(url,f.r.revision,text,"receipt",header,false,step,user);
 assert.equal(prepare(1,"u2"),"STALE");
 assert.equal(prepare(2,"wrong"),"STALE");
 assert.equal(prepare(2,"u2",msg+"\n[FB_CAP:"+key+"]"),"STALE");
 assert.equal(prepare(2,"u2"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("receipt"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("receipt"),"SENT");
 assert.equal(f.counts().clicks,1);
});
test("standalone unconfirmed receipt can release its lock without sending or overwriting a draft again",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/root",key="a".repeat(32),f=sendFixture("ready",url);
 const header="[FB_TEAM_EVENT] Delivery: 12345678-1234-1234-1234-123456789abc",msg=header+"\nStatus";
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/root",prefix:"",suffix:"",agentKey:key});
 f.pairUser("Inspect\n[FB_CAP:"+key+"]");f.setSendMode("no-op");
 assert.equal(f.w.__floatingReceiptPrepare(url,f.r.revision,msg,"one",header),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("one"),"WAIT");
 assert.equal(f.w.__floatingNativeRelease("one"),true);
 assert.equal(f.w.__floatingNativePrepare(url,"Fresh request","two"),"DRAFT_EXISTS");
 assert.equal(f.counts().clicks,1);
});
test("team receipt survives a new document and never treats busy or empty draft alone as delivered",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",key="a".repeat(32);
 const header="[FB_TEAM_EVENT] Delivery: 12345678-1234-1234-1234-123456789abc",msg=header+"\nBegin\n[FB_CAP:"+key+"]";
 const f=sendFixture("idle",url);
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/worker",prefix:"",suffix:"",agentKey:key});
 f.setSendMode("hidden");
 assert.equal(f.w.__floatingTeamPrepare(url,msg,"one",true,header),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.w.__floatingQuickStatus("one"),"WAIT");
 const g=sendFixture("idle",url);
 g.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/worker",prefix:"",suffix:"",agentKey:key});
 const ticket={source:url,key,header};
 assert.equal(g.w.__floatingSnapshot(false,false,null,ticket).delivery,"");
 // Simulate the persisted user turn remounting in the fresh document.
 g.editor.innerText=msg;g.click();g.user.innerText=g.user.textContent=header+"\nBegin…";
 assert.ok(g.w.__floatingSnapshot(false,false,null,ticket).delivery);
});

test("team readiness is per tab and excludes busy, unconfigured, attachment and changed scope",()=>{
 const key="a".repeat(32),aUrl="https://chatgpt.com/g/g-p-test/c/a",bUrl="https://chatgpt.com/g/g-p-test/c/b";
 const a=sendFixture("idle",aUrl),b=sendFixture("busy",bUrl);
 const configure=(f,url)=>f.w.__floatingSetPromptHook({scope:"chatgpt.com"+url.replace("https://chatgpt.com",""),prefix:"",suffix:"",agentKey:key});
 const ready=f=>f.w.__floatingSnapshot().teamReady;
 assert.equal(ready(a),false);configure(a,aUrl);configure(b,bUrl);
 assert.equal(ready(a),true);assert.equal(ready(b),false);
 b.change("idle");b.advance(5000);assert.equal(ready(b),true);
 b.setAttachment(true);assert.equal(ready(b),false);assert.equal(ready(a),true);
 b.setAttachment(false);b.loc.href="https://chatgpt.com/c/b";assert.equal(ready(b),false);
 b.loc.href=bUrl;configure(b,bUrl);assert.equal(ready(b),true);
});
test("collapsed identity still requires the exact unique attempt, capability and paired READY",()=>{
 const key="a".repeat(32),source="https://chatgpt.com/g/g-p-test/project",dest="https://chatgpt.com/g/g-p-test/c/worker";
 const prefix="[FB_TEAM_EVENT] Identity check: A2 | Test\nAttempt: 12345678-1234-1234-1234-123456789abc\n[FB_CAP:"+key+"]";
 const ticket={source,key,message:prefix+"\nDo not execute a task yet.\n[FB_TEAM:"+key+":READY:{}]"};
 for(const [user,valid] of [[prefix+" …",true],[prefix.replace("789abc","789abd"),false],[prefix.replace(key,"b".repeat(32)),false]]){
   const f=fixture(dest);f.agentUser(user,{"data-message-id":"u"});f.agentResponse("[FB_TEAM:"+key+":READY:{}]");f.change("AGENT_TEAM_REPLY");f.setAgent(key);
   assert.equal(f.identity(ticket),null);f.advance(5000);
   assert.equal(!!f.identity(ticket),valid);
 }
});

test("app-delivered team prose without a command becomes diagnostic after stable idle, not before",()=>{
 const key="a".repeat(32),url="https://chatgpt.com/g/g-p-team/c/worker";
 const header="[FB_TEAM_EVENT] Delivery: 12345678-1234-1234-1234-123456789abc";
 const f=fixture(url);f.setAgent(key);
 f.agentUser(header+"\n[FB_CAP:"+key+"]",{"data-turn-id":"fresh"});
 f.agentResponse("Checkpoint preserved but no command");f.change("AGENT_REPLY_NO_TERMINAL");
 f.advance(7999);assert.equal(f.readReply(key),null);
 f.advance(1);f.tick();const reply=f.readReply(key);
 assert.equal(reply.teamHeader,header);assert.equal(reply.teamReplyTail,"Checkpoint preserved but no command");
 assert.equal(f.readReply("b".repeat(32)).agentGrant,false);
 const g=fixture(url);g.setAgent(key);g.agentUser("Ordinary task [FB_CAP:"+key+"]");
 g.agentResponse("Ordinary prose");g.change("AGENT_REPLY_NO_TERMINAL");g.advance(9000);g.tick();
 assert.equal(g.readReply(key),null);
});

test("reasoning changes only an exact visible option in the bound idle chat",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"};
 let open=false,selected="medium",draft="",clicks=0,menuClicks=0,busy=false,disabled=false;
 const visible=()=>[{}],w={};w.top=w;
 const editor={getClientRects:visible,get innerText(){return draft},getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const trigger={getClientRects:visible,getAttribute:k=>k==="aria-expanded"?String(open):k==="aria-label"?"Thinking effort":null,click(){menuClicks++;open=!open}};
 const options=["Medium","High","Extra High"].map(label=>({getClientRects:visible,innerText:label,getAttribute:k=>k==="aria-checked"?String(selected===label.toLowerCase()):k==="aria-disabled"?String(disabled):null,click(){clicks++;selected=label.toLowerCase();open=false}}));
 const menu={getClientRects:visible,querySelectorAll:()=>options};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
  if(s.includes("stop-button"))return busy?[editor]:[];
  if(s.includes("prompt-textarea"))return [editor];
  if(s.includes("reasoning-effort-selector"))return [trigger];
  if(s==='[role="menu"],[role="listbox"]')return open?[menu]:[];
  return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 let attempt="request-1";const select=()=>w.__floatingAgentReasoning(url,"high",attempt);
 assert.equal(select(),"OPENED");assert.equal(select(),"SELECTED");
 assert.equal(select(),"OPENED");assert.equal(select(),"CLOSING");assert.equal(select(),"VERIFIED");
 assert.equal(clicks,1);assert.equal(open,false);
 draft="user draft";assert.equal(select(),"UNSAFE");draft="";
 busy=true;assert.equal(select(),"UNSAFE");busy=false;
 assert.equal(w.__floatingAgentReasoning(url,"unknown",attempt),"UNSAFE");
 loc.href=url+"2";assert.equal(select(),"UNSAFE");loc.href=url;
 selected="medium";disabled=true;attempt="request-2";assert.equal(select(),"OPENED");assert.equal(select(),"EFFORT_OPTION_UNAVAILABLE");
 assert.equal(clicks,1);assert.equal(open,false);
});

test("localized composer effort control wins over unrelated global model picker",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"};
 let selected="Yüksek",open=false,clicks=0,globalClicks=0,ambiguous=false,missing=false;
 const visible=()=>[{}],w={};w.top=w;
 const trigger={getClientRects:visible,get innerText(){return selected},getAttribute:k=>k==="aria-haspopup"?"menu":k==="aria-expanded"?String(open):null,click(){open=!open}};
 const globalPicker={getClientRects:visible,getAttribute:()=>null,click(){globalClicks++}};
 const area={querySelector:()=>null,querySelectorAll:s=>missing?[]:ambiguous?[trigger,{...trigger}]:[trigger]};
 const editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>area};
 const options=["Orta","Yüksek","Çok yüksek"].map(label=>({getClientRects:visible,innerText:label,getAttribute:k=>k==="aria-checked"?String(selected===label):null,click(){clicks++;selected=label;open=false}}));
 const menu={getClientRects:visible,querySelectorAll:()=>options};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s==='button[data-testid="model-switcher-dropdown-button"]')return [globalPicker];
   if(s==='[role="menu"],[role="listbox"]')return open?[menu]:[];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const reason=(level,id)=>w.__floatingAgentReasoning(url,level,id);
 assert.equal(reason("high","current"),"VERIFIED");assert.equal(clicks,0);
 assert.equal(reason("medium","change"),"OPENED");assert.equal(reason("medium","change"),"SELECTED");
 assert.equal(reason("medium","change"),"VERIFIED");assert.equal(selected,"Orta");assert.equal(clicks,1);
 ambiguous=true;assert.equal(reason("high","ambiguous"),"AMBIGUOUS_EFFORT_CONTROL");assert.equal(globalClicks,0);
 ambiguous=false;missing=true;assert.equal(reason("high","fallback"),"OPENED");assert.equal(globalClicks,1);
});

test("history readiness follows restored messages and editor without a fixed delay",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 let messages=false,editorReady=false;
 const visible=()=>[{}],editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const message={getClientRects:visible,innerText:"Previous message",getAttribute:k=>k==="data-message-author-role"?"assistant":null};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return editorReady?[editor]:[];
   if(s==='[data-message-author-role]')return messages?[message]:[];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const ready=()=>w.__floatingAgentHistoryReady(url);
 assert.equal(ready(),"WAITING_HISTORY_MESSAGES");
 messages=true;assert.equal(ready(),"WAITING_HISTORY_COMPOSER");
 editorReady=true;assert.equal(ready(),"READY");
 editor.innerText="unsent draft";assert.equal(ready(),"UNSAFE_HISTORY_DRAFT");
 loc.href=url+"2";assert.equal(ready(),"UNSAFE_HISTORY_ROUTE");
});
test("history operations refuse missing bound row and never click unrelated UI",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",project="https://chatgpt.com/g/g-p-test/project";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 let clicks=0,rows=[];
 const visible=()=>[{}],editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const unrelated={getClientRects:visible,href:project.replace("/project","/c/root"),innerText:"Root",click(){clicks++}};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s.startsWith("nav a[href]"))return rows;
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const del=()=>w.__floatingAgentHistory(url,project,"DELETE","","one");
 assert.equal(del(),"HISTORY_ROW_UNAVAILABLE");
 rows=[unrelated];assert.equal(del(),"HISTORY_ROW_UNAVAILABLE");assert.equal(clicks,0);
 loc.href=unrelated.href;assert.equal(del(),"UNSAFE_HISTORY_ROUTE");assert.equal(clicks,0);
 loc.href=url;editor.disabled=true;assert.equal(del(),"WAITING_HISTORY_COMPOSER");assert.equal(clicks,0);
 editor.disabled=false;editor.innerText="user draft";assert.equal(del(),"UNSAFE_HISTORY_DRAFT");assert.equal(clicks,0);
 editor.innerText="";assert.equal(w.__floatingAgentHistory(url,project,"DELETE","",""),"UNSAFE_HISTORY_ARGUMENTS");assert.equal(clicks,0);
});

test("history delete verifies exact target, explicit dialog and fresh provider success",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",project="https://chatgpt.com/g/g-p-test/project";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 let open=false,dialogOpen=false,removed=false,notice=false,wrong=false,clicks=0,loading=true;
 const visible=()=>[{}],editor={getClientRects:()=>open||dialogOpen?[]:visible(),innerText:"",getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const list={getClientRects:visible,isConnected:true};
 const trigger={getClientRects:visible,getAttribute:k=>k==="aria-expanded"?String(open):null,click(){open=true}};
 const row={querySelectorAll:s=>s==='a[href]'?[link]:[trigger]};
 const link={getClientRects:visible,href:url,innerText:"Worker title",closest:s=>s.startsWith("nav,aside")?list:row};
 const rootLink={getClientRects:visible,href:project.replace("/project","/c/root"),innerText:"Root"};
 const option={getClientRects:visible,innerText:"Delete",getAttribute:()=>null,click(){open=false;dialogOpen=true}};
 const menu={getClientRects:visible,querySelectorAll:()=>[option]};
 const exact={getClientRects:visible,get innerText(){return wrong?"Root":"Worker title"}};
 const confirm={getClientRects:visible,innerText:"Delete",getAttribute:()=>null,click(){clicks++;removed=true;dialogOpen=false;loc.href=project}};
 const dialog={getClientRects:visible,get innerText(){return 'Delete "'+exact.innerText+'"'},querySelectorAll:s=>s==="button"?[confirm]:[exact]};
 const toast={getClientRects:visible,innerText:"Conversation deleted"};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return loading?[]:[editor];
   if(s.startsWith("nav a[href]"))return removed?[rootLink]:[link,rootLink];
   if(s==='[role="menu"]')return open?[menu]:[];
   if(s==='[role="dialog"]')return dialogOpen?[dialog]:[];
   if(s.startsWith('[role="status"]'))return notice?[toast]:[];
   if(s==='[role="dialog"],[role="menu"],[role="listbox"]')return [];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const del=()=>w.__floatingAgentHistory(url,project,"DELETE","","one");
 assert.equal(del(),"WAITING_HISTORY_COMPOSER");assert.equal(clicks,0);loading=false;
 assert.equal(del(),"OPENED");assert.equal(del(),"OPENED");
 editor.innerText="unsent";assert.equal(del(),"UNSAFE_HISTORY_DRAFT");assert.equal(clicks,0);editor.innerText="";
 wrong=true;assert.equal(del(),"DELETE_CONFIRMATION_UNVERIFIED");assert.equal(clicks,0);
 wrong=false;assert.equal(del(),"COMMITTED");assert.equal(clicks,1);
 assert.equal(del(),"WAITING");notice=true;assert.equal(del(),"DELETED");assert.equal(clicks,1);
});
test("history rename verifies existing title and saves exact replacement",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",project="https://chatgpt.com/g/g-p-test/project";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 let open=false,dialogOpen=false,current="Worker title",saves=0;
 const visible=()=>[{}],editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const list={getClientRects:visible,isConnected:true};
 const trigger={getClientRects:visible,getAttribute:k=>k==="aria-expanded"?String(open):null,click(){open=true}};
 const row={querySelectorAll:s=>s==='a[href]'?[link]:[trigger]};
 const link={getClientRects:visible,href:url,get innerText(){return current},closest:s=>s.startsWith("nav,aside")?list:row};
 class Input{constructor(){this.val=current}get value(){return this.val}set value(x){this.val=x}getClientRects(){return visible()}getAttribute(){return null}dispatchEvent(){}}
 const input=new Input();
 const option={getClientRects:visible,innerText:"Rename",getAttribute:()=>null,click(){open=false;dialogOpen=true}};
 const menu={getClientRects:visible,querySelectorAll:()=>[option]};
 const save={getClientRects:visible,innerText:"Save",getAttribute:()=>null,click(){saves++;current=input.value;dialogOpen=false}};
 const dialog={getClientRects:visible,innerText:"Rename",querySelectorAll:s=>s==="button"?[save]:[input]};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s.startsWith("nav a[href]"))return [link];
   if(s==='[role="menu"]')return open?[menu]:[];
   if(s==='[role="dialog"]')return dialogOpen?[dialog]:[];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{},HTMLInputElement:Input,Event:class{}});
 const rename=()=>w.__floatingAgentHistory(url,project,"RENAME","A1 Görev","two");
 assert.equal(rename(),"OPENED");assert.equal(rename(),"OPENED");
 assert.equal(rename(),"EDITED");assert.equal(rename(),"COMMITTED");
 assert.equal(rename(),"RENAMED");assert.equal(current,"A1 Görev");assert.equal(saves,1);
});

test("history opens one explicit sidebar control and still requires exact chat row",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",project="https://chatgpt.com/g/g-p-test/project";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 let opens=0,rows=[],otherClicks=0;
 const visible=()=>[{}],editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const opener={getClientRects:visible,getAttribute:()=>null,click(){opens++}};
 const unrelated={getClientRects:visible,href:project.replace("/project","/c/root"),innerText:"Root",click(){otherClicks++}};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s.startsWith("nav a[href]"))return rows;
   if(s.includes("open-sidebar-button"))return [opener];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const del=()=>w.__floatingAgentHistory(url,project,"DELETE","","one");
 assert.equal(del(),"OPENED");rows=[unrelated];assert.equal(del(),"WAITING");
 assert.equal(opens,1);assert.equal(otherClicks,0);
});
test("effort popup can open on pointerdown when click does not open it",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"};
 let selected="Yüksek",open=false,gestures=0,clicks=0;
 const visible=()=>[{}],w={};w.top=w;
 const trigger={getClientRects:visible,get innerText(){return selected},getAttribute:k=>k==="aria-haspopup"?"menu":k==="aria-expanded"?String(open):null,click(){},dispatchEvent(){gestures++;open=true}};
 const area={querySelector:()=>null,querySelectorAll:()=>[trigger]};
 const editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>area};
 const option={getClientRects:visible,innerText:"Orta",getAttribute:()=>null,click(){clicks++;selected="Orta";open=false}};
 const menu={getClientRects:visible,querySelectorAll:()=>[option]};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s==='[role="menu"],[role="listbox"]')return open?[menu]:[];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{},PointerEvent:class{}});
 const reason=()=>w.__floatingAgentReasoning(url,"medium","one");
 assert.equal(reason(),"OPENED");assert.equal(reason(),"OPENED");assert.equal(reason(),"SELECTED");
 assert.equal(reason(),"VERIFIED");assert.equal(gestures,1);assert.equal(clicks,1);
});

test("mobile reasoning slider survives generic expanded label and verifies medium after close",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"};
 let selected="Yüksek",open=false,moves=0,escapes=0,stuck=false;
 const visible=()=>[{}],w={};w.top=w;
 const trigger={getClientRects:visible,get innerText(){return open?"Akıl yürütme düzeyi":selected},getAttribute:k=>k==="aria-haspopup"?"menu":k==="aria-expanded"?String(open):null,click(){open=!open}};
 const area={querySelector:()=>null,querySelectorAll:()=>[trigger]};
 const editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>area};
 const label={getClientRects:visible,get innerText(){return selected},getAttribute:()=>null};
 const slider={getClientRects:visible,getAttribute:k=>k==="role"?"slider":null,focus(){},dispatchEvent(e){if(e.type==="keydown"&&e.key==="ArrowLeft"){moves++;if(!stuck)selected="Orta"}if(e.type==="keydown"&&e.key==="Escape"){escapes++;open=false}}};
 const menu={getClientRects:visible,querySelectorAll:s=>s.includes('role="slider"')?[slider]:[label]};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s==='[role="menu"],[role="listbox"]')return open?[menu]:[];
   return [];
 }};
 class Key{constructor(type,o){this.type=type;Object.assign(this,o)}}
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{},KeyboardEvent:Key});
 const reason=id=>w.__floatingAgentReasoning(url,"medium",id);
 assert.equal(reason("one"),"OPENED");assert.equal(reason("one"),"SELECTED");
 assert.equal(reason("one"),"CLOSING");assert.equal(reason("one"),"VERIFIED");
 assert.equal(selected,"Orta");assert.equal(moves,1);assert.equal(escapes,1);
 selected="Yüksek";stuck=true;
 assert.equal(reason("two"),"OPENED");assert.equal(reason("two"),"SELECTED");
 assert.equal(reason("two"),"SETTLING");assert.equal(moves,2);
});
test("mobile header menu renames the exact bound conversation without sidebar",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",project="https://chatgpt.com/g/g-p-test/project";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 let open=false,dialogOpen=false,current="Geçici sohbet testi",saves=0,wrongMenu=true;
 const visible=()=>[{}],editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const header={querySelectorAll:()=>[]};
 const trigger={getClientRects:visible,get innerText(){return current},closest:()=>header,getAttribute:k=>k==="aria-expanded"?String(open):null,click(){open=!open}};
 class Input{constructor(){this.val=current}get value(){return this.val}set value(x){this.val=x}getClientRects(){return visible()}getAttribute(){return null}dispatchEvent(){}}
 const input=new Input();
 const textSpan={getClientRects:visible,innerText:"Yeniden adlandır"};
 const rename={getClientRects:visible,innerText:"Yeniden adlandır R",querySelectorAll:()=>[textSpan],getAttribute:()=>null,click(){open=false;dialogOpen=true}};
 const del={getClientRects:visible,innerText:"Sil",getAttribute:()=>null,click(){throw Error("wrong action")}};
 const copy={getClientRects:visible,innerText:"Bağlantıyı kopyala",getAttribute:()=>null};
 const menu={getClientRects:visible,querySelectorAll:()=>wrongMenu?[rename]:[rename,del,copy]};
 const save={getClientRects:visible,innerText:"Kaydet",getAttribute:()=>null,click(){saves++;current=input.value;dialogOpen=false}};
 const dialog={getClientRects:visible,innerText:"Yeniden adlandır",querySelectorAll:s=>s==="button"?[save]:[input]};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s.includes('conversation-title-button'))return [trigger];
   if(s==='[role="menu"]')return open?[menu]:[];
   if(s==='[role="dialog"]')return dialogOpen?[dialog]:[];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{},HTMLInputElement:Input,Event:class{}});
 const renameChat=()=>w.__floatingAgentHistory(url,project,"RENAME","FB Test","one");
 assert.equal(renameChat(),"OPENED");assert.equal(renameChat(),"HISTORY_HEADER_MENU_UNVERIFIED");
 wrongMenu=false;assert.equal(renameChat(),"OPENED");assert.equal(renameChat(),"EDITED");
 assert.equal(renameChat(),"COMMITTED");assert.equal(renameChat(),"RENAMED");
 assert.equal(saves,1);assert.equal(current,"FB Test");
});
test("mobile header deletion requires exact title in confirmation and fresh success",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",project="https://chatgpt.com/g/g-p-test/project";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 let open=false,dialogOpen=false,wrong=true,confirmed=0,notice=false;
 const visible=()=>[{}],editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const header={querySelectorAll:()=>[]};
 const trigger={getClientRects:visible,innerText:"Worker title",closest:()=>header,getAttribute:k=>k==="aria-expanded"?String(open):null,click(){open=true}};
 const rename={getClientRects:visible,innerText:"Rename",getAttribute:()=>null,click(){throw Error("wrong action")}};
 const del={getClientRects:visible,innerText:"Sil",getAttribute:()=>null,click(){open=false;dialogOpen=true}};
 const copy={getClientRects:visible,innerText:"Copy link",getAttribute:()=>null};
 const menu={getClientRects:visible,querySelectorAll:()=>[rename,del,copy]};
 const exact={getClientRects:visible,get innerText(){return wrong?"Root":"Worker title"}};
 const button={getClientRects:visible,innerText:"Sil",getAttribute:()=>null,click(){confirmed++;dialogOpen=false;loc.href=project}};
 const dialog={getClientRects:visible,get innerText(){return '"'+exact.innerText+'" sil'},querySelectorAll:s=>s==="button"?[button]:[exact]};
 const toast={getClientRects:visible,innerText:"Sohbet silindi"};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s.includes('conversation-title-button'))return [trigger];
   if(s==='[role="menu"]')return open?[menu]:[];
   if(s==='[role="alertdialog"]')return dialogOpen?[dialog]:[];
   if(s.startsWith('[role="status"]'))return notice?[toast]:[];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const remove=()=>w.__floatingAgentHistory(url,project,"DELETE","","one");
 assert.equal(remove(),"OPENED");assert.equal(remove(),"OPENED");
 assert.equal(remove(),"DELETE_CONFIRMATION_UNVERIFIED");assert.equal(confirmed,0);
 wrong=false;assert.equal(remove(),"COMMITTED");assert.equal(confirmed,1);
 assert.equal(remove(),"WAITING");notice=true;assert.equal(remove(),"DELETED");assert.equal(confirmed,1);
});

test("mobile Turkish generic delete dialog is bound to fresh header menu and never deletes files",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",project="https://chatgpt.com/g/g-p-test/project";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 const visible=()=>[{}],editor={getClientRects:visible,innerText:"",getAttribute:()=>null,closest:()=>({querySelector:()=>null})};
 const header={querySelectorAll:()=>[]};
 let open=false,dialogOpen=false,checked=false,ariaChecked="false",checkCount=2,headingText="Sohbet silinsin mi?",current="Silme testi V3",confirmed=0,notice=false;
 const trigger={getClientRects:visible,get innerText(){return current},closest:()=>header,getAttribute:k=>k==="aria-expanded"?String(open):null,click(){open=true}};
 const rename={getClientRects:visible,innerText:"Yeniden adlandır",getAttribute:()=>null};
 const del={getClientRects:visible,innerText:"Sil",getAttribute:()=>null,click(){open=false;dialogOpen=true}};
 const copy={getClientRects:visible,innerText:"Bağlantıyı kopyala",getAttribute:()=>null};
 const menu={getClientRects:visible,querySelectorAll:()=>[rename,del,copy]};
 const heading={getClientRects:visible,get innerText(){return headingText}};
 const checkbox={tagName:"INPUT",type:"checkbox",get checked(){return checked},getClientRects:visible,getAttribute:()=>null};
 const ariaCheckbox={tagName:"BUTTON",getClientRects:visible,getAttribute:k=>k==="role"?"checkbox":k==="aria-checked"?ariaChecked:null};
 const cancel={getClientRects:visible,innerText:"İptal",getAttribute:()=>null};
 const button={getClientRects:visible,innerText:"Sohbeti sil",getAttribute:()=>null,click(){confirmed++;dialogOpen=false;loc.href="https://chatgpt.com/"}};
 const dialog={getClientRects:visible,get innerText(){return headingText+"\nBu işlem geri alınamaz. Bu sohbete bağlı tüm zamanlanmış görevler de duraklatılacak.\nBu sohbette yüklenen veya oluşturulan dosyaları da sil\nİptal\nSohbeti sil"},querySelectorAll:s=>s==="button"?[cancel,button]:s.startsWith("h1")?[heading]:s.includes('type="checkbox"')?[checkbox,ariaCheckbox].slice(0,checkCount):[]};
 const toast={getClientRects:visible,innerText:"Sohbet silindi"};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.includes("stop-button"))return [];
   if(s.includes("prompt-textarea"))return [editor];
   if(s.includes('conversation-title-button'))return [trigger];
   if(s==='[role="menu"]')return open?[menu]:[];
   if(s==='[role="alertdialog"]')return dialogOpen?[dialog]:[];
   if(s.startsWith('[role="status"]'))return notice?[toast]:[];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const remove=id=>w.__floatingAgentHistory(url,project,"DELETE","",id);
 dialogOpen=true;assert.equal(remove("preexisting"),"UNSAFE_HISTORY_POPUP");assert.equal(confirmed,0);
 dialogOpen=false;assert.equal(remove("fresh"),"OPENED");assert.equal(remove("fresh"),"OPENED");
 checked=true;assert.equal(remove("fresh"),"DELETE_FILES_OPTION_UNSAFE");assert.equal(confirmed,0);
 checked=false;ariaChecked="true";assert.equal(remove("fresh"),"DELETE_FILES_OPTION_UNSAFE");assert.equal(confirmed,0);
 ariaChecked="mixed";assert.equal(remove("fresh"),"DELETE_FILES_OPTION_UNSAFE");assert.equal(confirmed,0);
 ariaChecked=null;assert.equal(remove("fresh"),"DELETE_FILES_OPTION_UNSAFE");assert.equal(confirmed,0);
 ariaChecked="false";checkCount=0;assert.equal(remove("fresh"),"DELETE_FILES_OPTION_UNSAFE");assert.equal(confirmed,0);
 checkCount=2;current="Other chat";assert.equal(remove("fresh"),"DELETE_CONFIRMATION_UNVERIFIED");assert.equal(confirmed,0);
 current="Silme testi V3";headingText="Other confirmation";assert.equal(remove("fresh"),"DELETE_CONFIRMATION_UNVERIFIED");assert.equal(confirmed,0);
 headingText="Sohbet silinsin mi?";assert.equal(remove("fresh"),"COMMITTED");assert.equal(confirmed,1);
  const result=(token="fresh")=>w.__floatingAgentDeleteResult(url,project,token);
 assert.equal(result(),"WAITING"); // landing alone never proves deletion
 notice=true;assert.equal(result("other"),"WAITING");
 loc.href="https://chatgpt.com/g/g-p-other/c/other";assert.equal(result(),"UNSAFE");
 loc.href="https://chatgpt.com/c/new";assert.equal(result(),"DELETED");
 assert.equal(confirmed,1);assert.equal(result(),"WAITING");
});


test("post-delete probe only accepts explicit target missing evidence, not a blank page",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/worker",project="https://chatgpt.com/g/g-p-test/project";
 const loc={hostname:"chatgpt.com",href:url,origin:"https://chatgpt.com"},w={};w.top=w;
 let error="",present=false;
 const msg={getClientRects:()=>[{}],getAttribute:k=>k==="data-message-author-role"?"user":null};
 const alert={getClientRects:()=>[{}],get innerText(){return error}};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s.startsWith('[role="alert"],[role="status"]'))return error?[alert]:[];
   if(s==='[data-message-author-role]')return present?[msg]:[];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const probe=()=>w.__floatingAgentDeleteProbe(url,project);
 assert.equal(probe(),"WAITING");
 present=true;error="Conversation not found";assert.equal(probe(),"PRESENT");
 present=false;error="Unable to load conversation worker";assert.equal(probe(),"WAITING");
 error="Conversation not found";assert.equal(probe(),"MISSING");
 loc.href="https://chatgpt.com/";assert.equal(probe(),"WAITING");
 error="Conversation not found worker";assert.equal(probe(),"MISSING");
 error="Conversation not found other";assert.equal(probe(),"WAITING");
 loc.href="https://chatgpt.com/g/g-p-other/c/other";assert.equal(probe(),"UNSAFE");
 assert.equal(w.__floatingAgentDeleteProbe("https://chatgpt.com/c/worker",project),"UNSAFE");
});


test("project history removal requires a stable before list and preserved exact controls",()=>{
 const origin="https://chatgpt.com",project=origin+"/g/g-p-test/project",root=origin+"/g/g-p-test/c/root",url=origin+"/g/g-p-test/c/worker";
 const loc={hostname:"chatgpt.com",href:project,origin},w={};w.top=w;
 let ids=["worker","root","peer"],sidebar=[];
 const link=id=>({href:origin+"/g/g-p-test/c/"+id,innerText:id,getClientRects:()=>[{}]});
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s==='main a[href],[role="main"] a[href]')return ids.map(link);
   if(s.startsWith("nav a[href]"))return sidebar.map(link);
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{onLine:true},document:doc,MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 const snapshot=(before="")=>w.__floatingAgentHistoryList(url,project,root,before);
 const before=snapshot().replace("BASELINE:","");assert.deepEqual(JSON.parse(before),ids);
 ids=[];assert.equal(snapshot(before),"WAITING");
 ids=["root"];assert.equal(snapshot(before),"WAITING");
 ids=["peer","root"];assert.equal(snapshot(before),"WAITING");
 ids=["root","peer"];sidebar=["worker"];assert.equal(snapshot(before),"PRESENT");
 sidebar=[];assert.equal(snapshot(before),"HISTORY_REMOVED");
 ids=["worker","root","peer"];assert.equal(snapshot(before),"PRESENT");
 ids=["worker","peer","another"];assert.equal(snapshot(),"WAITING");
 ids=["worker","root"];assert.equal(snapshot(),"WAITING");
 loc.href=origin+"/";assert.equal(snapshot(before),"UNSAFE");
});

test('V2 observation exposes stable user IDs without legacy capability or content hash',()=>{
 const f=fixture('https://chatgpt.com/g/project-x/c/chat-1');
 f.agentUser('Plain task',{'data-message-id':'user-first'});
 f.agentResponse('Plain answer');f.change('BUSY');f.change('AGENT_REPLY');f.advance(1800);
 const s=f.v2();
 assert.equal(s.lastUserTurn,'user-first');assert.equal(s.previousUserTurn,'');
 assert.equal(s.lastUserText,'Plain task');assert.equal(s.reply.userTurn,'user-first');
 assert.equal(s.reply.text,'Plain answer');
 const g=fixture('https://chatgpt.com/g/project-x/c/chat-2');
 g.agentUser('Identical text without ID');g.change('AGENT_REPLY');
 assert.equal(g.v2().lastUserTurn,'');assert.equal(g.v2().state,'UI_CHANGED');
 assert.equal(g.v2().reply,null);
});
test('V2 observation distinguishes platform and busy states without writing',()=>{
 const f=fixture('https://chatgpt.com/g/project-x/project');
 assert.equal(f.v2().hasUser,false);
 f.change('BUSY');assert.equal(f.v2().state,'BUSY');
 f.change('ERROR');assert.equal(f.v2().state,'PLATFORM_BLOCKED');
});

test("V2 terminal recovery does not need a legacy capability or observed BUSY",()=>{
 const f=fixture('https://chatgpt.com/g/project-x/c/fast');
 f.agentUser('task',{'data-message-id':'new-user'});
 f.agentResponse('ISTEKLER\n[LOOP 20]\nISTEKLER SONU');
 f.change('AGENT_REPLY');
 assert.equal(f.v2().reply,null);
 f.advance(1800);
 assert.equal(f.v2().reply.text,'ISTEKLER\n[LOOP 20]\nISTEKLER SONU');
 assert.equal(f.readReply(),null); // legacy completion state untouched
});
test("V2 stable idle exact envelope recovers fast reply with missing terminal controls",()=>{
 const f=fixture('https://chatgpt.com/g/project-x/c/fast');
 f.agentUser('task',{'data-message-id':'new-user'});
 f.agentResponse('ISTEKLER\n[LOOP 20]\nISTEKLER SONU');
 f.change('AGENT_REPLY_NO_TERMINAL');
 assert.equal(f.v2().reply,null);
 f.advance(4499);assert.equal(f.v2().reply,null);
 f.advance(1);assert.equal(f.v2().reply.userTurn,'new-user');
 f.change('BUSY');assert.equal(f.v2().reply,null);
});
test("V2 preserves Markdown soft breaks and quote/code boundaries",()=>{
 const loc={hostname:"chatgpt.com",href:"https://chatgpt.com/g/project-x/c/soft",origin:"https://chatgpt.com"},w={};w.top=w;
 let now=0;
 const text=value=>({nodeType:3,nodeValue:value,textContent:value});
 const elem=(tag,children)=>({tagName:tag,childNodes:children,textContent:children.map(x=>x.textContent).join("")});
 const block=elem("DIV",[elem("P",[text("ISTEKLER\n[LOOP 20]\nISTEKLER SONU")])]);
 block.innerText="ISTEKLER [LOOP 20] ISTEKLER SONU";
 const user={getClientRects:()=>[{}],getAttribute:k=>k==="data-message-author-role"?"user":k==="data-message-id"?"u":null,innerText:"task",compareDocumentPosition:()=>4};
 const assistant={getClientRects:()=>[{}],getAttribute:k=>k==="data-message-author-role"?"assistant":null,querySelector:()=>block,querySelectorAll:()=>[block],closest:()=>({querySelector:()=>({})})};
 const editor={getClientRects:()=>[{}],innerText:""};
 const doc={documentElement:{},addEventListener(){},querySelectorAll(s){
   if(s==='[data-message-author-role]')return [user,assistant];
   if(s.includes('prompt-textarea'))return [editor];
   return [];
 }};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:doc,Date:{now:()=>now},MutationObserver:class{observe(){}},setInterval(){},setTimeout(){},clearTimeout(){},HTMLAnchorElement:class{}});
 assert.equal(w.__floatingV2Snapshot().reply,null);
 now=1800;assert.equal(w.__floatingV2Snapshot().reply.text,"ISTEKLER\n[LOOP 20]\nISTEKLER SONU");
 block.childNodes=[elem("PRE",[text("ISTEKLER\n[LOOP 20]\nISTEKLER SONU")])];
 assert.equal(w.__floatingV2Snapshot().reply,null);
 now=3600;assert.equal(w.__floatingV2Snapshot().reply.text,"~~~\nISTEKLER\n[LOOP 20]\nISTEKLER SONU\n~~~");
});

 test("Natural Loop fast response recovers only a fresh paired completed duration",()=>{
 const f=fixture();f.agentUser("Loop kullanabilirsin.",{"data-message-id":"natural-user"});f.agentResponse("20 saniye sonra tekrar kontrol edelim.");f.change("AGENT_REPLY");assert.equal(f.readReply(),null);f.advance(1800);f.tick();const r=f.readReply();assert.equal(r.freshLoopTurn,true);assert.equal(r.naturalWake,false);assert.equal(r.userMessageId,"natural-user");assert.equal(f.readReply().revision,r.revision);
 });
 test("Natural Loop needs no chat permission and ignores legacy protocol",()=>{
 const f=fixture();f.agentUser("Sohbet",{"data-message-id":"ordinary"});f.agentResponse("20 saniye sonra tekrar kontrol edelim.");f.change("AGENT_REPLY");f.advance(1800);f.tick();assert.equal(f.readReply().freshLoopTurn,true);assert.equal(f.readReply().naturalWake,false);
 const g=fixture();g.agentUser("Loop kullanabilirsin.",{"data-message-id":"old-envelope"});g.agentResponse("ISTEKLER\n[LOOP 20]\nISTEKLER SONU");g.change("AGENT_REPLY");g.advance(1800);g.tick();assert.equal(g.readReply(),null);
 });

 test("Independent timer sees empty composer without legacy key and sends once",()=>{
 const f=sendFixture();assert.equal(f.w.__floatingSnapshot().draftClear,true);f.setAttachment(true);assert.equal(f.w.__floatingSnapshot().draftClear,false);f.setAttachment(false);const msg="Floating Browser zamanlayıcısı: İstenen süre doldu. Önceki yetkili işi kontrol et.";assert.equal(f.prepare(msg),"PREPARED");assert.equal(f.w.__floatingQuickCommit(),"WAIT");assert.equal(f.w.__floatingQuickStatus(),"SENT");assert.equal(f.counts().clicks,1);
 });

 test("Natural timer recovers fresh duration when terminal controls are absent",()=>{
 const f=fixture();f.agentUser("Yeni görev",{"data-message-id":"natural-no-terminal"});f.agentResponse("20 saniye sonra tekrar kontrol edelim.");f.change("AGENT_REPLY_NO_TERMINAL");f.advance(4499);assert.equal(f.readReply(),null);f.advance(1);f.tick();assert.equal(f.readReply().freshLoopTurn,true);assert.equal(f.readReply().userMessageId,"natural-no-terminal");
 });
 test("Natural timer must not recover a duration after navigating to an existing reply",()=>{
 const f=fixture();f.agentUser("Eski görev",{"data-message-id":"old-natural"});f.agentResponse("20 saniye sonra tekrar kontrol edelim.");f.loc.href="https://chatgpt.com/c/another";f.change("AGENT_REPLY");f.advance(5000);f.tick();assert.equal(f.readReply(),null);
 });
