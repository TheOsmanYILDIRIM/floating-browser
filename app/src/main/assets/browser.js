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
   let completedSignature="",revision=0,quick=null;
   // Do not depend on one ChatGPT DOM generation. A stable message/turn ID
   // is preferred; a deterministic content identity is a conservative
   // fallback (identical ID-less turns cannot launch twice).
   function turnIdentity(user){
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
   let naturalBaseline=null,naturalSignature="",naturalCandidate="",naturalSince=0,naturalCompletedUser="";
   function scan(){
     if(url!==location.href){
       const changed=route(url)!==route(location.href);
       const destination=manualDestination(url,location.href);
       const sameTurn=busySeen&&destination;
       url=location.href;
       if(changed&&!sameTurn){busySeen=false;responseSeen=false;baseline="";completedSignature="";last="";naturalBaseline=null;naturalSignature="";naturalCandidate="";naturalCompletedUser="";cancelReady();}
     }
     const o=observed(),state=o.state;
     const naturalUser=turnIdentity(latestUser());
     if(naturalBaseline===null){naturalBaseline=naturalUser;naturalSignature=o.signature;}
     // Remember a real busy transition even if native polling misses the stop button.
     // A cleared composer and a new busy state after our one click are the same
     // acceptance evidence used by quick replies; no automatic retry.
     if(quick?.manual&&quick.state==="WAIT"&&manualDestination(quick.url,location.href)&&state==="BUSY"){
       const editor=composer();
       if(editor&&!draft(editor))quick.accepted=true;
     }
     if(state==="BUSY"){
       
       if(!busySeen){busySeen=true;responseSeen=false;completedSignature="";}
       if(o.signature&&o.signature!==baseline)responseSeen=true;
       cancelReady();publish("BUSY");return;
     }
     if(state==="ERROR"){naturalBaseline=naturalUser;naturalCompletedUser="";naturalCandidate="";busySeen=false;responseSeen=false;cancelReady();publish("ERROR");return;}
     if(state==="ACTION"){naturalBaseline=naturalUser;naturalCompletedUser="";naturalCandidate="";cancelReady();publish("ACTION");return;}
     if(busySeen&&o.signature&&o.signature!==baseline)responseSeen=true;
     const fallback=state==="UNKNOWN"&&responseSeen&&!!o.signature;
     if(busySeen&&(state==="IDLE"||fallback)){
       // Display-only observation of the existing stability window.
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
             if(completedSignature){
               revision++;
               const u=latestUser(),a=latestMessage(),id=turnIdentity(u);
               naturalCompletedUser=id&&u&&a&&role(a)==="assistant"&&(u.compareDocumentPosition?.(a)&4)?id:"";
               naturalBaseline=id;naturalSignature=completedSignature;
             }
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
     const naturalLast=structuredReplyText(pairedAssistant).trimEnd().split(/\r?\n/).at(-1)||"";
     const naturalReply=/^(?:[1-9][0-9]{0,3}) saniye sonra (?:tekrar kontrol edelim|bana tekrar yaz|tekrar yaz)\.$/.test(naturalLast)||/^(?:Görevimi tamamladım, sonuçları kaydettim\.|Görevimi tamamlayamadım, hatayı kaydettim\.|Devam etmek için kullanıcı onayı gerekiyor\.|Görevler hazır\. [1-3] ajanı başlat\.)$/.test(naturalLast);
     if(!busySeen&&(state==="IDLE"||state==="UNKNOWN")&&paired&&naturalReply&&naturalUser&&naturalUser!==naturalBaseline&&o.signature&&o.signature!==naturalSignature&&(o.terminal||state==="IDLE")){
       const candidate=naturalUser+":"+o.signature;
       if(naturalCandidate!==candidate){naturalCandidate=candidate;naturalSince=Date.now();}
       else if(Date.now()-naturalSince>=(o.terminal?1800:4500)){completedSignature=o.signature;baseline=o.signature;naturalSignature=o.signature;naturalCompletedUser=naturalUser;naturalBaseline=naturalUser;revision++;naturalCandidate="";publish("READY");return;}
       return;
     }
     naturalCandidate="";
     if(last==="READY"&&(state==="IDLE"||state==="UNKNOWN"))return;
     if(!busySeen&&state==="IDLE")baseline=o.signature;
     publish(state);
   }
   window.__floatingPhase=()=>{scan();return last||"UNKNOWN";};
   window.__floatingSnapshot=(mini=false,limited=false)=>{
     scan();
     let title=document.title||"ChatGPT";
     if(/^ChatGPT$/i.test(title.trim())){
       const active=Array.from(document.querySelectorAll('nav a[href],a[aria-current="page"][href]')).find(a=>route(a.href||"")===route(location.href));
       const label=(active?.innerText||"").trim();
       if(label)title=label;
     }
     try{window.__floatingChatTools?.cacheTick(mini,last||"UNKNOWN",limited);}catch(_){}
     return {phase:last||"UNKNOWN",title:title.slice(0,100),url:location.href,revision,online:typeof navigator==="undefined"||navigator.onLine!==false,fault:chatFault(),draftClear:manualRoute(location.href)&&composerDraftClear()};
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
   window.__floatingReadReply=()=>{
     scan();
     const e=latestMessage(),ev=responseEvidence();
     if(last!=="READY"||!completedSignature||ev.signature!==completedSignature||role(e)!=="assistant")return null;
     const text=structuredReplyText(e);
     if(!text)return null;
     const user=latestUser();
     const userMessageId=String(turnIdentity(user)||"").slice(0,128);
     const freshLoopTurn=!!userMessageId&&userMessageId===naturalCompletedUser;
     const naturalWake=userText(user)==="Floating Browser zamanlayıcısı: İstenen süre doldu. Önceki yetkili işi kontrol et.";
     return {url:location.href,revision,text:text.slice(0,32000),truncated:text.length>32000,attachments:mediaAttachments(e).map(a=>a.name),userMessageId,freshLoopTurn,naturalWake};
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
   function composerDraftClear(){
     const e=composer();
     if(!e)return chatFault()==="CONTEXT_LIMIT";
     const area=e.closest?.('form')||e.closest?.('[data-testid="composer"]')||document;
     return !draft(e)&&!area.querySelector?.('[data-testid="attachment-preview"],[data-testid="file-preview"],[data-testid="upload-preview"],[data-testid="file-attachment"],[data-testid="remove-attachment"],input[type="file"][value]:not([value=""])');
   }
   function chatFault(){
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
     const c=composer();
     return {schema:1,revision,phase:observed().state,replyLength:value.length,
       composerPresent:!!c,draftPresent:!!c&&!!draft(c),fault:chatFault(),nodes,truncated:clipped||stack.length>0||nodes.length>=limit};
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
     const policy=typeof o.policy==="string"&&o.policy.length<=16001?o.policy:o.prefix+"\u0000"+o.suffix;
     if(promptHook?.scope===o.scope&&promptHook.prefix===o.prefix&&promptHook.suffix===o.suffix&&promptHook.policy===policy)return true;
     promptHook=o.prefix||o.suffix?{scope:o.scope,prefix:o.prefix,suffix:o.suffix,policy}:null;
     return true;
   };
   const currentHook=()=>promptHook?.scope===hookScope()?promptHook:null;
   const sameHookAuthority=(a,b)=>!!a&&!!b&&a.scope===b.scope&&a.policy===b.policy;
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
   // Preserve source soft breaks in ordinary Markdown paragraphs. innerText
   // collapses them into spaces in Chromium, hiding the command envelope.
   // Preserve code/quote boundaries so examples never gain command authority.
   function structuredReplyText(e){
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
   function manualReady(expectedUrl){
     return location.href===expectedUrl&&manualRoute(expectedUrl)&&observed().state==="IDLE"&&!busySeen;
   }
   // Same verified insertion and send-button path. Manual sends may start a fresh chat;
   // automated replies still require the original confirmed completion revision.
   function composerHasAttachment(e){
     const area=e.closest?.('form')||e.closest?.('[data-testid="composer"]')||document;
     return !!area.querySelector?.('[data-testid="attachment-preview"],[data-testid="file-preview"],[data-testid="upload-preview"],[data-testid="file-attachment"],[data-testid="remove-attachment"],input[type="file"][value]:not([value=""])');
   }
   function prepareMessage(expectedUrl,expectedRevision,text,manual,token=""){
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
     if(composerHasAttachment(e)||draft(e))return "DRAFT_EXISTS";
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
         inserted=document.execCommand("insertText",false,msg);
       }
     }catch(_){if(!manual)return "INSERT_FAILED";}
     const matched=nativeDraftMatches(e,msg);
     // Multiline ProseMirror paragraphs and a false execCommand result can
     // still contain the exact intended text. The commit rechecks it before clicking.
     if(!matched&&!inserted&&!draft(e))return "INSERT_FAILED";
     quick={url:expectedUrl,revision:expectedRevision,text:msg,state:"PREPARED",before:latestMessage(),manual,token,beforeUser,beforeUserId:userId(beforeUser),beforeUserText:userText(beforeUser),accepted:false,clickedAt:0,insertionPending:!matched};
     return "PREPARED";
   }
   window.__floatingQuickPrepare=(url,revision,text)=>prepareMessage(url,revision,text,false);
   window.__floatingNativePrepare=(url,text,token="")=>prepareMessage(url,0,text,true,token);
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
