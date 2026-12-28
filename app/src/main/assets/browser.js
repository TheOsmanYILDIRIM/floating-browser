(()=> {
 if(window!==window.top||!location.href.startsWith("https://")||window.__floatingBrowserInstalled)return;window.__floatingBrowserInstalled=true;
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
   const visible=e=>!!e&&e.getClientRects().length>0;
   const route=u=>u.replace(/^https?:\/\/[^/]+/,"").split(/[?#]/)[0].replace(/\/$/,"")||"/";
   const all=sel=>Array.from(document.querySelectorAll(sel)).filter(visible);
   // Multiple generations of the public conversation DOM coexist.
   const role=e=>e?.getAttribute?.("data-message-author-role")||e?.getAttribute?.("data-message-role")||
     e?.getAttribute?.("data-turn")||({"assistant-message":"assistant","user-message":"user"})[e?.getAttribute?.("data-testid")]||
     e?.getAttribute?.("data-conversation-role")||
     e?.querySelector?.('h4[data-conversation-role]')?.getAttribute?.("data-conversation-role")||
     /:(assistant|user)$/.exec(e?.getAttribute?.("data-chatgpt-search-unit-key")||"")?.[1];
   function latestMessage(wanted=null){
     // Mixed DOM variants may occur in the same conversation. Select the
     // latest matching turn in document order, not the first selector family.
     let latest=null;
     for(const selector of ['[data-message-author-role]','[data-message-role]','[data-testid="assistant-message"],[data-testid="user-message"]','article[data-turn],section[data-turn]','[data-chatgpt-search-unit-key]','[data-testid^="conversation-turn-"]']){
       const messages=all(selector).filter(e=>wanted?role(e)===wanted:["assistant","user"].includes(role(e)));
       const candidate=messages[messages.length-1];
       if(candidate&&(!latest||(latest.compareDocumentPosition?.(candidate)&4)))latest=candidate;
     }
     return latest;
   }
   function messageBody(e){
     return e?.querySelector?.('[data-markdown-text-style],.markdown,[data-bubble-text]')||e;
   }
   let completedSignature="",revision=0,quick=null,agentKey="",agentScope="",agentBaselineUser="",agentCandidate="",agentCandidateSince=0;
   // Do not depend on one ChatGPT DOM generation. A stable message/turn ID
   // is preferred; a deterministic content identity is a conservative
   // fallback (identical ID-less turns cannot launch twice).
   function grantIdentity(user){
     if(!user)return "";
     const turn=user.closest?.('[data-message-id],[data-turn-id],article[data-turn],section[data-turn]');
     const inner=user.querySelector?.('[data-message-id]');
     const id=user.getAttribute?.("data-message-id")||inner?.getAttribute?.("data-message-id")||
       turn?.getAttribute?.("data-message-id")||user.getAttribute?.("data-turn-id")||turn?.getAttribute?.("data-turn-id")||user.id||turn?.id;
     if(id)return String(id).slice(0,128);
     const value=userText(user);if(!value)return "";
     let hash=2166136261;for(let i=0;i<value.length;i++)hash=Math.imul(hash^value.charCodeAt(i),16777619);
     return "content:"+value.length+":"+(hash>>>0).toString(16);
   }
   function agentEvidence(key){
     if(!/^[a-f0-9]{32}$/.test(key))return {grant:false,kind:"disabled",id:""};
     const user=latestUser();if(!user)return {grant:false,kind:"no-user",id:""};
     const assistant=latestMessage();
     // An older assistant answer cannot authorize a newly inserted user turn.
     if(!assistant||role(assistant)!=="assistant"||
        (user.compareDocumentPosition&&!(user.compareDocumentPosition(assistant)&4)))
       return {grant:false,kind:"no-paired-reply",id:""};
     const id=grantIdentity(user);
     const marker="[FB_CAP:"+key+"]";
     const wake="[FB_WAKE:"+key+":";
     const body=messageBody(user);
     const texts=[body?.innerText,body?.textContent,user.innerText,user.textContent].filter(v=>typeof v==="string");
     const grant=texts.some(v=>v.split(/\s+/).includes(marker));
     const continuation=texts.some(v=>v.trimStart().startsWith(wake));
     const wakeStep=texts.map(v=>v.trimStart().startsWith(wake)?/^([0-9]{1,3})\]/.exec(v.trimStart().slice(wake.length))?.[1]:null).find(v=>v!=null);
     const teamHeader=grant?texts.map(v=>v.trimStart().match(/^\[FB_TEAM_EVENT\] Delivery: [a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}(?=\s|$)/)?.[0]).find(Boolean)||"":"";
     return {grant:grant&&!!id,continuation:continuation&&!!id,kind:!id?"no-id":grant?"matched":continuation?"wake":"no-grant",id,teamHeader,wakeStep:wakeStep==null?-1:Number(wakeStep)};
   }
   function responseEvidence(){
     const e=latestMessage();
     if(!e||role(e)!=="assistant")return {signature:"",terminal:false};
     const txt=replyText(e);
     const signature=txt.length?String(e.getAttribute?.("data-message-id")||e.id||"")+":"+txt.length+":"+txt.slice(-64):"";
     const turn=e.closest?.('[data-testid^="conversation-turn-"]')||e.closest?.('article,[data-turn-id],[data-chatgpt-search-unit-key]')||e.parentElement||e;
     const terminal=!!turn.querySelector?.('[data-testid="copy-turn-action-button"],[data-testid="good-response-turn-action-button"],[data-testid="bad-response-turn-action-button"],[data-testid="regenerate-turn-action-button"],button[aria-label="Copy response"],button[aria-label="Yanıtı kopyala"],button[aria-label="Copy"],button[aria-label="Kopyala"]');
     return {signature,terminal};
   }
   function observed(){
     const labels=e=>[e.getAttribute?.("aria-label"),e.getAttribute?.("title"),e.getAttribute?.("data-testid"),e.innerText].filter(Boolean).join(" ");
     const stop=all('[data-testid="stop-button"],[data-testid="stop-generating-button"],button[aria-label="Stop generating"],button[aria-label="Stop streaming"],button[aria-label="Stop responding"],button[aria-label="Üretimi durdur"],button[aria-label="Yanıtı durdur"]').length>0;
     const composerButtons=all('#composer-submit-button,form[data-chatgpt-composer] button,[data-testid="composer-submit-button"],button[aria-label*="Stop" i],button[aria-label*="durdur" i]');
     const busy=stop||composerButtons.some(e=>/stop[- ](?:button|generating|streaming|responding|response)|(?:^|\s)stop(?:$|\s)|(?:yanıtı|üretimi|oluşturmayı|yanıt vermeyi) durdur|^durdur$/i.test(labels(e)))||
       all('[data-stream-active="true"],[data-is-streaming="true"],[data-message-author-role="assistant"][aria-busy="true"],[data-chatgpt-search-unit-key$=":assistant"][aria-busy="true"]').length>0;
     const alert=all('[role="alert"]').some(e=>/network error|something went wrong|error generating|bağlantı hatası|bir hata oluştu/i.test(e.innerText||""));
     const action=all('[role="dialog"] button').some(e=>/^(allow|approve|confirm|izin ver|onayla)$/i.test((e.innerText||"").trim()));
     const composer=all('#prompt-textarea,[data-testid="send-button"],[contenteditable="true"][role="textbox"],#composer-submit-button,form[data-chatgpt-composer] [contenteditable="true"],[contenteditable="true"].ProseMirror,button[aria-label="Send message"],button[aria-label="Send prompt"],#composer-background,[data-testid="voice-mode-button"],[data-testid="composer"],textarea[name="prompt"],button[aria-label="Send"],button[aria-label="Gönder"],button[aria-label="Mesaj gönder"]').length>0;
     return {state:alert?"ERROR":action?"ACTION":busy?"BUSY":composer?"IDLE":"UNKNOWN",...responseEvidence()};
   }
   function publish(state){if(last!==state){last=state;window.__floatingChatTools?.onPhase(state);post({kind:"phase",value:state,url:location.href});}}
   function cancelReady(){if(readyTimer)clearTimeout(readyTimer);readyTimer=0;readySignature="";}
   let agentScanStatus="waiting",naturalBaseline=null,naturalSignature="",naturalCandidate="",naturalSince=0,naturalCompletedUser="";
   function scan(){
     if(url!==location.href){
       const changed=route(url)!==route(location.href);
       const destination=manualDestination(url,location.href);
       const sameTurn=busySeen&&destination;
       // Preserve a fresh capability through the verified first send's project-home redirect.
       if(changed&&destination&&agentScope===location.hostname+route(url)&&quick?.manual&&
          quick.url===url&&["WAIT","SENT"].includes(quick.state)&&
          quick.text.split(/\s+/).includes("[FB_CAP:"+agentKey+"]")){
         agentScope=hookScope();
       }
       url=location.href;
       if(changed&&!sameTurn){busySeen=false;responseSeen=false;baseline="";completedSignature="";last="";agentCandidate="";naturalBaseline=null;naturalSignature="";naturalCandidate="";naturalCompletedUser="";cancelReady();}
     }
     const o=observed(),state=o.state;
     const naturalUser=grantIdentity(latestUser());
     if(naturalBaseline===null){naturalBaseline=naturalUser;naturalSignature=o.signature;}
     if(agentKey)agentScanStatus=state.toLowerCase()+":"+(!o.signature?"no-assistant":o.terminal?"terminal":"no-terminal");
     // Remember a real busy transition even if native polling misses the stop button.
     // A cleared composer and a new busy state after our one click are the same
     // acceptance evidence used by quick replies; no automatic retry.
     if(quick?.manual&&quick.state==="WAIT"&&manualDestination(quick.url,location.href)&&state==="BUSY"){
       const editor=composer();
       if(editor&&!draft(editor))quick.accepted=true;
     }
     if(state==="BUSY"){
       agentCandidate="";
       if(!busySeen){busySeen=true;responseSeen=false;completedSignature="";}
       if(o.signature&&o.signature!==baseline)responseSeen=true;
       cancelReady();publish("BUSY");return;
     }
     if(state==="ERROR"){naturalBaseline=naturalUser;naturalCompletedUser="";naturalCandidate="";agentCandidate="";agentBaselineUser=grantIdentity(latestUser());busySeen=false;responseSeen=false;cancelReady();publish("ERROR");return;}
     if(state==="ACTION"){naturalBaseline=naturalUser;naturalCompletedUser="";naturalCandidate="";agentCandidate="";agentBaselineUser=grantIdentity(latestUser());cancelReady();publish("ACTION");return;}
     if(busySeen&&o.signature&&o.signature!==baseline)responseSeen=true;
     const fallback=state==="UNKNOWN"&&responseSeen&&!!o.signature;
     if(busySeen&&(state==="IDLE"||fallback)){
       // Display-only observation of the existing stability window.
       if(agentKey&&agentScope===hookScope()&&responseSeen&&o.signature)agentScanStatus+=":settling";
       const fingerprint=state+":"+o.signature+":"+o.terminal;
       if(readyTimer&&readySignature!==fingerprint)cancelReady();
       if(!readyTimer){
         readySignature=fingerprint;
         readyTimer=setTimeout(()=>{
           readyTimer=0;readySignature="";
           const next=observed();
           const valid=next.state==="IDLE"||(next.state==="UNKNOWN"&&responseSeen&&!!next.signature);
           if(route(url)===route(location.href)&&busySeen&&valid&&next.signature===o.signature&&next.state===state){
             completedSignature=responseSeen&&next.signature!==baseline?next.signature:"";
             if(completedSignature){revision++;naturalCompletedUser=naturalUser&&naturalUser!==naturalBaseline?naturalUser:"";naturalBaseline=naturalUser;naturalSignature=completedSignature;}
             busySeen=false;responseSeen=false;baseline=next.signature;publish("READY");
           }else scan();
         },state==="IDLE"||o.terminal?1800:4500);
       }
       return;
     }
     cancelReady();
     // Read-only recovery for a newly observed user turn, independent of the retired command hook.
     const pairedUser=latestUser(),pairedAssistant=latestMessage();
     const paired=pairedUser&&pairedAssistant&&role(pairedAssistant)==="assistant"&&!!(pairedUser.compareDocumentPosition?.(pairedAssistant)&4);
     const naturalLast=replyText(pairedAssistant).trimEnd().split(/\r?\n/).at(-1)||"";
     const naturalReply=/^(?:[1-9][0-9]{0,3}) saniye sonra (?:tekrar kontrol edelim|bana tekrar yaz|tekrar yaz)\.$/.test(naturalLast)||/^(?:Görevimi tamamladım, sonuçları kaydettim\.|Görevimi tamamlayamadım, hatayı kaydettim\.|Devam etmek için kullanıcı onayı gerekiyor\.|Görevler hazır\. [1-3] ajanı başlat\.)$/.test(naturalLast);
     if(!agentKey&&!busySeen&&(state==="IDLE"||state==="UNKNOWN")&&paired&&naturalReply&&naturalUser&&naturalUser!==naturalBaseline&&o.signature&&o.signature!==naturalSignature&&o.terminal){
       const candidate=naturalUser+":"+o.signature;
       if(naturalCandidate!==candidate){naturalCandidate=candidate;naturalSince=Date.now();}
       else if(Date.now()-naturalSince>=1800){completedSignature=o.signature;baseline=o.signature;naturalSignature=o.signature;naturalCompletedUser=naturalUser;naturalBaseline=naturalUser;revision++;naturalCandidate="";publish("READY");return;}
       return;
     }
     naturalCandidate="";
     // A very short reply can finish between polling/mutation callbacks.
     // Recover ONLY a capability-bearing user turn, with terminal controls,
     // a stable assistant signature and no busy/action/error state.
     if(!busySeen&&(state==="IDLE"||state==="UNKNOWN")&&o.signature&&o.signature!==completedSignature&&agentKey&&agentScope===hookScope()){
       const ev=agentEvidence(agentKey);
       agentScanStatus+=":"+ev.kind;
       // Some layouts omit response action buttons. In an idle composer,
       // an exact final protocol line plus a fresh grant and 4.5s stable
       // response is sufficient; arbitrary prose is not.
       const text=replyText(latestMessage()),finalLine=text.trimEnd().split(/\r?\n/).at(-1)||"";
       const start=finalLine.match(/^\[FB_START:([a-f0-9]{32}):WAKE:([0-9]{1,4})\]$/);
       const step=finalLine.match(/^\[FB_AGENT:([a-f0-9]{32}):[0-9]{1,3}:(?:WAKE:([0-9]{1,4})|DONE|STOP|NEED_USER)\]$/);
       const matched=start||step;
       const team=finalLine.match(/^\[FB_TEAM:([a-f0-9]{32}):(PLAN|READY|WAKE|SIGNAL|WAIT|DONE|STOP|BLOCKED|INSPECT|RECOVER|HANDOFF|CLOSE|REASON|DELETE|RENAME):(\{.{0,3400}\})\]$/);
       const command=(finalLine==="İsteklerim bu kadar."&&text.trimEnd().split(/\r?\n/).filter(x=>x==="Senden şunları istiyorum:").length===1)||finalLine==="Hazırım, görevimi bekliyorum."||!!matched&&matched[1]===agentKey&&(!matched[2]||Number(matched[2])>=10&&Number(matched[2])<=3600)||!!team&&team[1]===agentKey||/^FB (?:HELP|READY|OPEN|LIST|INSPECT|SEND|WAIT|DONE|STOP|BLOCKED|SIGNAL|CLOSE|DELETE|RENAME|REASON|RECOVER|HANDOFF|LOOP)(?: .{1,3400})?$/.test(finalLine);
       // Missing status is diagnostic only; native also checks the exact delivery nonce.
       const delivered=!!ev.grant&&!!ev.teamHeader&&/^\/g\/[A-Za-z0-9_-]+\/c\/(?!new(?:\/|$))[A-Za-z0-9_-]+$/.test(route(location.href));
       if((ev.grant||ev.continuation)&&ev.id!==agentBaselineUser&&(o.terminal||state==="IDLE"&&(command||delivered))){
         const candidate=ev.id+":"+o.signature+":"+finalLine;
         agentScanStatus+=":settling";
         if(agentCandidate!==candidate){agentCandidate=candidate;agentCandidateSince=Date.now();}
         else if(Date.now()-agentCandidateSince>=(o.terminal?1800:command?4500:8000)){
           completedSignature=o.signature;baseline=o.signature;revision++;agentCandidate="";agentScanStatus="ready";publish("READY");return;
         }
         return;
       }
     }
     agentCandidate="";
     if(last==="READY"&&(state==="IDLE"||state==="UNKNOWN"))return;
     if(!busySeen&&state==="IDLE")baseline=o.signature;
     publish(state);
   }
   window.__floatingPhase=()=>{scan();return last||"UNKNOWN";};
   let identityCandidate="",identitySince=0;
   function identityEvidence(ticket){
     const reset=()=>{identityCandidate="";identitySince=0;return null;};
     if(!ticket||typeof ticket.source!=="string"||typeof ticket.message!=="string"||
        !/^[a-f0-9]{32}$/.test(ticket.key||"")||ticket.key!==agentKey||
        !(manualDestination(ticket.source,location.href)||sameProjectChat(ticket.source,location.href))||
        !/^\/g\/[A-Za-z0-9_-]+\/c\/(?!new(?:\/|$))[A-Za-z0-9_-]+$/.test(route(location.href)))return reset();
     const state=observed();
     if(!["IDLE","UNKNOWN"].includes(state.state)||agentFault())return reset();
     const user=latestUser(),reply=latestMessage(),grant=agentEvidence(ticket.key);
     if(!grant.grant||!grant.id||!user||!reply)return reset();
     // The short native-generated identity has a unique attempt and key.
     // Full text is preferred; a collapsed bubble may omit its trailing prose.
     const canonical=x=>String(x??"").replace(/\s+/g," ").trim();
     const body=messageBody(user);
     const expected=ticket.message.split(/\r?\n/);
     const unique=expected.length>=3&&/^\[FB_TEAM_EVENT\] Identity check: .{1,80}$/.test(expected[0])&&
       /^Attempt: [a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/.test(expected[1])&&expected[2]==="[FB_CAP:"+ticket.key+"]";
     const prefix=canonical(expected.slice(0,3).join(" "));
     if(![body?.innerText,body?.textContent,user.innerText,user.textContent].some(v=>{
       if(typeof v!=="string")return false;
       const actual=canonical(v);
       return actual===canonical(ticket.message)||unique&&(actual===prefix||actual.startsWith(prefix+" "));
     }))return reset();
     const lines=replyText(reply).trim().split(/\r?\n/);
     const text=lines.pop()?.trim()||"";
     if(!["Hazırım, görevimi bekliyorum.","FB READY","[FB_TEAM:"+ticket.key+":READY:{}]"].includes(text)||!state.signature||
        lines.some(line=>/^\s*(?:FB\s|\[FB_(?:TEAM|AGENT|START|WAKE|CAP):|\x60{3})/.test(line)))return reset();
     const candidate=location.href+"|"+grant.id+"|"+state.signature+"|"+ticket.message;
     if(identityCandidate!==candidate){identityCandidate=candidate;identitySince=Date.now();return null;}
     if(Date.now()-identitySince<(state.terminal?1800:4500))return null;
     return {id:grant.id,text};
   }
   function deliveryUser(header){
     if(!/^\[FB_TEAM_EVENT\] Delivery: [a-f0-9-]{36}$/.test(header||""))return "";
     const user=latestUser(),body=messageBody(user);
     if(!user)return "";
     const exactFirstLine=v=>typeof v==="string"&&v.trimStart().split(/\r?\n/,1)[0].trim()===header;
     return [body?.innerText,body?.textContent,user.innerText,user.textContent].some(exactFirstLine)?grantIdentity(user):"";
   }
   function deliveryEvidence(ticket){
     if(!ticket||ticket.key!==agentKey||!agentKey||agentScope!==hookScope()||
        !(ticket.help===true?ticket.source===location.href&&manualRoute(location.href):sameProjectChat(ticket.source,location.href)))return "";
     if(["ERROR","ACTION"].includes(observed().state)||agentFault())return "";
     return deliveryUser(ticket.header);
   }
   window.__floatingSnapshot=(mini=false,limited=false,identity=null,delivery=null)=>{
     scan();
     let title=document.title||"ChatGPT";
     if(/^ChatGPT$/i.test(title.trim())){
       const active=Array.from(document.querySelectorAll('nav a[href],a[aria-current="page"][href]')).find(a=>route(a.href||"")===route(location.href));
       const label=(active?.innerText||"").trim();
       if(label)title=label;
     }
     try{window.__floatingChatTools?.cacheTick(mini,last||"UNKNOWN",limited);}catch(_){}
     return {phase:last||"UNKNOWN",title:title.slice(0,100),url:location.href,revision,agentScanStatus:agentKey?agentScanStatus:"not-configured",online:typeof navigator==="undefined"||navigator.onLine!==false,progress:agentKey?responseEvidence().signature:"",fault:agentKey?agentFault():"",draftClear:agentKey?agentDraftClear():false,teamReady:!!agentKey&&agentScope===hookScope()&&!!composer()&&!composerHasAttachment(composer())&&observed().state==="IDLE"&&!busySeen&&!agentFault(),identity:identityEvidence(identity),delivery:deliveryEvidence(delivery)};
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
   function replyText(e){
     const body=messageBody(e);
     // Use the complete assistant turn when the selected markdown block
     // omits the final paragraph. Keep action-button text out of the reply.
     const blocks=Array.from(e?.querySelectorAll?.('[data-markdown-text-style],.markdown,[data-bubble-text]')||[]);
     const outer=blocks.filter(b=>!blocks.some(parent=>parent!==b&&parent.contains?.(b)));
     const value=outer.length>1?outer.map(b=>b.innerText||b.textContent||"").join("\n"):(body?.innerText||body?.textContent||"");
     return value.trim();
   }
   window.__floatingReadReply=(agentKey="")=>{
     scan();
     const e=latestMessage(),ev=responseEvidence();
     if(last!=="READY"||!completedSignature||ev.signature!==completedSignature||role(e)!=="assistant")return null;
     const text=replyText(e);
     if(!text)return null;
     const user=latestUser(),grant=agentEvidence(agentKey);
     const userMessageId=String(grantIdentity(user)||grant.id||"").slice(0,128);
     const freshLoopTurn=!!userMessageId&&userMessageId===naturalCompletedUser;
     const lastUserLine=userText(user).split(/\r?\n/).at(-1)?.trim()||"";
     const loopPermission=!freshLoopTurn?"":/^(?:Loop kullanabilirsin\.|Gerektikçe Loop kullan\.|Loop testi yapalım\.)$/i.test(lastUserLine)?"allow":/^(?:[1-9][0-9]{0,3}) saniye sonra (?:bana tekrar yaz|tekrar yaz|tekrar kontrol edelim)[.!]?$/i.test(lastUserLine)?"once":"";
     return {url:location.href,revision,text:text.slice(0,32000),truncated:text.length>32000,attachments:mediaAttachments(e).map(a=>a.name),userMessageId,freshLoopTurn,loopPermission,agentGrant:grant.grant,agentFreshUserGrant:grant.grant&&!grant.continuation&&!grant.teamHeader,agentGrantStatus:grant.kind,wakeStep:grant.wakeStep??-1,teamHeader:grant.teamHeader||"",teamReplyTail:text.slice(-1200)};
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
   function agentDraftClear(){
     const e=composer();
     if(!e)return agentFault()==="CONTEXT_LIMIT";
     const area=e.closest?.('form')||e.closest?.('[data-testid="composer"]')||document;
     return !draft(e)&&!area.querySelector?.('[data-testid="attachment-preview"],[data-testid="file-preview"],[data-testid="upload-preview"],[data-testid="file-attachment"],[data-testid="remove-attachment"],input[type="file"][value]:not([value=""])');
   }
   window.__floatingAgentDraftClear=agentDraftClear;
   let reasonAction=null;
   const effortLabels={
     instant:["instant","anında","hızlı"],
     medium:["medium","orta"],
     high:["high","yüksek"],
     extra_high:["extra high","çok yüksek","ekstra yüksek"]
   };
   const effortLabel=(node,level)=>{
     const labels=effortLabels[level]||[];
     return [node.getAttribute?.("aria-label"),node.innerText,node.textContent].filter(x=>typeof x==="string").some(x=>{
       const s=x.trim().split(/\r?\n/)[0].toLocaleLowerCase("en-US").replace(/^gpt[- ]6\.2\s*[-·:]?\s*/,"").replace(/^(thinking effort|reasoning effort|akıl yürütme düzeyi|düşünme düzeyi)\s*[:·-]\s*/,"");
       return labels.includes(s);
     });
   };
   const effortTrigger='button[data-testid="reasoning-effort-selector"],button[data-testid="thinking-effort-selector"],button[data-testid="reasoning-effort-button"],button[data-testid="thinking-effort-button"],button[aria-label="Thinking effort"],button[aria-label="Reasoning effort"],button[aria-label="Akıl yürütme düzeyi"],button[aria-label="Düşünme düzeyi"]';
   const effortPopup='button[aria-haspopup="menu"],button[aria-haspopup="listbox"],button[aria-expanded][aria-controls],[role="button"][aria-haspopup="menu"],[role="button"][aria-haspopup="listbox"]';
   const effortEnabled=e=>visible(e)&&!e.disabled&&e.getAttribute?.("aria-disabled")!=="true";
   function effortTriggers(){
     // Prefer the dedicated control. A global model picker and a composer
     // effort picker can coexist; never treat those as two equivalent controls.
     const dedicated=all(effortTrigger).filter(effortEnabled);
     if(dedicated.length)return dedicated;
     const editor=composer();
     const area=editor?.closest?.('form')||editor?.closest?.('[data-testid="composer"]');
     const scoped=Array.from(area?.querySelectorAll?.(effortPopup)||[]).filter(e=>effortEnabled(e)&&
       (Object.keys(effortLabels).some(level=>effortLabel(e,level))||
       [e.getAttribute?.("aria-label"),e.innerText].some(v=>/^(akıl yürütme düzeyi|reasoning effort|thinking effort)$/i.test((v||"").trim()))));
     if(scoped.length)return [...new Set(scoped)];
     return all('button[data-testid="model-switcher-dropdown-button"]').filter(effortEnabled);
   }
   function menuGesture(trigger){
     if(typeof PointerEvent!=="function"||typeof trigger.dispatchEvent!=="function")return false;
     trigger.dispatchEvent(new PointerEvent("pointerdown",{bubbles:true,cancelable:true,pointerType:"mouse",button:0,buttons:1,isPrimary:true}));
     return true;
   }
   // The mobile effort popup contains one slider, not a list of choices.
   // Move one accessible step at a time; never infer a level from coordinates.
   const sliderNodes=menu=>Array.from(menu.querySelectorAll('[role="slider"],input[type="range"]')).filter(e=>effortEnabled(e)&&(e.getAttribute?.("role")==="slider"||e.tagName==="INPUT"&&e.type==="range"));
   function sliderLevel(menu,slider){
     const options=Array.from(menu.querySelectorAll('[role="menuitemradio"],[role="option"],[role="menuitem"]')).filter(visible);
     const value=slider.getAttribute?.("aria-valuetext")||"";
     const levels=Object.keys(effortLabels).filter(k=>effortLabel({innerText:value},k)||options.some(e=>effortLabel(e,k)));
     return levels.length===1?levels[0]:"";
   }
   function sliderKey(node,key){
     if(typeof KeyboardEvent!=="function"||typeof node.dispatchEvent!=="function")return false;
     node.focus?.({preventScroll:true});
     node.dispatchEvent(new KeyboardEvent("keydown",{key,code:key,bubbles:true,cancelable:true}));
     node.dispatchEvent(new KeyboardEvent("keyup",{key,code:key,bubbles:true}));
     return true;
   }
   function moveSlider(node,direction){
     if(node.tagName==="INPUT"&&node.type==="range"){
       const now=Number(node.value),min=Number(node.min||0),max=Number(node.max||100),step=Number(node.step||1);
       const next=Math.max(min,Math.min(max,now+Math.sign(direction)*step));
       const setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,"value")?.set;
       if(![now,min,max,step,next].every(Number.isFinite)||step<=0||next===now||!setter)return false;
       setter.call(node,String(next));node.dispatchEvent(new Event("input",{bubbles:true}));node.dispatchEvent(new Event("change",{bubbles:true}));return true;
     }
     return sliderKey(node,direction<0?"ArrowLeft":"ArrowRight");
   }
   window.__floatingAgentReasoning=(expectedUrl,level,attempt)=>{
     if(location.href!==expectedUrl||!/^\/g\/[A-Za-z0-9_-]+\/c\/(?!new(?:\/|$))[A-Za-z0-9_-]+$/.test(route(location.href))||
        typeof attempt!=="string"||!attempt||!Object.hasOwn(effortLabels,level)||!["IDLE","UNKNOWN"].includes(observed().state)||agentFault()||!composer()||!agentDraftClear())return "UNSAFE";
     if(!reasonAction||reasonAction.url!==expectedUrl||reasonAction.level!==level||reasonAction.attempt!==attempt)reasonAction={url:expectedUrl,level,attempt,opened:false,clicked:false,verified:false};
     const a=reasonAction;
     const triggers=effortTriggers(),menus=all('[role="menu"],[role="listbox"]');
     if(triggers.length>1)return "AMBIGUOUS_EFFORT_CONTROL";
     // The label becomes "Reasoning effort" when expanded. Retain only the
     // exact opener of this attempt, and never adopt a pre-existing popup.
     const trigger=triggers[0]||(menus.length&&a.opened&&a.trigger?.isConnected!==false&&visible(a.trigger)?a.trigger:null);
     if(!trigger)return "NO_EFFORT_CONTROL";
     if(!a.opened)a.trigger=trigger;
     if(!menus.length){
       if((a.verified&&!a.slider)||effortLabel(trigger,level)){reasonAction=null;return "VERIFIED";}
       if(a.slider&&a.verified)return "SETTLING";
       if(a.opened&&!a.clicked||a.clicked&&a.openedAfterClick){
         if(trigger.getAttribute?.("aria-expanded")!=="true"&&!a.alternate&&menuGesture(trigger)){a.alternate=true;return "OPENED";}
         return "SETTLING";
       }
       if(a.clicked){a.openedAfterClick=true;a.alternate=false;}
       a.opened=true;trigger.click();return "OPENED";
     }
     // Refuse other menus, nested/ambiguous options, disabled choices, or an unowned popup.
     if(!a.opened||trigger.getAttribute?.("aria-expanded")!=="true"||
        a.trigger!==trigger&&(!a.trigger?.getAttribute?.("aria-controls")||a.trigger.getAttribute("aria-controls")!==trigger.getAttribute?.("aria-controls")))return "UNSAFE";
     const controlled=trigger.getAttribute?.("aria-controls");
     const owned=controlled?menus.filter(m=>m.id===controlled||m.closest?.("#"+CSS.escape(controlled))):menus;
     if(owned.length!==1)return "AMBIGUOUS_EFFORT_MENU";
     const menu=owned[0];
     const sliders=sliderNodes(menu);
     if(sliders.length){
       if(sliders.length!==1)return "AMBIGUOUS_EFFORT_SLIDER";
       a.slider=true;
       const slider=sliders[0],current=sliderLevel(menu,slider);
       if(!current)return "EFFORT_SLIDER_VALUE_UNVERIFIED";
       if(current===level){
         a.verified=true;
         if(!a.sliderClosing){a.sliderClosing=true;if(!sliderKey(slider,"Escape"))trigger.click();return "CLOSING";}
         if(!a.sliderCloseFallback){a.sliderCloseFallback=true;trigger.click();return "CLOSING";}
         return "SETTLING";
       }
       // Instant is a separate mode; do not equate it with the slider's low setting.
       const order=["medium","high","extra_high"];
       if(!order.includes(current)||!order.includes(level))return "EFFORT_OPTION_UNAVAILABLE";
       if(a.sliderFrom===current)return "SETTLING";
       if(a.sliderMoves>=3)return "NOT_VERIFIED";
       const direction=order.indexOf(level)-order.indexOf(current);
       a.sliderFrom=current;a.sliderMoves=(a.sliderMoves||0)+1;
       if(!moveSlider(slider,direction))return "EFFORT_SLIDER_UNAVAILABLE";
       return "SELECTED";
     }
     const options=Array.from(menu.querySelectorAll('[role="menuitemradio"],[role="option"],[role="menuitem"]')).filter(e=>visible(e)&&effortLabel(e,level)&&!e.disabled&&e.getAttribute?.("aria-disabled")!=="true");
     if(options.length!==1){trigger.click();reasonAction=null;return options.length?"AMBIGUOUS_EFFORT_OPTION":"EFFORT_OPTION_UNAVAILABLE";}
     const option=options[0];
     const selected=option.getAttribute?.("aria-checked")==="true"||option.getAttribute?.("aria-selected")==="true"||option.getAttribute?.("data-state")==="checked";
     if(selected){a.verified=true;trigger.click();return "CLOSING";}
     if(a.clicked){trigger.click();reasonAction=null;return "NOT_VERIFIED";}
     a.clicked=true;option.click();return "SELECTED";
   };
   // History operations use the provider's visible menu only. No private API,
   // no generic delete buttons, no retry after a destructive click.
   let historyAction=null;
   const historyText=e=>(e?.innerText||e?.textContent||"").trim();
   const historyLabel=(e,labels)=>[e?.getAttribute?.("aria-label"),historyText(e),...Array.from(e?.querySelectorAll?.('span')||[]).filter(x=>visible(x)&&!x.children?.length).map(historyText)].some(v=>typeof v==="string"&&labels.includes(v.trim().toLocaleLowerCase("en-US").replace(/i\u0307/g,"i")));
   const headerRegion='#page-header,#conversation-header,header,[role="banner"]';
   function conversationHeader(){
     const controls=all('button[data-testid="conversation-title-button"],button[data-testid="conversation-title"],[role="button"][data-testid="conversation-title"],#page-header button[aria-haspopup="menu"],#conversation-header button[aria-haspopup="menu"],header button[aria-haspopup="menu"],[role="banner"] button[aria-haspopup="menu"],#page-header [role="button"][aria-haspopup="menu"]').filter(e=>{
       if(!effortEnabled(e)||!e.closest?.(headerRegion))return false;
       const title=historyText(e);
       return title&&title.length<=300&&!/[\r\n]/.test(title)&&!Object.keys(effortLabels).some(k=>effortLabel(e,k))&&
         !/^(chatgpt(?:\s.*)?|share|paylaş|new chat|yeni sohbet|open sidebar|kenar çubuğunu aç|akıl yürütme düzeyi|reasoning effort|thinking effort)$/i.test(title)&&
         !/model-switcher|sidebar|share|profile|project(?:-selector|-menu)/i.test(e.getAttribute?.("data-testid")||"");
     });
     return [...new Set(controls)];
   }
   function ownedHistoryMenu(trigger){
     const menus=all('[role="menu"]'),controlled=trigger.getAttribute?.("aria-controls");
     if(menus.length!==1||trigger.getAttribute?.("aria-expanded")!=="true"||controlled&&menus[0].id!==controlled)return null;
     return menus[0];
   }
   const historyRegion='nav,aside,[role="navigation"],#history,[data-testid="sidebar"],[data-testid="conversation-list"]';
   const historyLinks=()=>all('nav a[href],aside a[href],a[data-testid^="history-item"],[data-testid="history-item"] a[href],[data-testid="conversation-item"] a[href],[role="navigation"] a[href],#history a[href],[data-testid="sidebar"] a[href],[data-testid="conversation-list"] a[href]');
   const sidebarOpeners=()=>all('button[data-testid="open-sidebar-button"],button[aria-label="Open sidebar"],button[aria-label="Kenar çubuğunu aç"],button[aria-label="Kenar menüsünü aç"],button[aria-label="Yan çubuğu aç"]').filter(e=>effortEnabled(e)&&e.getAttribute?.("aria-expanded")!=="true");
   function historyRow(link){
     const region=link.closest?.(historyRegion)||link.closest?.('nav,aside');
     if(!region)return null;
     let row=link.closest?.('li,[data-testid="history-item"],[data-testid="conversation-item"]')||link.parentElement;
     for(let i=0;row&&row!==region&&i<5;i++,row=row.parentElement){
       const links=Array.from(row.querySelectorAll?.('a[href]')||[]).filter(visible);
       if(links.length!==1||links[0]!==link)return null;
       const controls=Array.from(row.querySelectorAll?.('button[aria-haspopup="menu"],button[data-testid="history-item-options"],button[data-testid="conversation-options"],[role="button"][aria-haspopup="menu"]')||[]).filter(effortEnabled);
       if(controls.length===1)return {row,region,trigger:controls[0]};
       if(controls.length>1)return null;
     }
     return null;
   }
   const historyDialogs=()=>[...new Set([...all('[role="dialog"]'),...all('[role="alertdialog"]')])];
   const historyPopupOpen=()=>historyDialogs().length>0||all('[role="dialog"],[role="menu"],[role="listbox"]').length>0;
   const deletedNotices=()=>all('[role="status"],[role="alert"],[data-sonner-toast]').filter(e=>/^(chat deleted|conversation deleted|sohbet silindi|konuşma silindi|sohbetiniz silindi)[.!]?$/i.test(historyText(e)));
   const historyMatches=(expected)=>{
     const path=route(expected),id=path.split("/").pop();
     return [...new Set(historyLinks())].filter(e=>typeof e.href==="string"&&e.href.startsWith(location.origin+"/")&&[path,"/c/"+id].includes(route(e.href)));
   };
   // Only a read-only, token-bound result check may follow an accepted
   // delete. A redirect to new chat is not itself proof of deletion.
   const deleteLanding=(here,project)=>here.startsWith(location.origin+"/")&&
     [route(project),"/","/c/new"].includes(route(here));
   // Independent, read-only probe of the original owned URL after an issued
   // delete. A blank new-chat page or generic load error is NOT evidence.
   // Compare the same project's public history, before and after a delete.
   // Only return a baseline when the exact target is near the top and the
   // coordinator plus at least one stable peer anchor are visible.
   window.__floatingAgentHistoryList=(expected,project,root,baseline="")=>{
     const path=route(expected),prefix=route(project).replace(/\/project$/,"");
     if(!/^\/g\/[A-Za-z0-9_-]+\/project$/.test(route(project))||
        project!==location.origin+route(project)||!location.href.startsWith(location.origin+"/")||
        route(location.href)!==route(project)||!expected.startsWith(location.origin+"/")||!root.startsWith(location.origin+"/")||
        !path.startsWith(prefix+"/c/")||!route(root).startsWith(prefix+"/c/")||path===route(root))return "UNSAFE";
     if(historyPopupOpen()||agentFault()||navigator.onLine===false||document.readyState==="loading")return "WAITING";
     const idOf=p=>{const m=/^\/c\/([A-Za-z0-9_-]+)$/.exec(p.startsWith(prefix+"/c/")?p.slice(prefix.length):p);return m&&m[1]!=="new"?m[1]:"";};
     const id=idOf(path),rootId=idOf(route(root));if(!id||!rootId)return "UNSAFE";
     const rows=[...new Set(all('main a[href],[role="main"] a[href]').filter(e=>typeof e.href==="string"&&e.href.startsWith(location.origin+"/")&&historyText(e)).map(e=>idOf(route(e.href))).filter(Boolean))];
     if(!baseline){
       const index=rows.indexOf(id),top=rows.slice(0,12);
       if(index<0||index>4||!top.includes(rootId)||top.length<3)return "WAITING";
       // Keep the target and up to two adjacent subsequent rows; ensure the
       // coordinator is included. No titles or messages leave the DOM.
       const limit=Math.max(index+3,top.indexOf(rootId)+1,3);
       return "BASELINE:"+JSON.stringify(top.slice(0,limit));
     }
     let before;try{before=JSON.parse(baseline);}catch(_){return "UNSAFE";}
     if(!Array.isArray(before)||before.length<3||before.length>12||new Set(before).size!==before.length||
        before.some(x=>typeof x!=="string"||!/^[A-Za-z0-9_-]+$/.test(x)||x==="new")||
        !before.includes(rootId)||before.indexOf(id)<0||before.indexOf(id)>4)return "UNSAFE";
     if(rows.includes(id)||historyMatches(expected).length)return "PRESENT";
     const controls=before.filter(x=>x!==id);
     // Every original control row must still be present in its original
     // order, at the start of the same list. A partial/empty list cannot pass.
     return controls.length>=2&&controls.every((x,i)=>rows[i]===x)?"HISTORY_REMOVED":"WAITING";
   };
   window.__floatingAgentDeleteProbe=(expected,project)=>{
     const path=route(expected),id=path.split("/").pop();
     if(!/^\/g\/[A-Za-z0-9_-]+\/c\/(?!new(?:\/|$))[A-Za-z0-9_-]+$/.test(path)||
        !expected.startsWith(location.origin+"/")||
        project!==location.origin+path.replace(/\/c\/[^/]+$/,"/project"))return "UNSAFE";
     const here=location.href,same=here.startsWith(location.origin+"/")&&route(here)===path;
     if(!same&&!deleteLanding(here,project))return "UNSAFE";
     if(historyMatches(expected).length||same&&latestMessage())return "PRESENT";
     const errors=all('[role="alert"],[role="status"],[data-sonner-toast],[data-testid="conversation-error"],main h1,main h2');
     const missing=/^(?:conversation (?:not found|was deleted|has been deleted|does not exist)|chat (?:not found|was deleted|has been deleted|does not exist)|sohbet (?:bulunamadı|silinmiş|silindi|mevcut değil)|konuşma (?:bulunamadı|silinmiş|silindi|mevcut değil))[.!]?$/i;
     for(const e of errors){
       const value=historyText(e);
       if(same&&missing.test(value))return "MISSING";
       if(value.includes(id)&&missing.test(value.replace(id,"").replace(/\s+[:—-]?\s*$/,"").trim()))return "MISSING";
     }
     return "WAITING";
   };
   window.__floatingAgentDeleteResult=(expected,project,token)=>{
     const h=historyAction;
     if(!h||h.token!==token||h.op!=="DELETE"||h.expected!==expected||h.stage!=="committed"||
        project!==location.origin+route(expected).replace(/\/c\/[^/]+$/,"/project"))return "WAITING";
     const here=location.href;
     if(here!==expected&&!deleteLanding(here,project))return "UNSAFE";
     if(deletedNotices().some(e=>!h.priorNotices.includes(e)))h.deleteNoticeSeen=true;
     if(deleteLanding(here,project)&&historyMatches(expected).length===0&&h.deleteNoticeSeen){
       h.deleteObserver?.disconnect?.();historyAction=null;return "DELETED";
     }
     return "WAITING";
   };
   // Observe the restored conversation, not the browser loading percentage.
   // This is read-only and never clicks a menu or changes the editor.
   window.__floatingAgentHistoryReady=expected=>{
     if(location.href!==expected)return "UNSAFE_HISTORY_ROUTE";
     if(agentFault())return "UNSAFE_HISTORY_FAULT";
     if(!["IDLE","UNKNOWN"].includes(observed().state))return "WAITING_HISTORY_PHASE";
     if(!latestMessage("assistant")&&!latestMessage("user"))return "WAITING_HISTORY_MESSAGES";
     if(!composer())return "WAITING_HISTORY_COMPOSER";
     if(!agentDraftClear())return "UNSAFE_HISTORY_DRAFT";
     return "READY";
   };
   window.__floatingAgentHistory=(expected,project,op,title,token)=>{
     if(!["DELETE","RENAME"].includes(op)||typeof token!=="string"||!token||
        !/^\/g\/[A-Za-z0-9_-]+\/c\/(?!new(?:\/|$))[A-Za-z0-9_-]+$/.test(route(expected))||
        !expected.startsWith(location.origin+"/")||project!==location.origin+route(expected).replace(/\/c\/[^/]+$/,"/project")||
        op==="RENAME"&&(typeof title!=="string"||!title.trim()||title.length>80))return "UNSAFE_HISTORY_ARGUMENTS";
     const here=location.href,matched=historyMatches(expected);
     let h=historyAction;
     if(h&&h.token===token&&h.stage==="committed"){
       if(op==="RENAME"&&here===expected){
         const headers=h.header?conversationHeader():[];
         if(h.header?headers.length===1&&historyText(headers[0])===title:matched.length===1&&historyText(matched[0])===title){historyAction=null;return "RENAMED";}
       }
       if(op==="DELETE")return window.__floatingAgentDeleteResult(expected,project,token);
       return "WAITING";
     }
     // Fail closed as before; report only the failed guard, never page content.
     if(here!==expected)return "UNSAFE_HISTORY_ROUTE";
     if(!["IDLE","UNKNOWN"].includes(observed().state))return "UNSAFE_HISTORY_PHASE";
     if(agentFault())return "UNSAFE_HISTORY_FAULT";
     if(!composer()){
       // Loading after the read-only history baseline is asynchronous.
       // No mutation occurs until the exact conversation has an empty editor.
       if(!h||h.token!==token)return "WAITING_HISTORY_COMPOSER";
       // Our own verified menu/modal can hide or disable an existing editor.
       // Read only that editor, never waive draft/attachment proof.
       if(op!=="DELETE"||h.expected!==expected||h.op!==op||
          !["sidebar","menu","dialog"].includes(h.stage))return "UNSAFE_HISTORY_COMPOSER";
       const editors=[...new Set(Array.from(document.querySelectorAll('#prompt-textarea,form[data-chatgpt-composer] [contenteditable="true"],textarea[name="prompt"],form [contenteditable="true"][role="textbox"]')))];
       if(editors.length!==1)return "WAITING_HISTORY_COMPOSER";
       const editor=editors[0],area=editor.closest?.('form')||editor.closest?.('[data-testid="composer"]')||document;
       if(draft(editor)||area.querySelector?.('[data-testid="attachment-preview"],[data-testid="file-preview"],[data-testid="upload-preview"],[data-testid="file-attachment"],[data-testid="remove-attachment"],input[type="file"][value]:not([value=""])'))return "UNSAFE_HISTORY_DRAFT";
     }else if(!agentDraftClear())return "UNSAFE_HISTORY_DRAFT";
     // On narrow mobile layouts, the actual conversation title is itself
     // the menu opener. The exact current URL is already independently bound
     // and ownership-checked by native code; never navigate to another chat.
     if((!h||h.token!==token)&&matched.length===0){
       if(historyPopupOpen())return "UNSAFE_HISTORY_POPUP";
       const headers=conversationHeader();
       if(headers.length>1)return "HISTORY_HEADER_AMBIGUOUS";
       if(headers.length===1){
         const trigger=headers[0],oldTitle=historyText(trigger);
         h=historyAction={token,op,expected,title,oldTitle,trigger,header:true,list:trigger.closest(headerRegion),stage:"menu"};
         trigger.click();return "OPENED";
       }
     }
     if(!(h?.token===token&&h.header)&&matched.length!==1){
       if(matched.length>1)return "HISTORY_ROW_AMBIGUOUS";
       if(h?.token===token&&h.stage==="sidebar")return "WAITING";
       if(h?.token===token)return "HISTORY_ROW_UNAVAILABLE";
       if(historyPopupOpen())return "UNSAFE_HISTORY_POPUP";
       const openers=sidebarOpeners();
       if(openers.length!==1)return "HISTORY_ROW_UNAVAILABLE";
       historyAction={token,op,expected,title,stage:"sidebar"};
       openers[0].click();return "OPENED";
     }
     const link=matched[0];
     if(!h||h.token!==token||h.stage==="sidebar"){
       if(op==="RENAME"&&historyText(link)===title)return "RENAMED";
       if(historyPopupOpen())return "UNSAFE_HISTORY_POPUP";
       const found=historyRow(link);
       if(!found||!historyText(link))return "HISTORY_CONTROL_UNAVAILABLE";
       const {trigger,region:list}=found;
       h=historyAction={token,op,expected,title,oldTitle:historyText(link),trigger,list,stage:"menu"};
       trigger.click();return "OPENED";
     }
     if(h.expected!==expected||h.op!==op||h.title!==title||!h.header&&historyText(link)!==h.oldTitle)return "UNSAFE_HISTORY_CONTEXT";
     if(h.header&&h.stage==="menu"&&(h.trigger.isConnected===false||historyText(h.trigger)!==h.oldTitle))return "UNSAFE_HISTORY_HEADER";
     if(h.stage==="menu"){
       const menus=all('[role="menu"]'),controlled=h.trigger.getAttribute?.("aria-controls");
       if(!menus.length){
         if(!h.alternate&&h.trigger.getAttribute?.("aria-expanded")!=="true"&&menuGesture(h.trigger)){h.alternate=true;return "OPENED";}
         return "WAITING";
       }
       const menu=ownedHistoryMenu(h.trigger);
       if(!menu)return "UNSAFE_HISTORY_MENU_OWNER";
       const renameLabels=["rename","yeniden adlandır","adını değiştir"],deleteLabels=["delete","sil","sohbeti sil"];
       const items=Array.from(menu.querySelectorAll('[role="menuitem"],[role="menuitemradio"]')).filter(effortEnabled);
       // Confirm the header menu is the actual conversation menu (not model,
       // project, profile or share). Require both distinct exact actions.
       if(h.header&&(items.filter(e=>historyLabel(e,renameLabels)).length!==1||items.filter(e=>historyLabel(e,deleteLabels)).length!==1||
         !items.some(e=>historyLabel(e,["copy link","bağlantıyı kopyala","archive","arşivle"]))))return "HISTORY_HEADER_MENU_UNVERIFIED";
       const labels=op==="DELETE"?deleteLabels:renameLabels;
       const options=items.filter(e=>historyLabel(e,labels));
       if(options.length!==1)return "HISTORY_OPTION_UNAVAILABLE";
       if(h.header&&op==="RENAME"&&h.oldTitle===title){historyAction=null;h.trigger.click();return "RENAMED";}
       // Snapshot before opening the confirmation; an existing modal is never adopted.
       if(historyDialogs().length)return "UNSAFE_HISTORY_EXISTING_DIALOG";
       h.menuVerified=true;h.stage="dialog";options[0].click();return "OPENED";
     }
     const dialogs=historyDialogs();
     if(!dialogs.length&&h.header&&op==="RENAME"){
       const inputs=Array.from(h.list?.querySelectorAll?.('input[type="text"],input:not([type])')||[]).filter(e=>effortEnabled(e)&&!e.readOnly);
       if(inputs.length!==1)return "WAITING";
       const input=inputs[0];
       if(h.stage==="dialog"){
         if(input.value!==h.oldTitle)return "RENAME_DIALOG_UNVERIFIED";
         const setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,"value")?.set;
         if(!setter)return "RENAME_DIALOG_UNVERIFIED";
         setter.call(input,title);input.dispatchEvent(new Event("input",{bubbles:true}));h.stage="edited";return "EDITED";
       }
       if(h.stage!=="edited"||input.value!==title||typeof KeyboardEvent!=="function")return "RENAME_DIALOG_UNVERIFIED";
       h.stage="committed";sliderKey(input,"Enter");return "COMMITTED";
     }
     if(!dialogs.length)return "WAITING";
     if(dialogs.length!==1)return "UNSAFE_HISTORY_DIALOG_COUNT";
     const dialog=dialogs[0],body=historyText(dialog);
     if(op==="DELETE"){
       // The current mobile dialog has no conversation name. It is accepted
       // only after opening the exact bound chat's verified header menu in this
       // attempt, while the same header/title and exact URL remain unchanged.
       if(h.stage!=="dialog"||!h.menuVerified||all('[role="menu"],[role="listbox"]').length)return "DELETE_CONFIRMATION_UNVERIFIED";
       const exact=Array.from(dialog.querySelectorAll('strong,b,[data-testid="conversation-title"]')).some(e=>visible(e)&&historyText(e)===h.oldTitle)||
         ['"'+h.oldTitle+'"','“'+h.oldTitle+'”','«'+h.oldTitle+'»'].some(v=>body.includes(v));
       const buttons=Array.from(dialog.querySelectorAll('button')).filter(e=>effortEnabled(e)&&historyLabel(e,["delete","sil","sohbeti sil","delete chat"]));
       const cancel=Array.from(dialog.querySelectorAll('button')).filter(e=>effortEnabled(e)&&historyLabel(e,["cancel","iptal"]));
       // Never select deletion of uploaded/generated files. If the option
       // exists but its state cannot be read as explicitly unchecked, stop.
       const checks=Array.from(dialog.querySelectorAll('input[type="checkbox"],[role="checkbox"]')).filter(e=>e.tagName==="INPUT"&&e.type==="checkbox"||e.getAttribute?.("role")==="checkbox");
       const unchecked=e=>e.tagName==="INPUT"&&e.type==="checkbox"?e.checked===false&&!e.indeterminate:e.getAttribute?.("aria-checked")==="false";
       if(checks.some(e=>!unchecked(e)))return "DELETE_FILES_OPTION_UNSAFE";
       const normalize=v=>v.replace(/\s+/g," ").trim();
       const modalText=normalize(body);
       const fileOption=/Bu sohbette yüklenen veya oluşturulan dosyaları da sil/i.test(modalText);
       // Device V4 exposes two unchecked representations of the one visible
       // option. Require every native/ARIA representation (also hidden) to
       // explicitly be false; do not toggle, ignore or guess any state.
       const filesPreserved=checks.length>=1&&checks.length<=2&&checks.some(visible)&&checks.every(unchecked);
       if(fileOption&&!filesPreserved)return "DELETE_FILES_OPTION_UNSAFE";
       const headers=h.header?conversationHeader():[];
       const sameHeader=h.header&&headers.length===1&&headers[0]===h.trigger&&h.trigger.isConnected!==false&&historyText(headers[0])===h.oldTitle;
       const heading=Array.from(dialog.querySelectorAll('h1,h2,h3,[role="heading"],[data-testid="dialog-title"]')).filter(visible);
       const actualMobile=heading.length===1&&historyText(heading[0])==="Sohbet silinsin mi?"&&
         modalText.includes("Bu işlem geri alınamaz.")&&
         modalText.includes("Bu sohbete bağlı tüm zamanlanmış görevler de duraklatılacak.")&&
         fileOption&&filesPreserved&&cancel.length===1&&buttons.length===1&&historyLabel(buttons[0],["sohbeti sil"]);
       const named=exact&&/(delete|sil)/i.test(body);
       if(buttons.length!==1||(!named&&!(sameHeader&&actualMobile)))return "DELETE_CONFIRMATION_UNVERIFIED";
       h.priorNotices=deletedNotices();h.stage="committed";
       // Capture short-lived provider success notices during the transition.
       h.deleteObserver=new MutationObserver(()=>{
         if(historyAction!==h||h.stage!=="committed")return;
         const here=location.href;
         if((here===expected||deleteLanding(here,project))&&deletedNotices().some(e=>!h.priorNotices.includes(e)))h.deleteNoticeSeen=true;
       });
       h.deleteObserver.observe(document.documentElement,{childList:true,subtree:true,characterData:true,attributes:true});
       setTimeout(()=>h.deleteObserver?.disconnect?.(),45000);
       buttons[0].click();return "COMMITTED";
     }
     const inputs=Array.from(dialog.querySelectorAll('input[type="text"],input:not([type])')).filter(e=>effortEnabled(e)&&!e.readOnly);
     const saves=Array.from(dialog.querySelectorAll('button')).filter(e=>effortEnabled(e)&&historyLabel(e,["save","rename","kaydet","yeniden adlandır"]));
     if(inputs.length!==1||saves.length!==1)return "RENAME_DIALOG_UNVERIFIED";
     const input=inputs[0];
     if(h.stage==="dialog"){
       if(input.value!==h.oldTitle)return "RENAME_DIALOG_UNVERIFIED";
       const setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,"value")?.set;
       if(!setter)return "RENAME_DIALOG_UNVERIFIED";
       setter.call(input,title);input.dispatchEvent(new Event("input",{bubbles:true}));h.stage="edited";return "EDITED";
     }
     if(h.stage!=="edited"||input.value!==title)return "RENAME_DIALOG_UNVERIFIED";
     h.stage="committed";saves[0].click();return "COMMITTED";
   };
   function agentFault(){
     const value=all('[role="alert"],[role="dialog"],[data-testid="conversation-error"]').map(e=>e.innerText||"").join(" ").slice(0,2000);
     if(/conversation (?:is too long|has reached|length limit)|maximum length for this conversation|sohbet.{0,40}(?:uzunluk sınır|çok uzun|maksimum uzunluk)/i.test(value))return "CONTEXT_LIMIT";
     if(/(?:usage|rate|message|daily) limit|too many requests|kullanım sınır|mesaj sınır/i.test(value))return "USAGE_LIMIT";
     if(/network error|connection lost|bağlantı hatası|ağ hatası/i.test(value))return "NETWORK";
     if(observed().state==="ACTION")return "APPROVAL";
     return "";
   }
   // Explicit export only; no transcript, raw HTML, arbitrary attributes,
   // cookies, storage, network bodies or credentials. Parent indexes preserve structure.
   window.__floatingDiagnostics=()=>{
     const limit=4000,nodes=[],stack=document.documentElement?[[document.documentElement,-1,0]]:[];
     const ids=new Set(["prompt-textarea","composer-background","thread","main","sidebar","headlessui-portal-root"]);
     const tests=new Set(["send-button","stop-button","composer","conversation-turn","assistant-message","user-message","conversation-error","model-switcher-dropdown-button","attach-button","voice-mode-button","profile-button","conversation-options-button","sidebar-toggle-button"]);
     const roles=new Set(["button","textbox","dialog","alertdialog","alert","menu","menuitem","menuitemradio","listbox","option","slider","checkbox","radio","navigation","main","status","tab","tabpanel","tablist","group","form","list","listitem","link","heading","region","article","toolbar","combobox","presentation","img"]);
     const flags=["aria-expanded","aria-checked","aria-selected","aria-pressed","aria-disabled","aria-hidden","contenteditable","disabled","hidden","data-stream-active"];
     const labels=new Set(["send","send message","gönder","mesaj gönder","stop","stop generating","durdur","yanıtı durdur","cancel","iptal","delete","sil","delete chat","sohbeti sil","more","more options","daha fazla","high","medium","instant","extra high"]);
     let clipped=false;
     while(stack.length&&nodes.length<limit){
       const [e,parent,depth]=stack.pop();
       if(!e||depth>64){clipped=true;continue;}
       const tag=String(e.tagName||"").toLowerCase();
       if(!/^[a-z][a-z0-9-]{0,30}$/.test(tag))continue;
       const get=k=>e.getAttribute?.(k),n={p:parent,t:tag};
       const id=get("id"),testid=get("data-testid"),r=get("role");
       if(ids.has(id))n.id=id;
       if(tests.has(testid))n.testid=testid;
       else if(/^conversation-turn-[0-9]+$/.test(testid||""))n.testid="conversation-turn-N";
       else if(testid!=null)n.hasTestid=true;
       if(roles.has(r))n.role=r;
       const mr=role(e);if(mr==="assistant"||mr==="user")n.messageRole=mr;
       for(const key of flags){const value=get(key);if(value!=null)n[key]=["","true","false","mixed","plaintext-only"].includes(value)?value:"present";}
       const popup=get("aria-haspopup");if(["true","false","menu","listbox","dialog","grid","tree"].includes(popup))n.popup=popup;
       const label=(get("aria-label")||"").trim().toLowerCase();if(label)n.label=labels.has(label)?label:"present";
       if(get("data-message-id")!=null||get("data-turn-id")!=null)n.hasMessageId=true;
       if(["button","input","textarea","select","form"].includes(tag)||n.role||n.id||n.testid)n.visible=visible(e);
       const index=nodes.push(n)-1;
       if(!["script","style","noscript","iframe","svg","canvas","template"].includes(tag)){
         const children=e.children||[];
         if(children.length>limit)clipped=true;
         for(let i=Math.min(children.length,limit)-1;i>=0;i--)stack.push([children[i],index,depth+1]);
       }
     }
     const latest=latestMessage("assistant"),value=latest?replyText(latest):"";
     const line=value.trimEnd().split(/\r?\n/).at(-1)||"";
     const op=/^FB (HELP|OPEN|LIST|SEND|INSPECT|DONE|WAIT|BLOCKED|SIGNAL|STOP|CLOSE|DELETE|RENAME|REASON|RECOVER|HANDOFF|LOOP|READY)(?: |$)/.exec(line)?.[1]||
       /^\[FB_TEAM:[a-f0-9]{32}:(PLAN|READY|WAKE|WAIT|DONE|STOP|BLOCKED|SIGNAL|INSPECT|RECOVER|HANDOFF|CLOSE|REASON|DELETE|RENAME):/.exec(line)?.[1]||
       (/^\[FB_(?:START|AGENT):/.test(line)?"LOOP":"NONE");
     const grant=agentEvidence(agentKey),c=composer();
     return {schema:1,revision,phase:observed().state,grant:grant.grant,grantKind:grant.kind,wakeStep:grant.wakeStep??-1,
       deliveryHeaderPresent:!!grant.teamHeader,command:op,replyLength:value.length,
       composerPresent:!!c,draftPresent:!!c&&!!draft(c),fault:agentFault(),nodes,truncated:clipped||stack.length>0||nodes.length>=limit};
   };
   // Read only the active tab, on explicit coordinator request. No history scan.
   window.__floatingAgentInspect=kind=>{
     const e=latestMessage();
     if(kind==="DRAFT")return draft(composer()).slice(0,1200);
     if(kind==="REPLY"){const assistant=latestMessage("assistant");return assistant?replyText(assistant).slice(-2000):"";}
     if(kind==="ERROR")return [...new Set([...all('[role="alert"],[role="dialog"]'),...all('[role="alertdialog"]')])].map(x=>x.innerText||"").join("\n").slice(0,1200);
     if(kind==="SCREEN")return (document.querySelector("main")?.innerText||"").slice(-1600);
     if(kind==="UI"){
       const describe=e=>({tag:e.tagName||"",testid:(e.getAttribute?.("data-testid")||"").slice(0,80),popup:e.getAttribute?.("aria-haspopup")||"",expanded:e.getAttribute?.("aria-expanded")||"",effort:Object.keys(effortLabels).filter(k=>effortLabel(e,k))});
       const menu=all('[role="menu"],[role="listbox"]');
       return JSON.stringify({effort:effortTriggers().map(describe),menus:menu.length,
         options:menu.flatMap(m=>Array.from(m.querySelectorAll('[role="menuitem"],[role="menuitemradio"],[role="option"]')).filter(visible).map(describe)).slice(0,12),
         sliders:menu.flatMap(m=>sliderNodes(m).map(e=>({tag:e.tagName||"",min:e.getAttribute?.("aria-valuemin")||e.min||"",max:e.getAttribute?.("aria-valuemax")||e.max||"",now:e.getAttribute?.("aria-valuenow")||e.value||"",level:sliderLevel(m,e)}))),
         titleControls:conversationHeader().map(describe),
         dialogs:historyDialogs().map(d=>({deleteDialog:historyText(d).includes("Sohbet silinsin mi?"),buttons:Array.from(d.querySelectorAll("button")).filter(effortEnabled).map(e=>["delete","sil","sohbeti sil","delete chat","cancel","iptal"].find(x=>historyLabel(e,[x]))||"other").slice(0,8),checks:Array.from(d.querySelectorAll('input[type="checkbox"],[role="checkbox"]')).filter(visible).map(e=>e.tagName==="INPUT"?String(e.checked):e.getAttribute?.("aria-checked")||"unknown").slice(0,4)})).slice(0,2),
         sidebarOpeners:sidebarOpeners().map(describe),boundRows:historyMatches(location.href).length,historyRows:historyLinks().length,
         boundRowControl:historyMatches(location.href).length===1&&!!historyRow(historyMatches(location.href)[0])}).slice(0,1500);
     }
     return "";
   };
   // Chromium/ProseMirror can render adjacent paragraphs as two newlines
   // even when the inserted plain text has just one. Read the actual block
   // boundaries as well, rather than ignoring arbitrary whitespace.
   const nativeText=s=>String(s??"").replace(/\r\n?/g,"\n").replace(/\u00a0/g," ").trim();
   function editorPlainText(root){
     function read(node,inAutolink=false){
       if(node.nodeType===3)return node.nodeValue||"";
       if(node.nodeType!==1)return null;
       // Project-home ProseMirror turns a plain URL into an inline link with
       // a noneditable decorative SVG. Skip only that explicitly identified
       // widget within an auto-generated link, not arbitrary embedded nodes.
       const attr=name=>node.getAttribute?.(name);
       const auto=node.tagName==="SPAN"&&attr("data-rich-text-generated-autolink")!=null;
       if(inAutolink&&node.tagName==="SPAN"&&attr("aria-hidden")==="true"&&
          attr("contenteditable")==="false"&&attr("data-inline-url-icon")!=null&&
          /(?:^|\s)ProseMirror-widget(?:\s|$)/.test(attr("class")||"")){
         // A widget with any actual text is not a purely decorative icon.
         return (node.textContent||"").trim()===""?"":null;
       }
       if(node.tagName==="BR")return /(?:^|\s)ProseMirror-trailingBreak(?:\s|$)/.test(node.getAttribute?.("class")||"")?"":"\n";
       // Only known text/paragraph markup. Do not guess at embedded content.
       if(node!==root&&!["P","DIV","SPAN","B","STRONG","I","EM","U","S","CODE","A"].includes(node.tagName))return null;
       const children=Array.from(node.childNodes||[]);
       if(node!==root&&["P","DIV"].includes(node.tagName)&&children.length===1&&children[0].tagName==="BR")return "";
       let text="",previousBlock=false,hasChild=false;
       for(const child of children){
         const block=child.nodeType===1&&["P","DIV"].includes(child.tagName);
         const part=read(child,inAutolink||auto);if(part===null)return null;
         if(hasChild&&(block||previousBlock))text+="\n";
         text+=part;previousBlock=block;hasChild=true;
       }
       if(auto){
         const href=attr("text-link-href");
         // The visible text AND target must match. Never substitute a
         // hidden href for a changed URL or accept an unrelated mention.
         if(!href||!/^https?:\/\/[^\s]+$/i.test(href)||text!==href)return null;
       }
       return text;
     }
     if(!root?.childNodes?.length)return null;
     return read(root);
   }
   function nativeDraftMatches(editor,expected){
     const value=nativeText(expected);
     if(nativeText(draft(editor))===value)return true;
     if(editor?.tagName==="TEXTAREA"||editor?.tagName==="INPUT")return false;
     const plain=editorPlainText(editor);
     return plain!==null&&nativeText(plain)===value;
   }
   function sendButton(e){
     const area=e.closest?.('form')||e.closest?.('[data-testid="composer"]');
     const candidates=Array.from((area||document).querySelectorAll('[data-testid="send-button"],#composer-submit-button,button[data-composer-primary-action][type="submit"],button[aria-label="Send message"],button[aria-label="Send prompt"],button[aria-label="Gönder"],button[aria-label="Mesaj gönder"]'));
     return candidates.find(b=>visible(b)&&!b.disabled&&b.getAttribute?.("aria-disabled")!=="true"&&
       [b.getAttribute?.("data-testid"),b.getAttribute?.("aria-label")].some(label=>/^(send-button|send message|send prompt|gönder|mesaj gönder)$/i.test(label||"")))||null;
   }
   function dispatchVerifiedSend(editor,button){
     const form=editor.closest?.("form");
     if(form?.getAttribute?.("data-composer-placement")==="home"&&
        form.getAttribute?.("data-chatgpt-composer")!=null&&
        button.getAttribute?.("data-composer-primary-action")!=null&&
        button.getAttribute?.("type")==="submit"&&typeof form.requestSubmit==="function"){
       // Standard HTML form submission with the actual submitter. Do not
       // fall back to a second click if the first submission is uncertain.
       form.requestSubmit(button);
     }else button.click();
   }
   // User-initiated web sends use the same scoped insertion-only hook as
   // native sends. Never intercept fetch/XHR, credentials, or internal APIs.
   let promptHook=null,hookReplay=null,replayingHook=false,lastHookDraft=null;
   const hookScope=()=>location.hostname+route(location.href);
   window.__floatingSetPromptHook=o=>{
     if(!o||o.scope!==hookScope()||typeof o.prefix!=="string"||typeof o.suffix!=="string"||o.prefix.length+o.suffix.length>16000)return false;
     const nextKey=/^[a-f0-9]{32}$/.test(o.agentKey||"")?o.agentKey:"";
     // A native configuration refresh may precede the first scan after a
     // project-home redirect. Preserve the verified first-send transition.
     if(nextKey===agentKey&&agentKey&&agentScope!==o.scope)scan();
     if(nextKey!==agentKey||agentScope!==o.scope){
       agentKey=nextKey;agentScope=o.scope;agentCandidate="";
       agentBaselineUser=grantIdentity(latestUser());
     }
     // User policy and capability are stable authority; role/status context
     // may refresh during the verified click. Freeze the intent's snapshot.
     const policy=typeof o.policy==="string"&&o.policy.length<=16001?o.policy:o.prefix+"\u0000"+o.suffix;
     if(promptHook?.scope===o.scope&&promptHook.prefix===o.prefix&&promptHook.suffix===o.suffix&&promptHook.key===nextKey&&promptHook.policy===policy)return true;
     promptHook=o.prefix||o.suffix?{scope:o.scope,prefix:o.prefix,suffix:o.suffix,key:nextKey,policy}:null;
     return true;
   };
   const currentHook=()=>promptHook?.scope===hookScope()?promptHook:null;
   const sameHookAuthority=(a,b)=>!!a&&!!b&&a.scope===b.scope&&a.key===b.key&&a.policy===b.policy;
   const hookError=reason=>{try{post({kind:"prompt-hook-error",url:location.href,reason});}catch(_){}};
   const stopIntent=ev=>{ev.preventDefault();ev.stopImmediatePropagation?.();};
   function hookInsert(e,text,start){
     if(!text)return true;
     try{
       if(e.tagName==="TEXTAREA"||e.tagName==="INPUT"){
         const proto=e.tagName==="TEXTAREA"?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
         Object.getOwnPropertyDescriptor(proto,"value").set.call(e,start?text+e.value:e.value+text);
         e.dispatchEvent(new Event("input",{bubbles:true}));
         return true;
       }
       // Insert at a boundary instead of selecting all: preserve formatted
       // paragraphs, links and attachments outside the composer.
       e.focus({preventScroll:true});
       const sel=window.getSelection(),range=document.createRange();
       range.selectNodeContents(e);range.collapse(start);
       sel.removeAllRanges();sel.addRange(range);
       return document.execCommand("insertText",false,text);
     }catch(_){return false;}
   }
   // Allow only the inserted wrapper's paragraph separators to vary.
   // Preserve the original user text, including its internal whitespace.
   function hookBoundary(value,part,start){
     const text=String(part).replace(/\r\n?/g,"\n").replace(/\u00a0/g," ");
     const edge=start?text.trimStart():text.trimEnd();
     if(!edge)return 0;
     if(start?value.startsWith(edge):value.endsWith(edge))return edge.length;
     const escape=s=>s.replace(/[.*+?^$(){}|[\]\\]/g,"\\$&");
     const pattern=edge.split(/\n+/).map(escape).join("\\n+");
     const hit=(start?new RegExp("^"+pattern):new RegExp(pattern+"$")).exec(value);
     return hit?hit[0].length:-1;
   }
   function hookDraftMatches(e,result){
     if(nativeDraftMatches(e,result.text))return true;
     const candidates=[nativeText(draft(e)),nativeText(editorPlainText(e))];
     return candidates.some(value=>{
       const left=hookBoundary(value,result.pre,true),right=hookBoundary(value,result.suf,false);
       return left>=0&&right>=0&&left+right<=value.length&&
         nativeText(value.slice(left,value.length-right))===nativeText(result.raw);
     });
   }
   function prepareHook(e,plan){
     const raw=String(e.value??editorPlainText(e)??e.innerText??e.textContent??"");
     const normalized=nativeText(raw);
     const pre=hookBoundary(normalized,plan.prefix,true)>=0?"":plan.prefix;
     const suf=hookBoundary(normalized,plan.suffix,false)>=0?"":plan.suffix;
     const expected=(pre+raw+suf).trim();
     if(!expected||expected.length>32000)return null;
     const result={text:expected,raw,pre,suf,changed:!!(pre||suf)};
     if(!result.changed)return result;
     // Preserve editor selection during the actual send preparation.
     let saved=null,start=null,end=null;
     try{
       if(e.tagName==="TEXTAREA"||e.tagName==="INPUT"){start=e.selectionStart;end=e.selectionEnd;}
       else {const sel=window.getSelection();if(sel?.rangeCount&&e.contains?.(sel.anchorNode))saved=sel.getRangeAt(0).cloneRange();}
     }catch(_){}
     // execCommand may report false even when Chromium inserted the text.
     // Verify the actual editor contents, not its return value.
     hookInsert(e,suf,false);hookInsert(e,pre,true);
     try{
       if(start!==null&&end!==null)e.setSelectionRange(start+pre.length,end+pre.length);
       else if(saved){const sel=window.getSelection();sel.removeAllRanges();sel.addRange(saved);}
     }catch(_){}
     return result;
   }
   function userHookIntent(ev,kind){
     if(!ev.isTrusted||replayingHook||kind==="key")return;
     if(quick?.state==="PREPARED"||quick?.state==="WAIT")return;
     const plan=currentHook();if(!plan)return;
     const e=composer();if(!e)return;
     const button=sendButton(e);if(!button)return;
     if(kind==="click"&&ev.target!==button&&!button.contains?.(ev.target))return;
     if(kind==="submit"&&(ev.target!==e.closest?.("form")||(ev.submitter&&ev.submitter!==button)))return;
     if(hookReplay){stopIntent(ev);return;}
     // An earlier failed click may have left our verified wrapper in the
     // draft. Reuse that one frozen wrapper, never append a second one.
     const old=lastHookDraft;
     if(old&&old.url===location.href){
       const value=nativeText(String(e.value??editorPlainText(e)??e.innerText??e.textContent??""));
       const left=hookBoundary(value,old.plan.prefix,true),right=hookBoundary(value,old.plan.suffix,false);
       if((old.plan.prefix||old.plan.suffix)&&left>=0&&right>=0&&left+right<=value.length){
         if(!sameHookAuthority(plan,old.plan)){stopIntent(ev);hookError("stale-hook-draft");return;}
         return;
       }
     }
     const result=prepareHook(e,plan);
     if(!result){stopIntent(ev);hookError("size");return;}
     if(!result.changed)return;
     lastHookDraft={url:location.href,plan,result};
     stopIntent(ev);
     const ticket={plan,url:location.href,result,attempts:0,matched:hookDraftMatches(composer()||e,result)};
     hookReplay=ticket;
     function replay(){
       if(hookReplay!==ticket)return;
       const fail=reason=>{hookReplay=null;hookError(reason);};
       if(!sameHookAuthority(currentHook(),ticket.plan)||location.href!==ticket.url||
           ["BUSY","ACTION","ERROR"].includes(observed().state)||quick?.state==="PREPARED"||quick?.state==="WAIT"){
         fail("context-changed");return;
       }
       // A replaced composer must independently match the full draft.
       const current=composer();
       const matched=!!current&&hookDraftMatches(current,ticket.result);
       if(current&&ticket.matched&&!matched){fail("draft-changed");return;}
       ticket.matched=ticket.matched||matched;
       const send=matched?sendButton(current):null;
       if(!send){
         if(++ticket.attempts>=17){fail(matched?"button-timeout":"draft-mismatch");return;}
         setTimeout(replay,150);return;
       }
       hookReplay=null;
       // Exactly one click through the same verified control as native Write.
       replayingHook=true;
       try{dispatchVerifiedSend(current,send);}catch(_){hookError("click-failed");}finally{replayingHook=false;}
     }
     setTimeout(replay,40);
   }
   document.addEventListener("click",ev=>userHookIntent(ev,"click"),true);
   document.addEventListener("submit",ev=>userHookIntent(ev,"submit"),true);
   // Enter can insert a newline on mobile. Only a trusted send click or
   // form submit can prepare the hook; never modify a typing key event.
   function sameReply(expectedUrl,expectedRevision){
     return location.href===expectedUrl&&revision===expectedRevision&&last==="READY"&&
       !!completedSignature&&responseEvidence().signature===completedSignature&&observed().state==="IDLE";
   }
   function manualRoute(url){
     return /^https:\/\/(?:chatgpt\.com|chat\.openai\.com)(?=\/|$)/.test(url)&&
       /^\/(?:g\/[A-Za-z0-9_-]+(?:\/project)?(?:\/c\/[A-Za-z0-9_-]+)?|c\/[A-Za-z0-9_-]+)?$/.test(route(url));
   }
   function sameProjectChat(from,to){
     return typeof from==="string"&&typeof to==="string"&&manualRoute(from)&&manualRoute(to)&&
       from.split("/")[2]===to.split("/")[2]&&route(from)===route(to)&&
       /^\/g\/[A-Za-z0-9_-]+\/c\/(?!new(?:\/|$))[A-Za-z0-9_-]+$/.test(route(to));
   }
   function manualDestination(from,to){
     if(from===to)return true;
     if(!manualRoute(from)||!manualRoute(to)||from.split("/")[2]!==to.split("/")[2])return false;
     const a=route(from),b=route(to);
     if(a==="/")return /^\/c\/[A-Za-z0-9_-]+$/.test(b);
     return /^\/g\/[A-Za-z0-9_-]+(?:\/project)?$/.test(a)&&b.startsWith(a.replace(/\/project$/,"")+"/c/");
   }
   function latestUser(){return latestMessage("user");}
   const userText=e=>{const b=messageBody(e);return (b?.innerText||b?.textContent||"").trim();};
   const userId=e=>e?.getAttribute?.("data-message-id")||e?.id||"";
   // V2 uses stable DOM turn IDs only. No text-hash fallback, no legacy
   // capability string and no busy/empty-composer acceptance as delivery proof.
   function v2TurnId(e){
     if(!e)return "";
     const inner=e.querySelector?.('[data-message-id]');
     const turn=e.closest?.('[data-message-id],[data-turn-id]');
     return String(e.getAttribute?.("data-message-id")||inner?.getAttribute?.("data-message-id")||
       turn?.getAttribute?.("data-message-id")||e.getAttribute?.("data-turn-id")||
       turn?.getAttribute?.("data-turn-id")||"").slice(0,128);
   }
   // Preserve source soft breaks in ordinary Markdown paragraphs. innerText
   // collapses them into spaces in Chromium, hiding the command envelope.
   // Preserve code/quote boundaries so examples never gain command authority.
   function v2ReplyText(e){
     const blocks=Array.from(e?.querySelectorAll?.('[data-markdown-text-style],.markdown,[data-bubble-text]')||[]);
     const outer=blocks.filter(b=>!blocks.some(parent=>parent!==b&&parent.contains?.(b)));
     const roots=outer.length?outer:[messageBody(e)];
     function walk(n){
       if(!n)return "";
       if(n.nodeType===3)return n.nodeValue||"";
       const tag=String(n.tagName||"").toUpperCase();
       if(/^(BUTTON|SCRIPT|STYLE|SVG|NOSCRIPT)$/.test(tag)||n.getAttribute?.("aria-hidden")==="true")return "";
       if(tag==="BR")return "\n";
       if(!n.childNodes?.length)return n.textContent||n.innerText||"";
       const body=Array.from(n.childNodes).map(walk).join("");
       if(tag==="PRE")return "\n~~~\n"+body+"\n~~~\n";
       if(tag==="BLOCKQUOTE"||tag==="LI")return "\n"+body.trim().split(/\r?\n/).map(x=>"> "+x).join("\n")+"\n";
       if(tag==="CODE")return "\u0060"+body+"\u0060";
       return /^(P|DIV|SECTION|ARTICLE|H[1-6]|UL|OL|TABLE|TR)$/.test(tag)?"\n"+body+"\n":body;
     }
     return roots.map(walk).join("\n").replace(/\r\n/g,"\n").trim();
   }
   // V2 completion is a passive observation, independent of legacy grants.
   // A terminal assistant paired to a stable user turn can be recovered
   // after a missed BUSY transition. Native ownership/baseline checks still
   // decide whether the turn may execute; this does not authorize history.
   let v2Candidate="",v2Since=0;
   function v2Completed(user,id){
     const e=latestMessage(),o=observed();
     if(!id||!user||!e||role(e)!=="assistant"||
       !(user.compareDocumentPosition?.(e)&4)||agentFault()||
       !["IDLE","UNKNOWN"].includes(o.state)||busySeen){
       v2Candidate="";return null;
     }
     const text=v2ReplyText(e);
     if(!text||!o.signature){v2Candidate="";return null;}
     const key=location.href+"\n"+id+"\n"+o.signature+"\n"+text;
     const legacy=window.__floatingReadReply("");
     if(!legacy){
       // Terminal controls are strong completion evidence. For layouts
       // without them, require the exact trailing V2 envelope and a stable
       // idle composer, not arbitrary prose or a guessed response state.
       const lines=text.trimEnd().split("\n");
       const marker=x=>x.trim().replace(/^\*\*|\*\*$/g,"").replace(/İ/g,"I");
       const explicit=lines.some(x=>marker(x)==="ISTEKLER")&&marker(lines.at(-1)||"")==="ISTEKLER SONU";
       if(!o.terminal&&!(o.state==="IDLE"&&explicit&&composer())){
         v2Candidate="";return null;
       }
       if(v2Candidate!==key){v2Candidate=key;v2Since=Date.now();return null;}
       if(Date.now()-v2Since<(o.terminal?1800:4500))return null;
     }
     return {text:text.slice(0,32000),truncated:text.length>32000,userTurn:id,revision:legacy?.revision||0};
   }
   window.__floatingV2Snapshot=()=>{
     if(!manualRoute(location.href))return null;
     scan();
     const users=new Map(),nodes=new Set();
     for(const selector of ['[data-message-author-role]','[data-message-role]','[data-testid="user-message"]',
       'article[data-turn],section[data-turn]','[data-chatgpt-search-unit-key]','[data-testid^="conversation-turn-"]']){
       for(const node of all(selector))if(role(node)==="user")nodes.add(node);
     }
     // An article and its nested message can expose different turn/message
     // IDs for the SAME user turn. Count only the deepest role-bearing node.
     const leaves=[...nodes].filter(n=>![...nodes].some(other=>n!==other&&n.contains?.(other)));
     for(const node of leaves){
       const id=v2TurnId(node);
       if(id&&!users.has(id))users.set(id,node);
     }
     const current=latestUser(),id=v2TurnId(current);
     const ordered=[...users.entries()].sort((a,b)=>a[1]===b[1]?0:
       (a[1].compareDocumentPosition?.(b[1])&4)?-1:1);
     const index=ordered.findIndex(x=>x[0]===id);
     const text=userText(current),editor=composer(),fault=agentFault();
     const phase=observed().state;
     let state="READY";
     if(typeof navigator!=="undefined"&&navigator.onLine===false)state="OFFLINE";
     else if(fault||phase==="ACTION"||phase==="ERROR")state="PLATFORM_BLOCKED";
     else if(phase==="BUSY"||busySeen)state="BUSY";
     else if(!editor||phase!=="IDLE"||current&&!id)state="UI_CHANGED";
     else if(draft(editor)||composerHasAttachment(editor))state="DRAFT";
     const reply=v2Completed(current,id);
     return {url:location.href,state,fault,hasUser:!!current,lastUserTurn:id,
       draftClear:!!editor&&!draft(editor)&&!composerHasAttachment(editor)&&phase!=="BUSY"&&!busySeen,
       previousUserTurn:index>0?ordered[index-1][0]:"",
       lastUserText:text.slice(0,32000),userTextTruncated:text.length>32000,
       reply:reply};
   };
   // Pull-only history for an explicit same-project read request. No scroll,
   // navigation, click, composer access or message sending.
   window.__floatingV2History=(expectedUrl,count)=>{
     if(location.href!==expectedUrl||!/^\/g\/[A-Za-z0-9_-]+\/c\/(?!new(?:\/|$))[A-Za-z0-9_-]+$/.test(route(expectedUrl))||
        !Number.isInteger(count)||count<1||count>50)return null;
     const turns=new Map();
     for(const sel of ['[data-message-author-role]','[data-message-role]','[data-testid="user-message"]',
       '[data-testid="assistant-message"]','article[data-turn],section[data-turn]','[data-chatgpt-search-unit-key]','[data-testid^="conversation-turn-"]']){
       for(const node of all(sel)){
         const r=role(node),id=v2TurnId(node);
         if(!id||!["user","assistant"].includes(r)||turns.has(r+":"+id))continue;
         turns.set(r+":"+id,node);
       }
     }
     const ordered=[...turns.values()].sort((a,b)=>a===b?0:(a.compareDocumentPosition?.(b)&4)?-1:1);
     const running=observed().state==="BUSY"||busySeen;
     return {url:location.href,running,turns:ordered.slice(-count).map(n=>({
       role:role(n),text:(role(n)==="user"?userText(n):replyText(n)).slice(-2000)
     }))};
   };
   function manualReady(expectedUrl){
     return location.href===expectedUrl&&manualRoute(expectedUrl)&&observed().state==="IDLE"&&!busySeen;
   }
   // Same verified insertion and send-button path. Manual sends may start a fresh chat;
   // automated replies still require the original confirmed completion revision.
   function composerHasAttachment(e){
     const area=e.closest?.('form')||e.closest?.('[data-testid="composer"]')||document;
     return !!area.querySelector?.('[data-testid="attachment-preview"],[data-testid="file-preview"],[data-testid="upload-preview"],[data-testid="file-attachment"],[data-testid="remove-attachment"],input[type="file"][value]:not([value=""])');
   }
   function prepareMessage(expectedUrl,expectedRevision,text,manual,token="",replaceDraft=false){
     scan();
     if(typeof text!=="string"||!text.trim()||text.length>(manual?32000:4000)||
         !(manual?manualReady(expectedUrl):sameReply(expectedUrl,expectedRevision)))return "STALE";
     if(quick?.state==="WAIT"){
       // An interrupted native callback must not permanently lock the composer.
       // Expiry retires the transaction, never clicks again or clears its draft.
       if(Date.now()-quick.clickedAt>=12000)quick.state="UNCERTAIN";
       else return "PENDING";
     }
     const e=composer();
     if(!e)return "NO_COMPOSER";
     if(composerHasAttachment(e)||(!replaceDraft&&draft(e)))return "DRAFT_EXISTS";
     const replacing=replaceDraft&&!!draft(e);
     const msg=text.trim();
     const beforeUser=latestUser();
     let inserted=false;
     try{
       e.focus();
       if(e.tagName==="TEXTAREA"||e.tagName==="INPUT"){
         const proto=e.tagName==="TEXTAREA"?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
         Object.getOwnPropertyDescriptor(proto,"value").set.call(e,msg);
         e.dispatchEvent(new Event("input",{bubbles:true}));inserted=true;
       }else{
         // Replace only the current agent's editor selection, never page text.
         if(replacing){
           const selection=window.getSelection(),range=document.createRange();
           if(!selection)return "INSERT_FAILED";
           range.selectNodeContents(e);selection.removeAllRanges();selection.addRange(range);
         }
         inserted=document.execCommand("insertText",false,msg);
       }
     }catch(_){if(!manual||replacing)return "INSERT_FAILED";}
     const matched=nativeDraftMatches(e,msg);
     // Multiline ProseMirror paragraphs and a false execCommand result can
     // still contain the exact intended text. The commit rechecks it before clicking.
     if(!matched&&!inserted&&!draft(e))return "INSERT_FAILED";
     quick={url:expectedUrl,revision:expectedRevision,text:msg,state:"PREPARED",before:latestMessage(),manual,token,beforeUser,beforeUserId:userId(beforeUser),beforeUserText:userText(beforeUser),accepted:false,clickedAt:0,insertionPending:!matched};
     return "PREPARED";
   }
   window.__floatingQuickPrepare=(url,revision,text)=>prepareMessage(url,revision,text,false);
   window.__floatingNativePrepare=(url,text,token="")=>prepareMessage(url,0,text,true,token);
   // Native caller must additionally verify that this is a dedicated active
   // team worker, not the root or a normal chat. Never delete attachments.
   window.__floatingAgentPrepare=(url,text,token="")=>{
     if(!agentKey||agentScope!==hookScope()||!/^\/g\/[A-Za-z0-9_-]+(?:\/project|\/c\/[A-Za-z0-9_-]+)?$/.test(route(location.href))||
        typeof text!=="string"||!text.startsWith("[FB_TEAM_EVENT] ")||!text.split(/\s+/).includes("[FB_CAP:"+agentKey+"]")||agentFault())return "STALE";
     return prepareMessage(url,0,text,true,token,true);
   };
   window.__floatingTeamPrepare=(url,text,token,replaceDraft,header)=>{
     if(!agentKey||agentScope!==hookScope()||!/^\/g\/[A-Za-z0-9_-]+\/c\/(?!new(?:\/|$))[A-Za-z0-9_-]+$/.test(route(location.href))||
        !/^\[FB_TEAM_EVENT\] Delivery: [a-f0-9-]{36}$/.test(header||"")||
        typeof text!=="string"||!text.startsWith(header+"\n")||!text.split(/\s+/).includes("[FB_CAP:"+agentKey+"]")||agentFault())return "STALE";
     // Do not submit an already-visible transaction again.
     if(deliveryUser(header))return "STALE";
     const state=prepareMessage(url,0,text,true,token,replaceDraft===true);
     if(state==="PREPARED")quick.deliveryHeader=header;
     return state;
   };
   // Standalone coordinator receipts use the same tokenized insertion and
   // exact user-turn proof as team deliveries, not the legacy quick-reply lock.
   // Ordinary receipts carry no capability. One requested HELP receipt may carry the current grant; neither replaces drafts.
   window.__floatingReceiptPrepare=(url,rev,text,token,header,help=false,wakeStep=-1,wakeUser="")=>{
     if(!agentKey||agentScope!==hookScope()||!sameReply(url,rev)||!(help===true?url===location.href&&manualRoute(url):sameProjectChat(url,location.href))||
        !/^\[FB_TEAM_EVENT\] Delivery: [a-f0-9-]{36}$/.test(header||"")||
        typeof text!=="string"||!text.startsWith(header+"\n")||(help===true?!text.split(/\s+/).includes("[FB_CAP:"+agentKey+"]")||!replyText(latestMessage()).trimEnd().endsWith("Senden şunları istiyorum:\nKullanabileceğim istekleri bana göster.\nİsteklerim bu kadar."):text.includes("[FB_CAP:"))||
        !token||agentFault()||deliveryUser(header))return "STALE";
     const ev=agentEvidence(agentKey);
     const wakeReceipt=!help&&Number.isInteger(wakeStep)&&wakeStep>0&&!!wakeUser&&ev.continuation&&ev.wakeStep===wakeStep&&ev.id===wakeUser;
     if(ev.teamHeader||(!wakeReceipt&&(!ev.grant||ev.continuation)))return "STALE";
     const result=prepareMessage(url,0,text,true,token,false);
     if(result==="PREPARED")quick.deliveryHeader=header;
     return result;
   };
   window.__floatingNativeRelease=token=>{
     if(quick?.manual&&quick.token===token&&["WAIT","PREPARED"].includes(quick.state)){
       quick.state="UNCERTAIN";return true;
     }
     return false;
   };
   // Draft-only context transfer. No call to sendButton or quick commit.
   let contextPaste=null;
   function clearContextPaste(){if(contextPaste?.timer)clearTimeout(contextPaste.timer);contextPaste=null;}
   function emptyContextComposer(){
     if(observed().state!=="IDLE"||quick?.state==="WAIT")return null;
     const e=composer();if(!e)return null;
     const area=e.closest?.('form')||e.closest?.('[data-testid="composer"]')||document;
     if(draft(e)||area.querySelector?.('[data-testid="attachment-preview"],[data-testid="file-preview"],[data-testid="upload-preview"],[data-testid="file-attachment"],[data-testid="remove-attachment"],input[type="file"][value]:not([value=""])'))return null;
     return e;
   }
   window.__floatingContextPaste=(o)=>{
     if(!o||location.href!==o.url||typeof o.id!=="string")return "STALE";
     if(o.op==="abort"){if(contextPaste?.id===o.id)clearContextPaste();return "OK";}
     if(o.op==="begin"){
       const e=emptyContextComposer();
       if(!e)return "DRAFT_OR_BUSY";
       if(!Number.isInteger(o.total)||o.total<1||o.total>4*1024*1024)return "LIMIT";
       clearContextPaste();
       const job={id:o.id,url:o.url,total:o.total,size:0,chunks:[],editor:e,timer:0};
       job.timer=setTimeout(()=>{if(contextPaste===job)clearContextPaste();},120000);
       contextPaste=job;return "OK";
     }
     const job=contextPaste;
     if(!job||job.id!==o.id||job.url!==o.url)return "STALE";
     if(o.op==="chunk"){
       if(o.offset!==job.size||typeof o.text!=="string"||!o.text.length||o.text.length>16*1024||job.size+o.text.length>job.total)return "INVALID";
       job.chunks.push(o.text);job.size+=o.text.length;return "OK";
     }
     if(o.op!=="end"||job.size!==job.total)return "INVALID";
     const e=emptyContextComposer();if(e!==job.editor){clearContextPaste();return "DRAFT_OR_BUSY";}
     const msg=job.chunks.join("");clearContextPaste();
     try{
       e.focus();
       if(e.tagName==="TEXTAREA"||e.tagName==="INPUT"){
         const proto=e.tagName==="TEXTAREA"?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
         Object.getOwnPropertyDescriptor(proto,"value").set.call(e,msg);
         e.dispatchEvent(new Event("input",{bubbles:true}));
       }else if(!document.execCommand("insertText",false,msg))return "INSERT_FAILED";
     }catch(_){return "INSERT_FAILED";}
     return draft(e)===msg.trim()?"PASTED":"INSERT_FAILED";
   };
   window.__floatingQuickCommit=(token="")=>{
     if(!quick||quick.state!=="PREPARED"||(quick.manual&&quick.token!==token))return "STALE";
     scan();
     const e=composer();
     const currentUser=quick.manual?latestUser():null;
     const unchanged=!quick.manual||(userId(currentUser)===quick.beforeUserId&&userText(currentUser)===quick.beforeUserText);
     if(!(quick.manual?manualReady(quick.url):sameReply(quick.url,quick.revision))||!unchanged||!e||composerHasAttachment(e)){quick.state="FAILED";return "STALE";}
     const matched=nativeDraftMatches(e,quick.text);
     if(!matched){
       if(quick.insertionPending)return "WAIT_INSERT";
       quick.state="FAILED";return "STALE";
     }
     quick.insertionPending=false;
     const button=sendButton(e);
     if(!button)return "WAIT_BUTTON";
     quick.state="WAIT";quick.clickedAt=Date.now();
     try{dispatchVerifiedSend(e,button);}catch(_){quick.state="FAILED";return "CLICK_FAILED";}
     return "WAIT";
   };
   window.__floatingQuickStatus=(token="")=>{
     if(!quick||(quick.manual&&quick.token!==token))return "STALE";
     if(quick.state!=="WAIT")return quick.state;
     if(quick.manual){
       if(!manualDestination(quick.url,location.href))return "UNCERTAIN";
       const u=latestUser(),id=userId(u);
       const changed=!!u&&(id? id!==quick.beforeUserId : u!==quick.beforeUser&&userText(u)!==quick.beforeUserText);
       if(quick.deliveryHeader){
         // A receipt is a new real user turn with this attempt's unique first line.
         // Never use busy/empty alone for these deliveries. A draft is not a receipt.
         if(location.href===quick.url&&deliveryUser(quick.deliveryHeader)){quick.state="SENT";return "SENT";}
         return "WAIT";
       }
       if(changed&&nativeDraftMatches(messageBody(u)||u,quick.text)){quick.state="SENT";return "SENT";}
       // ChatGPT may virtualize or format the user message so exact DOM text
       // is unavailable. Accept the same busy + empty composer evidence as
       // the working quick-send path, but not if a different new user turn
       // is already identifiable.
       const editor=composer();
       if(!changed&&(quick.accepted||(observed().state==="BUSY"&&editor&&!draft(editor)))){
         quick.state="SENT";return "SENT";
       }
       return "WAIT";
     }
     if(location.href!==quick.url){quick.state="UNCERTAIN";return quick.state;}
     const e=composer(),m=latestMessage();
     const body=messageBody(m);
     if((m!==quick.before&&role(m)==="user"&&nativeDraftMatches(body||m,quick.text))||
       (observed().state==="BUSY"&&e&&!draft(e))){
       quick.state="SENT";return "SENT";
     }
     if(Date.now()-quick.clickedAt>=12000){quick.state="UNCERTAIN";return quick.state;}
     return "WAIT";
   };
   const start=()=>{new MutationObserver(records=>{window.__floatingChatTools?.markDirty(records);if(!timer)timer=setTimeout(()=>{timer=0;scan();},180);}).observe(document.documentElement,{subtree:true,childList:true,attributes:true,attributeFilter:["aria-label","title","data-testid","disabled","aria-busy","data-stream-active","data-is-streaming","data-turn","data-message-role","data-message-author-role"]});scan();setInterval(scan,2500);};
   if(document.documentElement)start();else document.addEventListener("DOMContentLoaded",start,{once:true});
 }
 let sequence=0,ackCounter=0;
 const pending=new Map();
 function acknowledge(key,ok){
   const waiter=pending.get(String(key));if(!waiter)return;
   pending.delete(String(key));clearTimeout(waiter.timeout);ok?waiter.resolve():waiter.reject(Error("transfer rejected"));
 }
 if(bridge())bridge().onmessage=e=>{const [key,ok]=String(e.data).split("|");acknowledge(key,ok==="1");};
 if(isChat)window.__floatingHistoryWake=(key,ok)=>acknowledge(key,ok===true);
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
 // Native one-shot clock avoids throttled JS timers in minimized WebViews.
 if(isChat)window.__floatingHistoryClock=(op,ticket,url,ms=0)=>{
   if(!["begin","wait","end"].includes(op)||location.href!==url||!ticket)return Promise.reject(Error("history clock invalid"));
   return send({kind:"history-"+op,ticket,url,ms:Math.ceil(ms)});
 };
 // Reuse the existing acknowledged bridge; never use Android clipboard or network.
 if(isChat)window.__floatingContextSend=async(ticket,url,text,alive=()=>true)=>{
   if(typeof text!=="string"||!text.length||text.length>4*1024*1024||location.href!==url||!alive())throw Error("context invalid");
   await send({kind:"context-begin",ticket,url,total:text.length});
   let offset=0;
   while(offset<text.length){
     if(location.href!==url||!alive())throw Error("context cancelled");
     let end=Math.min(text.length,offset+16*1024);
     if(end<text.length&&/[\uD800-\uDBFF]/.test(text[end-1]))end--;
     await send({kind:"context-chunk",ticket,url,offset,text:text.slice(offset,end)});offset=end;
   }
   if(location.href!==url||!alive())throw Error("context cancelled");
   await send({kind:"context-end",ticket,url});
 };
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
     if(held?.type?.split(";")[0].toLowerCase()==="model/gltf-binary"&&(!name||/^(?:download(?:\.bin)?)$/i.test(name)))name="model.glb";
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
       if(/\.(zip|7z|rar|mp4|webm|mov|mp3|wav|png|jpe?g|gif|webp|apk|pdf|glb|gltf|fbx|obj|stl)$/i.test(name||"")&&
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
     if(/\.(zip|7z|rar|mp4|webm|mov|mp3|wav|png|jpe?g|gif|webp|apk|pdf|glb|gltf|fbx|obj|stl)$/i.test(name||"")&&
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
 // Preserve an explicit name even when a delayed click is routed to the native listener.
 const recentNames=new Map();
 function rememberName(a){const url=a?.href,name=a?.download;if(!url||!name||url.length>8192)return;
   try{if(!(url.startsWith("blob:")||url.startsWith("data:")||new URL(url,location.href).origin===location.origin))return;}catch(_){return;}
   recentNames.delete(url);while(recentNames.size>=24)recentNames.delete(recentNames.keys().next().value);
   recentNames.set(url,{name:name.slice(0,240),at:Date.now()});
 }
 function handle(a){if(!bridge()||!a||!a.href)return false;const url=a.href;rememberName(a);
   if(url.startsWith("blob:")||url.startsWith("data:")||(a.hasAttribute("download")&&new URL(url,location.href).origin===location.origin)){
      transfer(url,a.download||"download.bin");return true;
   }return false;
 }
 document.addEventListener("click",e=>{const a=e.target?.closest?.("a");if(e.isTrusted&&handle(a)){e.preventDefault();}},true);
 const old=HTMLAnchorElement.prototype.click;
 HTMLAnchorElement.prototype.click=function(){rememberName(this);if(navigator.userActivation?.isActive&&handle(this))return;return old.call(this);};
 window.__floatingDownload=(url,name)=>{const remembered=recentNames.get(url);recentNames.delete(url);return transfer(url,remembered&&Date.now()-remembered.at<=120000?remembered.name:name);};
})();
