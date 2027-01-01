const test=require('node:test');
const assert=require('node:assert/strict');
const vm=require('node:vm');
const fs=require('node:fs');
const source=fs.readFileSync('app/src/main/assets/browser.js','utf8');
const loopInstruction="Gerekirse mevcut görev için Smart Loop'u kullan. Gerekiyorsa yanıtın sonunda, kod bloğu dışında Senden şunları istiyorum: satırını yaz; istekleri boş satırla ayır (en çok 12); İsteklerim bu kadar. satırıyla bitir. Yetki sınırlarını ve gerçek onayları koru. Önce bu turda yapabildiğin işi yap. Yalnız mevcut yetkili iş için gerçek bir sonraki kontrol gerekiyorsa, işlem veya bağımlılığın tahmini hazır olma süresini düşün; her turda aynı kısa aralığı isteme. İlerleme yoksa önceki beklemeye göre aralığı artır; tamamlanma yaklaştığında azalt. Sabit varsayılan süre yok. Tek bir istek: N saniye sonra bana tekrar yaz. (N yerine 10–3600 arasında uygun tam sayı). İş bittiyse Döngüyü tamamla. / Devam gereksiz veya mümkün değilse Döngüyü durdur. / Gerçek kullanıcı bilgisi veya onayı gerekiyorsa Yanıtımı bekle. Otomatik süre uzatma veya onay atlama yok.";
const naturalWake="Önceki görevi kontrol et. "+loopInstruction;
function fixture(initialUrl='https://chatgpt.com/c/1',bridge=true,mediaDevices=undefined){
 let state='IDLE',now=0,next=1,observer,periodic,agentUser=null,agentResponse=null,quotedRelay=false,headingMode=false;
 const timers=new Map(),out=[],mediaErrors=[],listeners={};
 const el={getClientRects:()=>[{}],innerText:'network error'};
 const send={getClientRects:()=>[{}],disabled:false,getAttribute:k=>k==="data-testid"?"send-button":null};
 const form={querySelectorAll:()=>[send]};
 const editor={tagName:"DIV",getClientRects:()=>[{}],innerText:"",closest:()=>form};
 const loc={hostname:'chatgpt.com',href:initialUrl,origin:'https://chatgpt.com'};
 class Anchor{click(){}}
 const w={FloatingBridge:{postMessage:v=>{const o=JSON.parse(v);if(o.kind==='phase')out.push(o.value);if(o.kind==='media-error')mediaErrors.push(o)}}};w.top=w;w.addEventListener=(name,fn)=>{(listeners["window:"+name]??=[]).push(fn)};if(!bridge)delete w.FloatingBridge;
 const ctx={window:w,location:loc,navigator:{mediaDevices},HTMLAnchorElement:Anchor,
  Date:{now:()=>now},
  document:{documentElement:{},addEventListener(name,fn){(listeners[name]??=[]).push(fn)},querySelectorAll(s){
   if(s==='[data-message-author-role]'&&agentUser&&['AGENT_REPLY','AGENT_REPLY_NO_TERMINAL','AGENT_TEAM_REPLY'].includes(state)){
     const response=agentResponse??(state==='AGENT_TEAM_REPLY'?'Hazırım, görevimi bekliyorum.':'Working\nSenden şunları istiyorum:\n10 saniye sonra bana tekrar yaz.\nİsteklerim bu kadar.');
     if(headingMode)return [];
     return [agentUser,{...el,innerText:response,textContent:response,querySelectorAll:s=>s==="pre,blockquote,code"&&quotedRelay?[{innerText:response}]:[],getAttribute:k=>k==='data-message-author-role'?'assistant':k==='data-message-id'?'assistant-new':null,closest:()=>({querySelector:()=>state==='AGENT_REPLY'?el:null})}];
   }
   if(s==="h4[data-conversation-role]"&&headingMode&&agentUser&&state==="AGENT_REPLY"){
     return ["user","assistant"].map((kind,index)=>{
       const value=kind==="user"?agentUser.innerText:agentResponse;
       const body={...el,innerText:value,textContent:value};
       const h={...el,tagName:"H4",getAttribute:k=>k==="data-conversation-role"?kind:null,nextElementSibling:body};
       const turn={...el,children:[h,body],innerText:"Heading\\n"+value,getAttribute:()=>null,
         querySelector:s=>s==="h4[data-conversation-role]"?h:null,
         querySelectorAll:s=>s==="h4[data-conversation-role]"?[h]:[],
         contains:n=>n===h||n===body,compareDocumentPosition:()=>index===0?4:2};
       h.parentElement=turn;return h;
     });
   }
   if(s.includes('stop-button'))return state==='BUSY'?[el]:[];
   if(s==='[role="alert"]')return state==='ERROR'?[el]:[];
   if(s==='[role="dialog"] button')return state==='ACTION'?[{...el,innerText:'Confirm'}]:[];
   if(s.includes('prompt-textarea'))return ['UNKNOWN','UNKNOWN_REPLY','UNKNOWN_TERMINAL'].includes(state)?[]:[editor];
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
 return{out,loc,mediaErrors,win:w,doc:ctx.document,listeners,diagnostics:(include=false)=>w.__floatingDiagnostics(include),headingMode:()=>{headingMode=true},scanStatus:()=>w.__floatingSnapshot().agentScanStatus,identity:(ticket)=>w.__floatingSnapshot(false,false,ticket).identity,readReply:(key,expected)=>w.__floatingReadReply(key,expected),orchSnapshot:()=>w.__floatingSnapshot(),setOrchestrator:(key,expected="")=>w.__floatingSetPromptHook({scope:'chatgpt.com'+loc.href.replace(/^https:\/\/[^/]+/,'').split(/[?#]/)[0].replace(/\/$/,'').replace(/^$/,'/'),prefix:'',suffix:'',orchestratorKey:key,orchestratorExpected:expected}),setAgent:(key,receipt=null,orch="")=>w.__floatingSetPromptHook({scope:'chatgpt.com'+loc.href.replace(/^https:\/\/[^/]+/,'').split(/[?#]/)[0].replace(/\/$/,'').replace(/^$/,'/'),prefix:'',suffix:loopInstruction,agentKey:key,loopInstruction,nativeReceipt:receipt,orchestratorKey:orch}),agentResponse(text){agentResponse=text},quoteRelay(v){quotedRelay=v},agentUser(text,attrs={},localSend=true){
   if(localSend&&text.includes(loopInstruction)){
     editor.innerText=text;
     let prevented=false;
     for(const fn of listeners.click||[])fn({isTrusted:true,target:send,preventDefault(){prevented=true},stopImmediatePropagation(){}});
     assert.equal(prevented,false,"fixture models a trusted send with the complete existing natural hook");
     editor.innerText="";
   }
   agentUser={...el,innerText:text,textContent:text,getAttribute:k=>k==='data-message-author-role'?'user':attrs[k]??null,compareDocumentPosition:()=>4};
 },bubbleToggle(label="Daha fazla göster",following="",wrongLink=false){
   const node={innerText:label,textContent:label,parentNode:agentUser,nextSibling:following?{textContent:following,nextSibling:null}:null};
   agentUser.innerText+="\n\n"+label+following;agentUser.textContent=agentUser.innerText;
   agentUser.querySelectorAll=s=>s==='button,[role="button"]'?[node]:s==="a[href]"&&wrongLink?[{innerText:"https://github.com/owner/repo/issues/4",getAttribute:()=>"https://github.com/owner/repo/issues/5"}]:[];
 },prepare:(url,revision,text)=>w.__floatingQuickPrepare(url,revision,text),snapshot:()=>w.__floatingPhase(),change(s){state=s;observer();advance(180)},advance,tick(){periodic()}};
}
function scrollFixture(){
 const f=fixture();let y=200,h=500,extent=2000;
 const scroller={scrollTop:220,get clientHeight(){return h},get scrollHeight(){return extent},
   getBoundingClientRect:()=>({top:0,bottom:h}),contains:n=>n===message,
   scrollTo:({top})=>{scroller.scrollTop=top}};
 const message={parentElement:scroller,getClientRects:()=>[{}],getAttribute:k=>k==="data-message-author-role"?"assistant":null,
   getBoundingClientRect:()=>({top:y-scroller.scrollTop,bottom:y+160-scroller.scrollTop}),querySelectorAll:()=>[]};
 f.win.innerWidth=320;f.win.innerHeight=h;f.win.getComputedStyle=()=>({overflowY:"auto"});
 const query=f.doc.querySelectorAll;
 f.doc.querySelectorAll=s=>s==="[data-message-author-role]"||s.startsWith("[data-message-author-role],")?[message]:query(s);
 return {...f,scroller,prepare:()=>f.win.__floatingPrepareResize(),hide:value=>f.win.__floatingViewportHidden(value),
   resize:(newY,newH,newExtent)=>{y=newY;h=newH;extent=newExtent;f.win.innerWidth+=50;f.win.innerHeight=h;scroller.scrollTop=0;
      for(const cb of f.listeners["window:resize"]||[])cb();},
   scroll:()=>{for(const cb of f.listeners.scroll||[])cb({});},
   touch:()=>{for(const cb of f.listeners.pointerdown||[])cb({isTrusted:true});}};
}
test('resize retains the visible reading anchor instead of jumping backwards',()=>{
 const f=scrollFixture();assert.equal(f.prepare(),true);
 f.resize(300,700,2500);f.advance(420);assert.equal(f.scroller.scrollTop,320);
});
test('resize preserves the bottom only if the reader was already at the bottom',()=>{
 const f=scrollFixture();f.scroller.scrollTop=1500;assert.equal(f.prepare(),true);
 f.resize(300,700,2600);f.advance(420);assert.equal(f.scroller.scrollTop,1900);
});
test('resize restoration never fights a new gesture or crosses conversations',()=>{
 const f=scrollFixture();f.prepare();f.resize(300,700,2500);f.touch();
 f.scroller.scrollTop=123;f.advance(450);assert.equal(f.scroller.scrollTop,123);
 const g=scrollFixture();g.prepare();g.resize(300,700,2500);g.loc.href="https://chatgpt.com/c/other";
 g.advance(450);assert.equal(g.scroller.scrollTop,0);
});
test('reopening a minimized chat restores the reading anchor after hidden rotation even without a resize event',()=>{
 const f=scrollFixture();f.hide(true);
 f.resize(300,700,2500);f.advance(5000);
 assert.equal(f.scroller.scrollTop,0);
 f.hide(false);f.advance(420);assert.equal(f.scroller.scrollTop,320);
 const g=scrollFixture();g.hide(true);g.loc.href="https://chatgpt.com/c/new";
 g.scroller.scrollTop=10;g.hide(false);g.advance(420);assert.equal(g.scroller.scrollTop,10);
});
test('cached reading anchor survives viewport change before native prepare arrives',()=>{
 const f=scrollFixture();f.scroll();f.advance(80);f.resize(350,700,2500);
 f.advance(420);assert.equal(f.scroller.scrollTop,370);
});
test('diagnostic export reports command type without transcript or capability',()=>{
 const f=fixture(),key='0123456789abcdef0123456789abcdef';
 f.setAgent(key);f.agentUser('private user text '+loopInstruction);
 f.agentResponse('private assistant text\nSenden şunları istiyorum:\nAna sohbete şu bilgiyi ilet: secret note\nİsteklerim bu kadar.');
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

test('AI grant recognizes a fresh natural instruction and a stable turn id',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task '+loopInstruction,{'data-turn-id':'turn-1'});
 f.change('BUSY');f.change('AGENT_REPLY');f.advance(1800);
 const reply=f.readReply(key);assert.equal(reply.agentGrant,true);assert.equal(reply.userMessageId,'turn-1');
 assert.equal(f.readReply('ffffffffffffffffffffffffffffffff').agentGrant,false);
});
test('AI terminal reply recovers without busy only after fresh matching grant',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task\n'+loopInstruction);
 f.change('AGENT_REPLY');assert.equal(f.readReply(key),null);
 f.advance(1800);f.tick();const reply=f.readReply(key);
 assert.equal(reply.agentGrant,true);assert.match(reply.userMessageId,/^content:/);
 assert.equal(f.readReply(key).revision,reply.revision);
});
test('AI exact command recovers with idle composer and no terminal controls',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task '+loopInstruction,{'data-turn-id':'turn-fresh'});
 f.change('AGENT_REPLY_NO_TERMINAL');f.advance(4499);assert.equal(f.readReply(key),null);
 f.advance(1);f.tick();const reply=f.readReply(key);
 assert.equal(reply.agentGrant,true);assert.equal(reply.revision,1);
});
test('status exposes verification during existing response stability window without authorizing early',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task '+loopInstruction,{'data-turn-id':'visible-progress'});
 f.change('BUSY');f.change('AGENT_TEAM_REPLY');
 assert.match(f.scanStatus(),/:settling$/);
 assert.equal(f.readReply(key),null);
 f.advance(1800);assert.ok(f.readReply(key));
 assert.doesNotMatch(f.scanStatus(),/:settling$/);
});
test('natural loop command without action controls needs a fresh instruction and stable completion',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task '+loopInstruction,{'data-turn-id':'team-fresh'});
 f.change('AGENT_REPLY_NO_TERMINAL');f.advance(4499);assert.equal(f.readReply(key),null);
 f.advance(1);f.tick();assert.equal(f.readReply(key).agentGrant,true);
 assert.match(f.readReply(key).text,/10 saniye sonra bana tekrar yaz/);
 const g=fixture();g.setAgent(key);g.agentUser('Task [FB_CAP:ffffffffffffffffffffffffffffffff] protocol');
 g.change('AGENT_REPLY_NO_TERMINAL');g.advance(5000);g.tick();assert.equal(g.readReply(key),null);
});
test('a changed completed reply can schedule a natural command without a grant',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.agentUser("Historical question",{"data-turn-id":"old"},false);
 f.agentResponse("Historical answer");f.change("AGENT_REPLY");f.setAgent(key);
 f.agentUser("Ordinary new question",{"data-turn-id":"new"},false);
 f.agentResponse("New answer\nSenden şunları istiyorum:\n60 saniye sonra bana tekrar yaz.\nİsteklerim bu kadar.");
 f.change("AGENT_REPLY_NO_TERMINAL");
 f.advance(4500);f.tick();
 const reply=f.readReply(key);assert.ok(reply);assert.equal(reply.agentGrant,false);
 assert.equal(reply.relaySafe,true);assert.match(reply.text,/60 saniye sonra/);
 const revision=reply.revision;f.advance(9000);f.tick();assert.equal(f.readReply(key).revision,revision);
});
test('compact command still requires a matching fresh grant',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task '+loopInstruction,{'data-turn-id':'short-fresh'});
 f.agentResponse('Senden şunları istiyorum:\n\nKullanabileceğim istekleri bana göster.\n\nİsteklerim bu kadar.');f.change('AGENT_REPLY_NO_TERMINAL');f.advance(4500);f.tick();
 assert.equal(f.readReply(key).agentFreshUserGrant,true);
 const bad=fixture();bad.setAgent(key);bad.agentUser('Task without grant');bad.agentResponse('Senden şunları istiyorum:\n\nKullanabileceğim istekleri bana göster.\n\nİsteklerim bu kadar.');
 bad.change('AGENT_REPLY_NO_TERMINAL');bad.advance(5000);bad.tick();assert.equal(bad.readReply(key),null);
});
test('copied natural wake and retired FB_WAKE text cannot authorize a scheduled step',()=>{
 const key='0123456789abcdef0123456789abcdef';
 for(const message of [naturalWake,'[FB_WAKE:'+key+':7] Continue']){
   const f=fixture();f.setAgent(key);f.agentUser(message,{'data-turn-id':'wake7'});
   f.agentResponse('Senden şunları istiyorum: 60 saniye sonra bana tekrar yaz. İsteklerim bu kadar.');
   f.change('AGENT_REPLY_NO_TERMINAL');f.advance(5000);f.tick();
   assert.equal(f.readReply(key),null);
   f.change('BUSY');f.agentResponse('New response\nSenden şunları istiyorum:\n60 saniye sonra bana tekrar yaz.\nİsteklerim bu kadar.');f.change('AGENT_REPLY');f.advance(1800);
   const reply=f.readReply(key);assert.ok(reply);assert.equal(reply.wakeStep,-1);assert.equal(reply.agentFreshUserGrant,false);
 }
});
test('rendered code or quoted envelope cannot authorize a natural loop',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task '+loopInstruction,{'data-turn-id':'quote'});
 f.agentResponse('Senden şunları istiyorum:\n60 saniye sonra bana tekrar yaz.\nİsteklerim bu kadar.');
 f.quoteRelay(true);f.change('AGENT_REPLY_NO_TERMINAL');f.advance(5000);f.tick();
 assert.equal(f.readReply(key),null);
 f.change('AGENT_REPLY');f.advance(1800);f.tick();
 assert.equal(f.readReply(key).relaySafe,false);
 assert.equal(f.diagnostics().command,'NONE');
});
test('retired command text cannot recover a no-terminal reply',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.setAgent(key);f.agentUser('Task '+loopInstruction,{'data-turn-id':'legacy'});
 f.agentResponse('FB LOOP 60');f.change('AGENT_REPLY_NO_TERMINAL');f.advance(5000);f.tick();
 assert.equal(f.readReply(key),null);
});
test('old grant visible before configuration is not a fresh completion',()=>{
 const key='0123456789abcdef0123456789abcdef',f=fixture();
 f.agentUser('Task '+loopInstruction);f.change('AGENT_REPLY');f.setAgent(key);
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
 let attachment=false,buttonEnabled=true,sendMode="normal",insertMode="normal",projectForm=false,submits=0,paired=false,repeatTurn=null,repeatHistory=null;
 const send={getClientRects:visible,get disabled(){return !buttonEnabled},getAttribute:k=>projectForm?({"data-composer-primary-action":"","type":"submit","aria-label":"Gönder"}[k]??null):({"data-testid":"composer-submit-button","aria-label":"Send message"}[k]??null),click(){clicks++;if(sendMode==="no-op")return;if(sendMode==="repeat-turn"||sendMode==="replace-old"){
   repeatTurn={...user,id:"",innerText:editor.innerText,textContent:editor.innerText,isConnected:true,compareDocumentPosition:()=>4};
   if(sendMode==="replace-old"){user.isConnected=false;reply.isConnected=false;repeatHistory=[repeatTurn];}
   else repeatHistory=[user,reply,repeatTurn];
   editor.innerText="";state="sent";return
 }if(sendMode==="different"){user.innerText=user.textContent="Different";editor.innerText="";state="sent";return}if(sendMode==="hidden"){editor.innerText="";state="busy";return}if(sendMode==="silent"){editor.innerText="";state="idle";return}user.innerText=user.textContent=editor.innerText;editor.innerText="";if(sendMode==="fast"){paired=true;user.id="u-fast";reply.innerText=reply.textContent="Already answered";state="reply";return}state="sent"}};
 const area={querySelectorAll:()=>[send],querySelector:()=>attachment?{}:null,
   getAttribute:k=>projectForm?({"data-composer-placement":"home","data-chatgpt-composer":""}[k]??null):null,
   requestSubmit(button){assert.equal(button,send);submits++;if(sendMode==="no-op")return;user.innerText=user.textContent=editor.innerText;editor.innerText="";state="sent"}};

 let editor={tagName:"DIV",getClientRects:visible,getAttribute:attrs({}),innerText:"",focus(){},closest:()=>area};
 const errors=[];
 const w={FloatingBridge:{postMessage(v){const o=JSON.parse(v);if(o.kind==="prompt-hook-error")errors.push(o.reason)}}};w.top=w;
 // Model a full DOM Range separately from a collapsed start/end caret.
 w.getSelection=()=>({removeAllRanges(){boundary=null;selectionTarget=null},addRange(r){selectionTarget=r.target;boundary=r.collapsed?r.start:"all"},rangeCount:selectionTarget?1:0});
 const doc={documentElement:{},title:"Test",addEventListener(name,fn){(listeners[name]??=[]).push(fn)},createRange(){return {target:null,collapsed:false,selectNodeContents(target){this.target=target;this.collapsed=false},collapse(start){this.collapsed=true;this.start=start}}},querySelectorAll(s){
   if(s==="[data-message-role]")return repeatHistory|| (state==="idle"||state==="busy"?[]:state==="sent"?[reply,user]:paired?[user,reply]:[reply]);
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
 return {r,w,get editor(){return editor},pairUser(text){paired=true;user.innerText=user.textContent=text;},repeatBaseline(text){
   paired=true;user.id="";user.innerText=user.textContent=text;user.isConnected=true;reply.isConnected=true;
   user.compareDocumentPosition=n=>n===reply||n===repeatTurn?4:2;
   reply.compareDocumentPosition=n=>n===repeatTurn?4:2;
   repeatHistory=[user,reply];state="reply";w.__floatingPhase();
 },finishRepeat(){
   const answer={...reply,id:"new-answer",innerText:"New result\n\nGörevimi tamamladım.",textContent:"New result\n\nGörevimi tamamladım.",compareDocumentPosition:()=>2};
   repeatHistory.push(answer);state="reply";w.__floatingPhase();advance(5000);
 },appendUntrackedRepeat(){
   repeatTurn={...user,id:"",isConnected:true,compareDocumentPosition:()=>4};
   repeatHistory.push(repeatTurn);state="sent";w.__floatingPhase();
 },bubbleToggle(label="Daha fazla göster",following=""){
   const node={innerText:label,textContent:label,parentNode:user,nextSibling:following?{textContent:following,nextSibling:null}:null};
   user.innerText+="\n\n"+label+following;user.textContent=user.innerText;
   user.querySelectorAll=s=>s==='button,[role="button"]'?[node]:[];
 },replaceEditor(text=editor.innerText){editor={...editor,innerText:text,childNodes:undefined}},errors,loc,user,setProjectForm(v){projectForm=v},submissions:()=>submits,click:()=>intent("click",send),submit:()=>intent("submit",area,{submitter:send}),key:(extra={})=>intent("keydown",editor,{key:"Enter",...extra}),setAttachment(v){attachment=v},setButton(v){buttonEnabled=v},setSendMode(v){sendMode=v},setInsertMode(v){insertMode=v},change(v){state=v;w.__floatingPhase()},advance,counts:()=>({clicks,insertions}),prepare:(msg)=>w.__floatingQuickPrepare(loc.href,r.revision,msg)};
}
test("quick send verifies exact draft and clicks only once",()=>{
 const f=sendFixture();assert.equal(f.r.text,"Yeni cevap");assert.equal(f.prepare("Devam et"),"PREPARED");
 f.setButton(false);assert.equal(f.w.__floatingQuickCommit(),"WAIT_BUTTON");assert.equal(f.counts().clicks,0);
 f.setButton(true);assert.equal(f.w.__floatingQuickCommit(),"WAIT");assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.equal(f.w.__floatingQuickStatus(),"SENT");assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("loop send confirms exact new user turn even if assistant already answered",()=>{
 const f=sendFixture();f.setSendMode("fast");
 const message="[FB_WAKE:"+"a".repeat(32)+":1] Kontrol et.";
 assert.equal(f.prepare(message),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");
 assert.equal(f.w.__floatingQuickStatus(),"SENT");
 assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.equal(f.counts().clicks,1);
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

test("four isolated chat contexts recognize only their own fresh configured loop turns",()=>{
 const project="https://chatgpt.com/g/g-p-team/c/";
 const keys=["a","b","c","d"].map(v=>v.repeat(32));
 const tabs=keys.map((key,i)=>{const f=fixture(project+i);assert.equal(f.setAgent(key),true);return f});
 const deliver=(i,op,payload,turn)=>{
   const f=tabs[i],key=keys[i];
     f.agentUser("Task "+loopInstruction,{"data-turn-id":turn});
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

test("orchestrator readiness is per tab and excludes busy, unconfigured, attachment and changed scope",()=>{
 const key="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",aUrl="https://chatgpt.com/g/g-p-test/c/a",bUrl="https://chatgpt.com/g/g-p-test/c/b";
 const a=sendFixture("idle",aUrl),b=sendFixture("busy",bUrl);
 const configure=(f,url)=>f.w.__floatingSetPromptHook({scope:"chatgpt.com"+url.replace("https://chatgpt.com",""),prefix:"",suffix:"",orchestratorKey:key});
 const ready=f=>f.w.__floatingSnapshot().orchestratorReady;
 assert.equal(ready(a),false);configure(a,aUrl);configure(b,bUrl);
 assert.equal(ready(a),true);assert.equal(ready(b),false);
 b.change("idle");b.advance(5000);assert.equal(ready(b),true);
 b.setAttachment(true);assert.equal(ready(b),false);assert.equal(ready(a),true);
 b.setAttachment(false);b.loc.href="https://chatgpt.com/c/b";assert.equal(ready(b),false);
 b.loc.href=bUrl;configure(b,bUrl);assert.equal(ready(b),true);
});
test("retired team headers and bare old capabilities never authorize a loop",()=>{
 const key="a".repeat(32),url="https://chatgpt.com/g/g-p-team/c/worker";
 for(const message of ["[FB_TEAM_EVENT] Delivery: 12345678-1234-1234-1234-123456789abc\n[FB_CAP:"+key+"]","Ordinary task [FB_CAP:"+key+"]"]){
   const f=fixture(url);f.setAgent(key);
   f.agentUser(message,{"data-turn-id":"fresh"});
   f.change("AGENT_REPLY_NO_TERMINAL");f.advance(9000);f.tick();assert.equal(f.readReply(key),null);
   f.change("BUSY");f.agentResponse("New response\nSenden şunları istiyorum:\n60 saniye sonra bana tekrar yaz.\nİsteklerim bu kadar.");f.change("AGENT_REPLY");f.advance(1800);
   const reply=f.readReply(key);assert.ok(reply);assert.equal(reply.agentGrant,false);assert.equal(reply.wakeStep,-1);
 }
});

test("orchestrator works without enabling Smart Loop; fresh exact delivery has no capability",()=>{
 const f=fixture("https://chatgpt.com/g/g-p-test/c/root"),key="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
 assert.equal(f.setOrchestrator(key),true);
 f.agentUser("Yeni görevleri dağıt",{"data-turn-id":"new-user"});
 f.agentResponse("Ajanlara görev ver:\n\nA1'e şu görevi ver: https://github.com/owner/repo/issues/1\n\nGörev dağılımı bu kadar.");
 f.change("AGENT_REPLY_NO_TERMINAL");
 f.advance(4500);f.tick();
 const reply=f.readReply();
 assert.equal(reply.orchestratorFresh,true);
 assert.equal(reply.orchestratorSafe,true);
 assert.equal(reply.agentGrant,false);
 assert.equal(reply.userMessageId,"new-user");
 assert.equal(f.orchSnapshot().orchestratorConfigured,true);
 assert.equal(f.readReply().revision,reply.revision);
});
test("orchestrator activation does not revive historical replies or quoted completion",()=>{
 const f=fixture("https://chatgpt.com/g/g-p-test/c/root"),key="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
 f.agentUser("old request",{"data-turn-id":"old"});
 f.agentResponse("Görevimi tamamladım.");
 f.change("AGENT_REPLY");f.setOrchestrator(key);f.advance(5000);f.tick();
 assert.equal(f.readReply(),null);
 f.agentUser("manual repair",{"data-turn-id":"fresh"});
 f.quoteRelay(true);f.change("AGENT_REPLY");f.advance(1800);f.tick();
 const reply=f.readReply();
 assert.equal(reply.orchestratorFresh,true);
 assert.equal(reply.orchestratorSafe,false);
});
test("orchestrator scope and toggle are independent from the loop capability",()=>{
 const f=fixture("https://chatgpt.com/g/g-p-test/c/root"),key="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
 f.setOrchestrator(key);
 assert.equal(f.orchSnapshot().orchestratorConfigured,true);
 f.loc.href="https://chatgpt.com/g/g-p-test/c/foreign";f.tick();
 assert.equal(f.orchSnapshot().orchestratorConfigured,false);
 f.setOrchestrator(key);assert.equal(f.orchSnapshot().orchestratorConfigured,true);
 f.setOrchestrator("");assert.equal(f.orchSnapshot().orchestratorConfigured,false);
});
test("exact orchestrator assignment can recover a first reply after document reload",()=>{
 const f=fixture("https://chatgpt.com/g/g-p-test/c/child"),key="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
 const expected="A1, şu görevi yürüt: https://github.com/owner/repo/issues/1";
 f.agentUser(expected,{"data-turn-id":"assignment"});
 f.agentResponse("Görevimi tamamladım.");
 f.change("AGENT_REPLY");
 f.setOrchestrator(key,expected);f.tick();
 assert.equal(f.readReply("",expected),null);
 f.advance(1800);f.tick();
 assert.equal(f.readReply("",expected).orchestratorExpected,true);
 assert.equal(f.readReply("",expected+" changed").orchestratorExpected,false);
});

test("orchestrator transport accepts exact turn or observed generation and never overwrites or replays",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/a",key="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
 const configure=f=>f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/a",prefix:"",suffix:"",orchestratorKey:key});
 const msg="A1, şu görevi yürüt: https://github.com/owner/repo/issues/1";
 const f=sendFixture("idle",url);
 assert.equal(f.w.__floatingOrchestratorPrepare(url,msg,"one"),"STALE");
 configure(f);f.editor.innerText="User draft";
 assert.equal(f.w.__floatingOrchestratorPrepare(url,msg,"one"),"DRAFT_EXISTS");
 f.editor.innerText="";f.setAttachment(true);
 assert.equal(f.w.__floatingOrchestratorPrepare(url,msg,"one"),"DRAFT_EXISTS");
 f.setAttachment(false);
 assert.equal(f.w.__floatingOrchestratorPrepare(url,msg,"one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 assert.equal(f.w.__floatingQuickCommit("one"),"STALE");
 assert.equal(f.w.__floatingQuickStatus("one"),"SENT");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
 const g=sendFixture("idle",url);configure(g);g.setSendMode("hidden");
 assert.equal(g.w.__floatingOrchestratorPrepare(url,msg,"two"),"PREPARED");
 assert.equal(g.w.__floatingQuickCommit("two"),"WAIT");
 assert.equal(g.w.__floatingQuickStatus("two"),"PROGRESS");
 g.advance(90000);assert.equal(g.w.__floatingQuickStatus("two"),"PROGRESS");
 assert.equal(g.w.__floatingQuickCommit("two"),"STALE");
 assert.equal(g.counts().clicks,1);
});
test("retired agent mutation bridges are absent",()=>{
 const f=sendFixture("idle","https://chatgpt.com/g/g-p-test/c/a");
 for(const name of ["AgentPrepare","TeamPrepare","ReceiptPrepare","AgentReasoning","AgentHistory","AgentDeleteProbe","AgentDeleteResult","AgentHistoryList","AgentInspect"])
   assert.equal(f.w["__floating"+name],undefined,name);
});

test("orchestrator waits for a delayed exact first turn across project navigation",()=>{
 const home="https://chatgpt.com/g/g-p-test/project",url="https://chatgpt.com/g/g-p-test/c/a",key="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
 const f=sendFixture("idle",home);
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/project",prefix:"",suffix:"",orchestratorKey:key});
 const msg="A1, şu görevi yürüt: https://github.com/owner/repo/issues/1\n\nTalimatları oku.";
 f.setSendMode("silent");
 assert.equal(f.w.__floatingOrchestratorPrepare(home,msg,"one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 f.loc.href=url;f.advance(16000);
 assert.equal(f.w.__floatingQuickStatus("one"),"WAIT");
 f.user.id="new";f.user.innerText=f.user.textContent=msg.replace(/\n\n/g,"\n");f.change("sent");
 assert.equal(f.w.__floatingQuickStatus("one"),"SENT");
 assert.equal(f.w.__floatingQuickCommit("one"),"STALE");
 assert.equal(f.counts().clicks,1);
});
test("orchestrator never confirms a different new user message",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/a",key="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
 const f=sendFixture("idle",url);
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/a",prefix:"",suffix:"",orchestratorKey:key});
 f.setSendMode("different");
 assert.equal(f.w.__floatingOrchestratorPrepare(url,"Expected task","one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 f.advance(90000);assert.equal(f.w.__floatingQuickStatus("one"),"UNCERTAIN");
 assert.equal(f.counts().clicks,1);
});

test("natural loop wake carries its step only through the private one-click transaction",()=>{
 const f=sendFixture(),key="a".repeat(32),url=f.loc.href;
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"",suffix:"",agentKey:key,loopInstruction});
 assert.equal(f.w.__floatingQuickPrepare(url,f.r.revision,naturalWake,7,"b".repeat(32)),"STALE");
 assert.equal(f.w.__floatingQuickPrepare(url,f.r.revision,"Other task",7,key),"STALE");
 f.setSendMode("fast");
 assert.equal(f.w.__floatingQuickPrepare(url,f.r.revision,naturalWake,1001,key),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");
 assert.equal(f.w.__floatingQuickStatus(),"SENT");
 assert.equal(f.user.innerText,naturalWake);
 assert.ok(!f.user.innerText.includes(key)&&!f.user.innerText.includes("[FB_"));
 f.change("busy");f.change("reply");f.advance(1800);
 const reply=f.w.__floatingReadReply(key);
 assert.ok(reply);assert.equal(reply.wakeStep,1001);assert.equal(reply.agentFreshUserGrant,false);
 assert.equal(f.w.__floatingReadReply("b".repeat(32)).wakeStep,-1);
 assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.deepEqual(f.counts(),{clicks:1,insertions:1});
});
test("fresh natural loop grant cannot be reused across key or chat changes",()=>{
 const f=fixture(),key="a".repeat(32);
 f.setAgent(key);f.agentUser("Task "+loopInstruction,{"data-turn-id":"new"});
 f.change("AGENT_REPLY");f.advance(1800);f.tick();
 assert.equal(f.readReply(key).agentGrant,true);
 f.setAgent("b".repeat(32));
 assert.equal(f.readReply(key).agentGrant,false);
 assert.equal(f.readReply("b".repeat(32)).agentGrant,false);
});

test("a historical natural instruction hydrated after configuration is not a local send",()=>{
 const f=fixture(),key="a".repeat(32);
 f.setAgent(key);f.agentUser("Historical task "+loopInstruction,{"data-turn-id":"old"},false);
 f.change("AGENT_REPLY");f.advance(6000);f.tick();
 assert.equal(f.readReply(key),null);
 f.change("BUSY");f.agentResponse("New answer\nSenden şunları istiyorum:\n60 saniye sonra bana tekrar yaz.\nİsteklerim bu kadar.");
 f.change("AGENT_REPLY");f.advance(1800);
 const reply=f.readReply(key);assert.ok(reply);assert.equal(reply.agentFreshUserGrant,false);
});

test("private verified send intent survives new document without visible machine marker",()=>{
 const key="a".repeat(32),orch="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",home="https://chatgpt.com/g/g-p-test/project",url="https://chatgpt.com/g/g-p-test/c/child";
 const msg="A2, şu görevi yürüt: https://github.com/owner/repo/issues/4\n\n"+loopInstruction;
 const receipt={id:"private-attempt",route:home,bound:url,before:"",text:msg,key,step:0,generation:orch};
 const f=fixture(url);f.agentUser(msg,{"data-turn-id":"assignment"},false);
 f.agentResponse("Senden şunları istiyorum:\n60 saniye sonra bana tekrar yaz.\nİsteklerim bu kadar.");
 f.change("AGENT_REPLY");f.setAgent(key,receipt,orch);f.tick();f.advance(1800);f.tick();
 const reply=f.readReply(key,msg);
 assert.ok(reply);assert.equal(reply.agentFreshUserGrant,true);assert.equal(reply.orchestratorFresh,true);
 assert.equal(reply.orchestratorExpected,true);assert.equal(reply.nativeReceiptId,receipt.id);
 for(const bad of [{...receipt,before:"assignment"},{...receipt,text:"Different task "+loopInstruction},{...receipt,bound:home+"-other"},{...receipt,key:"b".repeat(32),generation:""}]){
   const g=fixture(url);g.agentUser(msg,{"data-turn-id":"assignment"},false);g.change("AGENT_REPLY");g.setAgent(key,bad);g.tick();g.advance(5000);g.tick();assert.equal(g.readReply(key),null);
 }
});
test("AI wake accepts observed generation but not a silent send or an unrelated turn",()=>{
 const key="a".repeat(32),f=sendFixture(),url=f.loc.href;
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"",suffix:"",agentKey:key,loopInstruction});
 f.setSendMode("silent");
 assert.equal(f.w.__floatingQuickPrepare(url,f.r.revision,naturalWake,2,key),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");
 assert.equal(f.w.__floatingQuickStatus(),"WAIT");
 f.advance(15000);assert.equal(f.w.__floatingQuickStatus(),"WAIT");
 f.user.id="wrong";f.user.innerText=f.user.textContent="Different";f.change("sent");
 assert.equal(f.w.__floatingQuickStatus(),"WAIT");
 f.advance(75000);assert.equal(f.w.__floatingQuickStatus(),"UNCERTAIN");
 assert.equal(f.counts().clicks,1);
});

test("loop wake confirms generation without a rendered user bubble",()=>{
 const key="a".repeat(32),f=sendFixture(),url=f.loc.href;
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/c/1",prefix:"",suffix:"",agentKey:key,loopInstruction});
 f.setSendMode("hidden");
 assert.equal(f.w.__floatingQuickPrepare(url,f.r.revision,naturalWake,2,key),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit(),"WAIT");
 assert.equal(f.w.__floatingQuickStatus(),"PROGRESS");
 assert.equal(f.w.__floatingQuickCommit(),"STALE");
 assert.equal(f.counts().clicks,1);
});
test("manual diagnostic export contains only the latest user and assistant messages",()=>{
 const f=fixture(),key="a".repeat(32);
 f.setAgent(key);f.agentUser("latest request "+loopInstruction);
 f.agentResponse("latest answer");f.change("AGENT_REPLY");
 assert.equal(f.diagnostics().lastMessages,undefined);
 const report=f.diagnostics(true);
 assert.equal(report.schema,2);assert.equal(report.lastMessages.user.text,"latest request "+loopInstruction);
 assert.equal(report.lastMessages.assistant.text,"latest answer");
 assert.equal(report.lastMessages.user.truncated,false);
 assert.ok(!JSON.stringify(report).includes(key));
 f.agentResponse("x".repeat(33000));f.change("AGENT_REPLY");
 assert.equal(f.diagnostics(true).lastMessages.assistant.text.length,32000);
 assert.equal(f.diagnostics(true).lastMessages.assistant.truncated,true);
});
test("role-heading-only turns expose the actual user and assistant content without headings",()=>{
 const f=fixture(),key="a".repeat(32);
 f.setAgent(key);f.headingMode();f.agentUser("latest natural request "+loopInstruction);
 f.agentResponse("Görevimi tamamladım.");f.change("AGENT_REPLY");
 const report=f.diagnostics(true);
 assert.equal(report.userPresent,true);assert.equal(report.userIdPresent,true);
 assert.equal(report.lastMessages.user.text,"latest natural request "+loopInstruction);
 assert.equal(report.lastMessages.assistant.text,"Görevimi tamamladım.");
 assert.equal(report.orchestratorCompletionShape,true);
});

test("memory trim honors Blob grace even when renderer timers are throttled",()=>{
 let now=1000,seq=0;
 const loc={hostname:"hy3d.dev",href:"https://hy3d.dev/test",origin:"https://hy3d.dev"};
 const w={FloatingBridge:{postMessage(){}}};w.top=w;
 class Anchor{click(){}}
 class PageURL extends URL{}
 PageURL.createObjectURL=()=>"blob:"+loc.origin+"/"+(++seq);
 PageURL.revokeObjectURL=()=>{};
 vm.runInNewContext(source,{window:w,location:loc,navigator:{},document:{addEventListener(){}},HTMLAnchorElement:Anchor,
   URL:PageURL,Blob,Date:{now:()=>now},setTimeout:()=>1,clearTimeout(){}});
 const kept=PageURL.createObjectURL(new Blob(["large file"]));
 const revoked=PageURL.createObjectURL(new Blob(["other file"]));
 PageURL.revokeObjectURL(revoked);
 now=15999;assert.equal(w.__floatingTrimIdleResources(),0);
 now=16000;assert.equal(w.__floatingTrimIdleResources(),1);
 now=60999;assert.equal(w.__floatingTrimIdleResources(),0);
 now=61000;assert.equal(w.__floatingTrimIdleResources(),1);
 assert.equal(w.__floatingTrimIdleResources(),0);
});

test("long assignment bubble with real Turkish expand button confirms exact clicked turn",()=>{
 const f=sendFixture("idle","https://chatgpt.com/g/g-p-test/c/a"),url=f.loc.href,msg="A2, şu görevi yürüt: https://github.com/owner/repo/issues/4\n\n"+loopInstruction;
 f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/a",prefix:"",suffix:"",orchestratorKey:"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"});
 assert.equal(f.w.__floatingOrchestratorPrepare(url,msg,"one"),"PREPARED");
 assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
 f.bubbleToggle();
 assert.equal(f.w.__floatingQuickStatus("one"),"SENT");
 assert.equal(f.counts().clicks,1);
});
test("literal or nonterminal show more text cannot prove a different assignment",()=>{
 for(const mode of ["literal","nonterminal","changed"]){
   const f=sendFixture("idle","https://chatgpt.com/g/g-p-test/c/a"),url=f.loc.href,msg="A2, exact assignment";
   f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/a",prefix:"",suffix:"",orchestratorKey:"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"});
 assert.equal(f.w.__floatingOrchestratorPrepare(url,msg,"one"),"PREPARED");
   assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
   if(mode==="literal")f.user.innerText=f.user.textContent=msg+"\n\nDaha fazla göster";
   else if(mode==="nonterminal")f.bubbleToggle("Daha fazla göster"," extra text");
   else{f.user.innerText=f.user.textContent="A3, different assignment";f.bubbleToggle();}
   assert.equal(f.w.__floatingQuickStatus("one"),"WAIT");
   f.advance(90000);assert.equal(f.w.__floatingQuickStatus("one"),"UNCERTAIN");assert.equal(f.counts().clicks,1);
 }
});
test("expanded assignment bubble preserves private Loop grant and orchestrator receipt after navigation",()=>{
 const key="a".repeat(32),orch="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",home="https://chatgpt.com/g/g-p-test/project",url="https://chatgpt.com/g/g-p-test/c/child";
 const msg="A2, şu görevi yürüt: https://github.com/owner/repo/issues/4\n\n"+loopInstruction;
 const receipt={id:"private-attempt",route:home,bound:url,before:"",text:msg,key,step:0,generation:orch};
 for(const label of ["Daha fazla göster","Show less"]){
   const f=fixture(url);f.agentUser(msg,{"data-turn-id":"assignment"},false);f.bubbleToggle(label);
   f.agentResponse("Senden şunları istiyorum:\n60 saniye sonra bana tekrar yaz.\nİsteklerim bu kadar.");
   f.change("AGENT_REPLY");f.setAgent(key,receipt,orch);f.tick();f.advance(5000);f.tick();
   const reply=f.readReply(key,msg);
   assert.ok(reply);assert.equal(reply.agentFreshUserGrant,true);assert.equal(reply.orchestratorFresh,true);
   assert.equal(reply.orchestratorExpected,true);assert.equal(reply.nativeReceiptId,receipt.id);
 }
 const f=fixture(url);f.agentUser(msg,{"data-turn-id":"assignment"},false);f.bubbleToggle("Daha fazla göster","",true);
 f.change("AGENT_REPLY");f.setAgent(key,receipt,orch);f.tick();f.advance(5000);f.tick();
 assert.equal(f.readReply(key),null);
});

test("same assignment in ID-less reused chat confirms only a structurally appended turn",()=>{
 const url="https://chatgpt.com/g/g-p-test/c/a",key="a".repeat(32),orch="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
 const msg="A2, exact assignment\n\n"+loopInstruction;
 for(const mode of ["repeat-turn","replace-old","no-op"]){
   const f=sendFixture("idle",url);
   f.repeatBaseline(msg);
   f.w.__floatingSetPromptHook({scope:"chatgpt.com/g/g-p-test/c/a",prefix:"",suffix:loopInstruction,agentKey:key,loopInstruction,orchestratorKey:orch,orchestratorExpected:msg});
   const before=f.w.__floatingSnapshot().orchestratorUserId;
   assert.match(before,/^content:/);
   f.setSendMode(mode);
   assert.equal(f.w.__floatingOrchestratorPrepare(url,msg,"one"),"PREPARED");
   assert.equal(f.w.__floatingQuickCommit("one"),"WAIT");
   if(mode==="repeat-turn"){
     assert.equal(f.w.__floatingQuickStatus("one"),"SENT");
     const after=f.w.__floatingSnapshot().orchestratorUserId;
     assert.notEqual(after,before);assert.match(after,/:turn:[0-9]+$/);
     f.finishRepeat();
     const result=f.w.__floatingReadReply(key,msg);
     assert.ok(result);assert.equal(result.orchestratorExpected,true);
     assert.equal(result.orchestratorFresh,true);assert.equal(result.agentFreshUserGrant,true);
     assert.equal(result.userMessageId,after);
     // The same verified click cannot mint a second private turn alias.
     f.appendUntrackedRepeat();
     assert.equal(f.w.__floatingSnapshot().orchestratorUserId,before);
   }else{
     assert.equal(f.w.__floatingQuickStatus("one"),"WAIT");
     f.advance(90000);assert.equal(f.w.__floatingQuickStatus("one"),"UNCERTAIN");
   }
   assert.equal(f.counts().clicks,1);
 }
});
