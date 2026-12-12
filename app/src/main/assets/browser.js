(()=> {
 if(window!==window.top||window.__floatingBrowserInstalled)return;window.__floatingBrowserInstalled=true;
 const bridge=()=>window.FloatingBridge;
 const post=o=>{if(bridge())bridge().postMessage(JSON.stringify(o));};
 const isChat=location.hostname==="chatgpt.com"||location.hostname==="chat.openai.com";
 if(isChat){
   // Observe only the failure name; never record, transmit, or inspect audio, constraints or transcripts.
   const media=navigator.mediaDevices;
   if(media&&typeof media.getUserMedia==="function"){
     try{
       const original=media.getUserMedia;
       const names=new Set(["NotAllowedError","NotReadableError","NotFoundError","AbortError","OverconstrainedError","InvalidStateError","NotSupportedError","SecurityError","TypeError"]);
       media.getUserMedia=function(...args){
         const result=Reflect.apply(original,this,args);
         result.then(undefined,error=>{
           const name=error?.name;
           try{post({kind:"media-error",code:names.has(name)?name:"UnknownError"});}catch(_){}
         });
         return result;
       };
     }catch(_){}
   }
   let busySeen=false,last="",url=location.href,timer=0,readyTimer=0,baseline="",responseSeen=false,readySignature="";
   let miniMonitor=false,monitorToken="",phaseSequence=0;
   const visible=e=>!!e&&e.getClientRects().length>0;
   const monitorVisible=e=>{
     if(!e)return false;
     if(visible(e))return true;
     if(!miniMonitor)return false;
     for(let node=e;node;node=node.parentElement){
       if(node.matches?.('[hidden],[aria-hidden="true"],[inert]'))return false;
     }
     if(typeof getComputedStyle==="function"){
       const style=getComputedStyle(e);
       if(style.display==="none"||style.visibility==="hidden")return false;
     }
     return true;
   };
   const route=u=>u.replace(/^https?:\/\/[^/]+/,"").split(/[?#]/)[0].replace(/\/$/,"")||"/";
   const all=sel=>Array.from(document.querySelectorAll(sel)).filter(visible);
   const monitorAll=sel=>Array.from(document.querySelectorAll(sel)).filter(monitorVisible);
   // Input events are used only as a timing signal: no key, text or draft capture.
   let lastInputAt=-Infinity,lastScanAt=-Infinity,lastSendAt=-Infinity;
   let knownMessage="",inferredBusy=false,readySince=0,scanCount=0,sendCount=0;
   let evidence={state:"UNKNOWN",stop:false,stream:false,composer:false,role:"none",terminal:false};
   const editorSelector='#prompt-textarea,textarea[name="prompt"],form[data-chatgpt-composer] [contenteditable="true"],[contenteditable="true"].ProseMirror,form [contenteditable="true"][role="textbox"]';
   const typing=()=>Date.now()-lastInputAt<750&&last!=="BUSY"&&last!=="ACTION"&&!busySeen;
   function noteInput(event){if(event.target?.closest?.(editorSelector))lastInputAt=Date.now();}
   for(const name of ["beforeinput","input","compositionstart","compositionend"])document.addEventListener(name,noteInput,true);
   function endTyping(){
     lastInputAt=-Infinity;lastSendAt=Date.now();sendCount++;
     // A pending typing deferral must not delay the send-state transition.
     if(timer){clearTimeout(timer);timer=0;}
     scheduleScan();
   }
   document.addEventListener("submit",endTyping,true);
   document.addEventListener("keydown",e=>{
     if(e.key==="Enter"&&!e.shiftKey&&!e.ctrlKey&&!e.altKey&&!e.metaKey&&!e.isComposing&&e.target?.closest?.(editorSelector))endTyping();
   },true);
   document.addEventListener("click",e=>{
     if(e.target?.closest?.('#composer-submit-button,[data-testid="send-button"],button[aria-label="Send message"],button[aria-label="Send prompt"],button[aria-label="Gönder"],button[aria-label="Mesaj gönder"]'))endTyping();
   },true);
   // Rendering only: preserve React's nodes, network data, selection and all recent turns.
   // The CSS sibling filter is deliberately narrow and fails closed on unsupported engines.
   let renderStyle=null;
   const turns='article[data-testid^="conversation-turn-"],section[data-testid^="conversation-turn-"],article[data-turn-id][data-turn]';
   const oldTurns=':is('+turns+'):nth-last-child(n+9 of '+turns+'):not(:focus-within)';
   window.__floatingRendering=enabled=>{
     if(!enabled){renderStyle?.remove();renderStyle=null;return;}
     if(renderStyle?.isConnected)return;
     if(typeof CSS==="undefined"||!CSS.supports("content-visibility","auto")||
        !CSS.supports("contain-intrinsic-block-size","auto 320px")||!CSS.supports("selector("+oldTurns+")")||
        !document.createElement||!document.documentElement)return;
     try{
       renderStyle=document.createElement("style");
       renderStyle.textContent=oldTurns+' { content-visibility: auto; contain-intrinsic-block-size: auto 320px; }';
       (document.head||document.documentElement).appendChild(renderStyle);
     }catch(_){renderStyle=null;}
   };
   // Multiple generations of the public conversation DOM coexist.
   const role=e=>e?.getAttribute?.("data-message-author-role")||e?.getAttribute?.("data-message-role")||
     e?.getAttribute?.("data-turn")||({"assistant-message":"assistant","user-message":"user"})[e?.getAttribute?.("data-testid")]||
     e?.querySelector?.('h4[data-conversation-role]')?.getAttribute?.("data-conversation-role");
   function latestMessage(){
     for(const selector of ['[data-message-author-role]','[data-message-role]','[data-testid="assistant-message"],[data-testid="user-message"]','article[data-turn],section[data-turn]','[data-chatgpt-search-unit-key]']){
       const messages=document.querySelectorAll(selector);
       // Avoid forcing layout of every historical message, including deferred turns.
       for(let i=messages.length-1;i>=0;i--){
         const e=messages[i];
         if(["assistant","user"].includes(role(e))&&monitorVisible(e))return e;
       }
     }
     return null;
   }
   function messageBody(e){
     return e?.querySelector?.('[data-markdown-text-style],.markdown,[data-bubble-text]')||e;
   }
   let completedSignature="",revision=0,quick=null;
   function responseEvidence(){
     const e=latestMessage();
     if(!e)return {signature:"",terminal:false,messageKey:"",user:false,messageRole:"none"};
     const body=messageBody(e);
     const txt=(body.textContent||"").trim();
     const id=String(e.getAttribute?.("data-message-id")||e.id||"");
     const signature=txt.length?id+":"+txt.length+":"+txt.slice(-64):"";
     const messageKey=role(e)+":"+(id||signature);
     if(role(e)!=="assistant")return {signature:"",terminal:false,messageKey,user:true,messageRole:"user"};
     const turn=e.closest?.('[data-testid^="conversation-turn-"],article,[data-turn-id]')||e.parentElement||e;
     const terminal=!!turn.querySelector?.('[data-testid="copy-turn-action-button"],[data-testid="good-response-turn-action-button"],[data-testid="bad-response-turn-action-button"],[data-testid="regenerate-turn-action-button"],button[aria-label="Copy response"],button[aria-label="Yanıtı kopyala"],[data-testid="assistant-turn-action-copy"],[data-testid="turn-action-menu-button"]');
     return {signature,terminal,messageKey,user:false,messageRole:"assistant"};
   }
   function observed(){
     const labels=e=>{
       const attrs=[e.getAttribute?.("aria-label"),e.getAttribute?.("title"),e.getAttribute?.("data-testid")].filter(Boolean).join(" ");
       return attrs+" "+(e.textContent??e.innerText??"");
     };
     const stop=monitorAll('[data-testid="stop-button"],[data-testid="stop-generating-button"],[data-testid="stop-streaming-button"],[data-testid="composer-stop-button"],button[aria-label="Stop generating"],button[aria-label="Stop streaming"],button[aria-label="Stop responding"],button[aria-label="Üretimi durdur"],button[aria-label="Yanıtı durdur"],button[aria-label="Yanıt oluşturmayı durdur"],button[title="Stop generating"]').length>0;
     const composerButtons=monitorAll('#composer-submit-button,form[data-chatgpt-composer] button,[data-testid="composer-submit-button"],button[aria-label*="Stop" i],button[aria-label*="durdur" i]');
     const stopLabel=composerButtons.some(e=>/stop[- ](?:button|generating|streaming|responding|response)|(?:^|\s)stop(?:$|\s)|(?:yanıtı|üretimi|oluşturmayı|yanıt vermeyi|yanıt oluşturmayı|yanıt oluşturmayı|düşünmeyi|işlemi) durdur|^durdur$/i.test(labels(e)));
     const stream=monitorAll('[data-stream-active="true"],[data-is-streaming="true"],[data-message-author-role="assistant"][aria-busy="true"],[data-chatgpt-search-unit-key$=":assistant"][aria-busy="true"]').length>0;
     const busy=stop||stopLabel||stream;
     const alert=monitorAll('[role="alert"]').some(e=>/network error|something went wrong|error generating|bağlantı hatası|bir hata oluştu/i.test(e.innerText||""));
     const action=monitorAll('[role="dialog"] button').some(e=>/^(allow|approve|confirm|izin ver|onayla)$/i.test((e.innerText||"").trim()));
     const composer=monitorAll('#prompt-textarea,[data-testid="send-button"],[contenteditable="true"][role="textbox"],#composer-submit-button,form[data-chatgpt-composer] [contenteditable="true"],[contenteditable="true"].ProseMirror,button[aria-label="Send message"],button[aria-label="Send prompt"],#composer-background,[data-testid="voice-mode-button"],[data-testid="composer"],textarea[name="prompt"],button[aria-label="Send"],button[aria-label="Gönder"],button[aria-label="Mesaj gönder"]').length>0;
     const response=responseEvidence();
     const state=alert?"ERROR":action?"ACTION":busy?"BUSY":composer?"IDLE":"UNKNOWN";
     evidence={state,stop:stop||stopLabel,stream,composer,role:response.messageRole,terminal:response.terminal};
     return {state,...response};
   }
   function publish(state){
     if(last!==state){
       last=state;phaseSequence++;
       try{post({kind:"phase",value:state,url:location.href,revision,token:monitorToken,sequence:phaseSequence});}catch(_){}
     }
   }
   function cancelReady(){if(readyTimer)clearTimeout(readyTimer);readyTimer=0;readySignature="";readySince=0;}
   function scan(){
     lastScanAt=Date.now();scanCount++;
     if(url!==location.href){
       const changed=route(url)!==route(location.href);
       const sameTurn=(busySeen||Date.now()-lastSendAt<10000)&&(route(url)==="/"||(!/\/c\//.test(route(url))&&/\/c\//.test(route(location.href))));
       url=location.href;
       if(changed&&!sameTurn){busySeen=false;inferredBusy=false;responseSeen=false;baseline="";completedSignature="";knownMessage="";lastSendAt=-Infinity;last="";cancelReady();}
     }
     const o=observed(),state=o.state;
     // A verified new user turn after a send or an established assistant turn is
     // independent evidence of generation, even if the stop button changed.
     const newUser=o.user&&!!o.messageKey&&o.messageKey!==knownMessage&&
       (knownMessage.startsWith("assistant:")||Date.now()-lastSendAt<10000);
     const newAssistant=!o.user&&!!o.signature&&o.signature!==baseline&&
       o.messageKey!==knownMessage&&Date.now()-lastSendAt<120000;
     if(o.messageKey)knownMessage=o.messageKey;
     if((newUser||newAssistant)&&!busySeen&&state!=="ERROR"&&state!=="ACTION"){
       busySeen=true;inferredBusy=true;responseSeen=false;completedSignature="";
       lastSendAt=-Infinity;cancelReady();publish("BUSY");
     }
     if(state==="BUSY"){
       inferredBusy=false;
       if(!busySeen){busySeen=true;responseSeen=false;completedSignature="";}
       if(!o.user&&o.signature&&o.signature!==baseline)responseSeen=true;
       cancelReady();publish("BUSY");return;
     }
     if(state==="ERROR"){busySeen=false;inferredBusy=false;responseSeen=false;cancelReady();publish("ERROR");return;}
     if(state==="ACTION"){cancelReady();publish("ACTION");return;}
     if(busySeen&&!o.user&&o.signature&&o.signature!==baseline)responseSeen=true;
     const fallback=state==="UNKNOWN"&&responseSeen&&!!o.signature;
     // Without a visible stop signal, a composer alone is not proof of completion:
     // require a changed assistant response and its terminal controls.
     if(inferredBusy&&(!responseSeen||!o.terminal)){cancelReady();publish("BUSY");return;}
     if(busySeen&&(state==="IDLE"||fallback)){
       const fingerprint=state+":"+o.signature+":"+o.terminal;
       if(readySignature!==fingerprint){
         cancelReady();readySignature=fingerprint;readySince=Date.now();
       }
       const wait=state==="IDLE"||o.terminal?1800:4500;
       // Native polls can complete this debounce if Chromium throttles JS timers.
       if(Date.now()-readySince>=wait){
         cancelReady();
         completedSignature=responseSeen&&o.signature!==baseline?o.signature:"";
         if(completedSignature)revision++;
         busySeen=false;inferredBusy=false;responseSeen=false;baseline=o.signature;publish("READY");
       }else if(!readyTimer){
         readyTimer=setTimeout(()=>{readyTimer=0;scan();},Math.max(1,wait-(Date.now()-readySince)));
       }
       return;
     }
     cancelReady();
     if(last==="READY"&&(state==="IDLE"||state==="UNKNOWN"))return;
     if(!busySeen&&state==="IDLE")baseline=o.signature;
     publish(state);
   }
   // Native snapshots consume the same observer cache instead of performing duplicate scans.
   // Explicit quick-send / reply reads still validate synchronously.
   function scanIfDue(){if(url!==location.href||Date.now()-lastScanAt>=(typing()?1600:900))scan();}
   window.__floatingPhase=()=>{scan();return last||"UNKNOWN";};
   let titleRoute="",titleAt=-Infinity,titleLabel="";
   window.__floatingSnapshot=(renderOld,force=false,token="",mini=false)=>{
     if(typeof token==="string"&&token)monitorToken=token;
     miniMonitor=mini===true;
     if(typeof renderOld==="boolean")window.__floatingRendering(renderOld);
     if(force)scan();else scanIfDue();
     let title=document.title||"ChatGPT";
     if(/^ChatGPT$/i.test(title.trim())){
       if(titleRoute!==location.href||(!typing()&&Date.now()-titleAt>=10000)){
         titleRoute=location.href;titleAt=Date.now();
         const active=Array.from(document.querySelectorAll('nav a[href],a[aria-current="page"][href]')).find(a=>route(a.href||"")===route(location.href));
         titleLabel=(active?.textContent??active?.innerText??"").trim();
       }
       if(titleLabel)title=titleLabel;
     }
     return {phase:last||"UNKNOWN",title:title.slice(0,100),url:location.href,revision,token:monitorToken,sequence:phaseSequence,
       diagnostic:{...evidence,scanCount,sendCount,busySeen,inferredBusy,responseSeen,mini:miniMonitor,hidden:document.hidden===true}};
   };
   function mediaAttachments(e){
     const links=Array.from(e?.querySelectorAll?.('a[href]')||[]);
     const items=[],seen=new Set();
     for(const a of links){
       const name=(a.download||a.innerText||a.textContent||"").trim().slice(0,160);
       if(!/\.(mp4|webm|mov|m4v|mp3|wav|ogg|m4a|aac|flac|png|jpe?g|gif|webp|bmp|avif)(?:\s|$)/i.test(name))continue;
       let target;try{target=new URL(a.href,location.href);}catch(_){continue;}
       if(!(target.protocol==="blob:"&&target.origin===location.origin||target.protocol==="https:"&&target.origin===location.origin||target.protocol==="data:"&&/^data:(image|video|audio)\//i.test(a.href)))continue;
       if(seen.has(a.href))continue;seen.add(a.href);
       items.push({name,url:a.href});if(items.length>=12)break;
     }
     return items;
   }
   window.__floatingReadReply=()=>{
     scan();
     const e=latestMessage(),ev=responseEvidence();
     if(last!=="READY"||!completedSignature||ev.signature!==completedSignature||role(e)!=="assistant")return null;
     const body=messageBody(e);
     const text=(body.innerText||body.textContent||"").trim();
     if(!text)return null;
     return {url:location.href,revision,text:text.slice(0,32000),truncated:text.length>32000,attachments:mediaAttachments(e).map(a=>a.name)};
   };
   window.__floatingPreviewAttachment=(expectedUrl,expectedRevision,index,ticket)=>{
     scan();
     if(location.href!==expectedUrl||revision!==expectedRevision||last!=="READY"||!completedSignature||responseEvidence().signature!==completedSignature)return false;
     const a=mediaAttachments(latestMessage())[index];
     if(!a||typeof ticket!=="string"||!ticket)return false;
     transfer(a.url,a.name,ticket);return true;
   };
   function composer(){
     for(const selector of ['#prompt-textarea','form[data-chatgpt-composer] [contenteditable="true"]','textarea[name="prompt"]','form [contenteditable="true"][role="textbox"]']){
       const e=all(selector).find(e=>!e.disabled&&!e.readOnly&&e.getAttribute?.("aria-disabled")!=="true");
       if(e)return e;
     }
     return null;
   }
   const draft=e=>(e?.value??e?.innerText??e?.textContent??"").trim();
   function sendButton(e){
     const area=e.closest?.('form')||e.closest?.('[data-testid="composer"]');
     const candidates=Array.from((area||document).querySelectorAll('[data-testid="send-button"],#composer-submit-button,button[aria-label="Send message"],button[aria-label="Send prompt"],button[aria-label="Gönder"],button[aria-label="Mesaj gönder"]'));
     return candidates.find(b=>visible(b)&&!b.disabled&&b.getAttribute?.("aria-disabled")!=="true"&&
       [b.getAttribute?.("data-testid"),b.getAttribute?.("aria-label")].some(label=>/^(send-button|send message|send prompt|gönder|mesaj gönder)$/i.test(label||"")))||null;
   }
   function sameReply(expectedUrl,expectedRevision){
     return location.href===expectedUrl&&revision===expectedRevision&&last==="READY"&&
       !!completedSignature&&responseEvidence().signature===completedSignature&&observed().state==="IDLE";
   }
   // Called only by an explicit native send action. No API calls, no retries after click.
   window.__floatingQuickPrepare=(expectedUrl,expectedRevision,text)=>{
     scan();
     if(typeof text!=="string"||!text.trim()||text.length>4000||!sameReply(expectedUrl,expectedRevision))return "STALE";
     if(quick&&quick.state==="WAIT")return "PENDING";
     const e=composer();
     if(!e)return "NO_COMPOSER";
     const area=e.closest?.('form')||e.closest?.('[data-testid="composer"]')||document;
     if(draft(e)||area.querySelector?.('[data-testid="attachment-preview"],[data-testid="file-preview"],[data-testid="upload-preview"],[data-testid="file-attachment"],[data-testid="remove-attachment"],input[type="file"][value]:not([value=""])'))return "DRAFT_EXISTS";
     const msg=text.trim();
     try{
       e.focus();
       if(e.tagName==="TEXTAREA"||e.tagName==="INPUT"){
         const proto=e.tagName==="TEXTAREA"?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
         Object.getOwnPropertyDescriptor(proto,"value").set.call(e,msg);
         e.dispatchEvent(new Event("input",{bubbles:true}));
       }else{
         if(!document.execCommand("insertText",false,msg))return "INSERT_FAILED";
       }
     }catch(_){return "INSERT_FAILED";}
     if(draft(e)!==msg)return "INSERT_FAILED";
     quick={url:expectedUrl,revision:expectedRevision,text:msg,state:"PREPARED",before:latestMessage()};
     return "PREPARED";
   };
   window.__floatingQuickCommit=()=>{
     if(!quick||quick.state!=="PREPARED")return "STALE";
     scan();
     const e=composer();
     if(!sameReply(quick.url,quick.revision)||!e||draft(e)!==quick.text){quick.state="FAILED";return "STALE";}
     const button=sendButton(e);
     if(!button)return "WAIT_BUTTON";
     quick.state="WAIT";
     try{button.click();}catch(_){quick.state="FAILED";return "CLICK_FAILED";}
     return "WAIT";
   };
   window.__floatingQuickStatus=()=>{
     if(!quick||quick.state!=="WAIT")return quick?.state||"STALE";
     if(location.href!==quick.url)return "UNCERTAIN";
     const e=composer(),m=latestMessage();
     const body=messageBody(m);
     const userText=(body?.innerText||body?.textContent||"").trim();
     if((m!==quick.before&&role(m)==="user"&&userText===quick.text)||
       (observed().state==="BUSY"&&e&&!draft(e))){
       quick.state="SENT";return "SENT";
     }
     return "WAIT";
   };
   function scheduleScan(){
     if(timer)return;
     const run=()=>{
       timer=0;
       // Bounded deferral during typing, even under continuous input.
       // A route change or active response never waits for typing to finish.
       const left=1600-(Date.now()-lastScanAt);
       if(url===location.href&&typing()&&left>0){
         timer=setTimeout(run,Math.min(250,left));return;
       }
       scan();
     };
     timer=setTimeout(run,180);
   }
   const start=()=>{
     new MutationObserver(scheduleScan).observe(document.documentElement,{subtree:true,childList:true,characterData:true,attributes:true,attributeFilter:["aria-label","title","data-testid","disabled","aria-busy","data-stream-active","data-is-streaming","data-turn","data-message-role","data-message-author-role","hidden","aria-hidden"]});
     window.__floatingRendering(/* NATIVE_RENDER_OLD */ true);
     scan();setInterval(scanIfDue,2500);
   };
   if(document.documentElement)start();else document.addEventListener("DOMContentLoaded",start,{once:true});
 }
 let sequence=0,ackCounter=0;
 const pending=new Map();
 if(bridge())bridge().onmessage=e=>{const [key,ok]=String(e.data).split("|");const waiter=pending.get(key);if(waiter){pending.delete(key);clearTimeout(waiter.timeout);ok==="1"?waiter.resolve():waiter.reject(Error("transfer rejected"));}};
 // Replaced by native code only when the installed WebView supports ArrayBuffer messages.
 const binary=/* NATIVE_BINARY */ false;
 const send=(o,bytes=null)=>new Promise((resolve,reject)=>{
   if(!bridge()){reject(Error("transfer rejected"));return;}
   const ack=String(++ackCounter);
   const timeout=setTimeout(()=>{pending.delete(ack);reject(Error("transfer timeout"));},120000);
   pending.set(ack,{resolve,reject,timeout});
   try{
     if(bytes){
       const header="FB1|"+o.id+"|"+o.offset+"|"+ack+"\n";
       const frame=new Uint8Array(header.length+bytes.length);
       for(let i=0;i<header.length;i++)frame[i]=header.charCodeAt(i);
       frame.set(bytes,header.length);
       bridge().postMessage(frame.buffer);
     }else post({...o,ack});
   }catch(_){pending.delete(ack);clearTimeout(timeout);reject(Error("transfer rejected"));}
 });
 // Keep legacy text frames small; binary uses larger bounded frames with fewer acknowledgements.
 const CHUNK=binary?768*1024:192*1024,WINDOW=binary?2:4;
 // Keep a few original Blob references, not copies. Revoking the public URL still
 // takes effect immediately; a short local grace period lets an authorized download
 // listener use the already-created Blob even if its URL was revoked in the click stack.
 const recentBlobs=new Map();
 function dropBlob(key){
   const entry=recentBlobs.get(key);
   if(entry){clearTimeout(entry.timer);recentBlobs.delete(key);}
 }
 function retainBlob(key,blob,ms){
   dropBlob(key);
   // Bound idle retained references by count and aggregate bytes. A single large Blob
   // is allowed, so this does not impose a maximum downloadable file size.
   const limit=256*1024*1024;
   let retained=0;for(const e of recentBlobs.values())retained+=e.blob.size;
   while(recentBlobs.size>=8||(recentBlobs.size&&retained+blob.size>limit)){
     const oldest=recentBlobs.keys().next().value;retained-=recentBlobs.get(oldest).blob.size;dropBlob(oldest);
   }
   const entry={blob,timer:0};recentBlobs.set(key,entry);
   entry.timer=setTimeout(()=>{if(recentBlobs.get(key)===entry)dropBlob(key);},ms);
 }
 if(bridge()&&typeof Blob==="function"&&typeof URL.createObjectURL==="function"&&typeof URL.revokeObjectURL==="function"){
   try{
     const create=URL.createObjectURL,revoke=URL.revokeObjectURL;
     URL.createObjectURL=function(...args){
       const key=Reflect.apply(create,this,args);
       try{if(args[0] instanceof Blob)retainBlob(key,args[0],60000);}catch(_){}
       return key;
     };
     URL.revokeObjectURL=function(...args){
       const result=Reflect.apply(revoke,this,args);
       try{const key=String(args[0]),entry=recentBlobs.get(key);if(entry)retainBlob(key,entry.blob,15000);}catch(_){}
       return result;
     };
   }catch(_){}
 }
 const liveTransfers=new Map();
 window.__floatingCancelDownload=id=>{const task=liveTransfers.get(id);if(task){task.cancelled=true;task.controller?.abort();return true;}return false;};
 async function transfer(url,name,previewTicket=""){
   const id=Date.now()+"-"+(++sequence);
   let reader=null,begin=null,queue=[],offset=0,controller=null,stage="headers";
   const task={cancelled:false,controller:null};liveTransfers.set(id,task);
   let webBytes=0,sentBytes=0,requests=0,httpStatus=0,diagReady=false,reportedAt=0,diagStage="headers",previousFailure="",source="unknown";
   const metrics=()=>({webBytes,sentBytes,requests,httpStatus,stage:diagStage,previousFailure,source});
   function report(next,force=false){
     diagStage=next;
     const now=Date.now();
     if(!diagReady||(!force&&now-reportedAt<1000))return;
     reportedAt=now;
     try{post({kind:"diag",id,...metrics()});}catch(_){}
   }
   function safeFailure(e){
     const reason=String(e?.message||"");
     if(e?.name==="TypeError")return "network "+stage;
     return /^(network timeout|network|size mismatch|transfer timeout|transfer rejected|unexpected response|cancelled|HTTP [1-5][0-9]{2})$/.test(reason)?reason:"other";
   }
   const check=()=>{if(task.cancelled)throw Error("cancelled");};
   const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms));
   function newController(){
     controller=new AbortController();task.controller=controller;
   }
   // Bound header/body inactivity; abort the underlying request so a retry is not concurrent.
   function networkWait(p){
     const owner=controller;
     return new Promise((resolve,reject)=>{
       const timer=setTimeout(()=>{reject(Error("network timeout"));owner.abort();},60000);
       Promise.resolve(p).then(v=>{clearTimeout(timer);resolve(v);},e=>{clearTimeout(timer);reject(e);});
     });
   }
   const request=options=>{
     requests++;httpStatus=0;report(options.headers?"range":"headers",true);
     return networkWait(fetch(url,{credentials:"same-origin",signal:controller.signal,...options}));
   };
   // Rejections are observed immediately while the bounded pipeline is still filling.
   const settle=p=>p.then(()=>null,error=>error);
   async function drain(){const e=await queue.shift();if(e)throw e;}
   async function chunk(bytes){
     check();
     if(binary)queue.push(settle(send({kind:"chunk",id,offset},bytes)));
     else{
       const pieces=[];
       for(let j=0;j<bytes.length;j+=8192)pieces.push(String.fromCharCode.apply(null,bytes.subarray(j,j+8192)));
       queue.push(settle(send({kind:"chunk",id,offset,data:btoa(pieces.join(""))})));
     }
     offset+=bytes.length;sentBytes+=bytes.length;
     if(queue.length>=WINDOW){report("bridge");await drain();report("body");}
   }
   try{
     const target=new URL(url,location.href);
     if(target.protocol!=="blob:"&&target.protocol!=="data:"&&target.origin!==location.origin)throw Error("cross-origin");
     const held=target.protocol==="blob:"?recentBlobs.get(target.href)?.blob:null;
     source=held?"blob-direct":target.protocol==="blob:"?"blob-url":target.protocol==="data:"?"data":"https";
     // Capture the original Blob synchronously. If it is unavailable, start the
     // normal fetch in the click stack before the page can revoke the URL.
     check();newController();
     let responsePromise=held?null:request({});
     responsePromise?.catch(()=>{});
     begin=settle(send({kind:"begin",id,name:name||"download.bin",mime:"application/octet-stream",previewTicket}));
     const beginError=await begin;if(beginError)throw beginError;
     diagReady=true;report(held?"body":"headers",true);
     if(held){
       stage="body";
       const mime=held.type||"application/octet-stream",expected=held.size;
       if(/\.(zip|7z|rar|mp4|webm|mov|mp3|wav|png|jpe?g|gif|webp|apk|pdf)$/i.test(name||"")&&
          /^text\/html(?:;|$)/i.test(mime))throw Error("unexpected response");
       check();await send({kind:"meta",id,mime,expected});
       for(let at=0;at<expected;){
         check();
         const size=Math.min(CHUNK,expected-at);
         const data=new Uint8Array(await networkWait(held.slice(at,at+size).arrayBuffer()));
         check();if(data.length!==size)throw Error("size mismatch");
         webBytes+=data.length;at+=data.length;report("body");
         await chunk(data);
       }
       report("bridge",true);
       while(queue.length)await drain();
       check();report("finalizing",true);
       await send({kind:"end",id,total:offset,expected,...metrics()});
       return;
     }
     for(let attempt=0;;attempt++){
       try{
     stage="headers";
     const response=await responsePromise;
     httpStatus=response.status;report("response",true);
     if(!response.ok)throw Error("HTTP "+response.status);
     const mime=response.headers.get("content-type")||"application/octet-stream";
     // An authentication/error document must not be published as a ZIP or media file.
     if(/\.(zip|7z|rar|mp4|webm|mov|mp3|wav|png|jpe?g|gif|webp|apk|pdf)$/i.test(name||"")&&
        /^text\/html(?:;|$)/i.test(mime))throw Error("unexpected response");
      // A CORS-approved signed storage redirect is safe to stream. Fetch does not
     // forward same-origin credentials to the new origin.
     const length=response.headers.get("content-length");
     const encoding=response.headers.get("content-encoding");
     const sameResponse=!response.redirected||new URL(response.url).origin===location.origin;
     const identity=(sameResponse&&!encoding)||encoding?.toLowerCase()==="identity";
     const reliableLength=target.protocol==="blob:"||target.protocol==="data:"||identity;
     const expected=reliableLength&&length!==null&&Number.isSafeInteger(Number(length))&&Number(length)>=0?Number(length):-1;
     check();await send({kind:"meta",id,mime,expected});
     const etag=response.headers.get("etag")||"";
     // Only resume a byte-identical HTTP representation with a strong validator.
     const resumable=target.protocol==="https:"&&identity&&expected>0&&/^"[^"\r\n]+"$/.test(etag);
     if(!response.body)throw Error("network");
     stage="body";report("body",true);
     reader=response.body.getReader();
     const buffer=new Uint8Array(CHUNK);let used=0,attempts=0;
     async function resume(){
       const received=offset+used;
       check();if(!resumable||received>=expected||attempts>=3)return false;
       try{reader.releaseLock();}catch(_){}
       while(attempts<3){
         attempts++;
         await new Promise(resolve=>setTimeout(resolve,attempts*1200));check();
         let r;
         controller.abort();newController();
         try{r=await request({headers:{"Range":"bytes="+received+"-","If-Range":etag}});}catch(_){continue;}
         httpStatus=r.status;report("range",true);
         const cr=r.headers.get("content-range");
         const validEncoding=r.headers.get("content-encoding");
         const same=!r.redirected||new URL(r.url).origin===location.origin;
         if(r.status===206&&cr==="bytes "+received+"-"+(expected-1)+"/"+expected&&
            r.headers.get("etag")===etag&&((same&&!validEncoding)||validEncoding?.toLowerCase()==="identity")&&r.body){
           reader=r.body.getReader();report("body",true);return true;
         }
         try{await r.body?.cancel();}catch(_){}
         return false;
       }
       return false;
     }
     while(true){
       check();let result;
       try{result=await networkWait(reader.read());}
       catch(e){if(await resume())continue;throw e;}
       const {value,done}=result;
       if(done){
         if(expected>=0&&offset+used!==expected){
           if(await resume())continue;
           throw Error("size mismatch");
         }
         break;
       }
       webBytes+=value.length;report("body");
       for(let i=0;i<value.length;){
         const n=Math.min(CHUNK-used,value.length-i);buffer.set(value.subarray(i,i+n),used);used+=n;i+=n;
         if(used===CHUNK){await chunk(buffer);used=0;}
       }
     }
     if(used)await chunk(buffer.subarray(0,used));
     report("bridge",true);
     while(queue.length)await drain();
     if(expected>=0&&expected!==offset)throw Error("size mismatch");
     check();report("finalizing",true);await send({kind:"end",id,total:offset,expected,...metrics()});
     return;
       }catch(e){
         const reason=String(e?.message||"");
         const retryable=e?.name==="TypeError"||reason==="network"||reason==="network timeout"||reason==="size mismatch"||/^HTTP (408|429|5[0-9]{2})$/.test(reason);
         if(task.cancelled||target.protocol!=="https:"||attempt>=2||!retryable)throw e;
         previousFailure=safeFailure(e);report("retry",true);
         controller.abort();
         if(reader){try{await reader.cancel();}catch(_){}try{reader.releaseLock();}catch(_){}reader=null;}
         const errors=await Promise.all(queue);queue=[];
         const writeError=errors.find(Boolean);if(writeError)throw writeError;
         await send({kind:"restart",id});offset=0;
         await delay(1200*(attempt+1));
         check();newController();
         responsePromise=request({cache:"reload"});
         responsePromise.catch(()=>{});
       }
     }
   }catch(e){
     controller?.abort();
     if(reader)try{await reader.cancel();}catch(_){}
     if(begin)await begin;
     await Promise.all(queue);
     const reason=task.cancelled?"cancelled":e?.name==="TypeError"?(source==="blob-url"&&stage==="headers"?"blob unavailable":source==="blob-direct"?"blob read failure":"network "+stage):String(e?.message||"network").slice(0,60);
     post({kind:"abort",id,reason,...metrics()});
   }finally{liveTransfers.delete(id);try{reader?.releaseLock();}catch(_){}}
 }
 function handle(a){if(!a||!a.href)return false;const url=a.href;
   if(url.startsWith("blob:")||url.startsWith("data:")||(a.hasAttribute("download")&&new URL(url,location.href).origin===location.origin)){
      transfer(url,a.download||"download.bin");return true;
   }return false;
 }
 document.addEventListener("click",e=>{const a=e.target?.closest?.("a");if(e.isTrusted&&handle(a)){e.preventDefault();}},true);
 const old=HTMLAnchorElement.prototype.click;
 HTMLAnchorElement.prototype.click=function(){if(navigator.userActivation?.isActive&&handle(this))return;return old.call(this);};
 window.__floatingDownload=(url,name)=>transfer(url,name);
})();
