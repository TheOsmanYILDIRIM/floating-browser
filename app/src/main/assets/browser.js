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
   const visible=e=>!!e&&e.getClientRects().length>0;
   const route=u=>u.replace(/^https?:\/\/[^/]+/,"").split(/[?#]/)[0].replace(/\/$/,"")||"/";
   const all=sel=>Array.from(document.querySelectorAll(sel)).filter(visible);
   function responseEvidence(){
     const messages=all('[data-message-author-role]');
     const e=messages[messages.length-1];
     if(!e||e.getAttribute?.("data-message-author-role")!=="assistant")return {signature:"",terminal:false};
     const txt=(e.textContent||"").trim();
     const signature=txt.length?String(e.getAttribute?.("data-message-id")||"")+":"+txt.length+":"+txt.slice(-64):"";
     const turn=e.closest?.('[data-testid^="conversation-turn-"],article,[data-turn-id]')||e.parentElement||e;
     const terminal=!!turn.querySelector?.('[data-testid="copy-turn-action-button"],[data-testid="good-response-turn-action-button"],[data-testid="bad-response-turn-action-button"],[data-testid="regenerate-turn-action-button"],button[aria-label="Copy response"],button[aria-label="Yanıtı kopyala"]');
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
   function publish(state){if(last!==state){last=state;post({kind:"phase",value:state,url:location.href});}}
   function cancelReady(){if(readyTimer)clearTimeout(readyTimer);readyTimer=0;readySignature="";}
   function scan(){
     if(url!==location.href){
       const changed=route(url)!==route(location.href);
       const sameTurn=busySeen&&(route(url)==="/"||(!/\/c\//.test(route(url))&&/\/c\//.test(route(location.href))));
       url=location.href;
       if(changed&&!sameTurn){busySeen=false;responseSeen=false;baseline="";last="";cancelReady();}
     }
     const o=observed(),state=o.state;
     if(state==="BUSY"){
       if(!busySeen){busySeen=true;responseSeen=false;}
       if(o.signature&&o.signature!==baseline)responseSeen=true;
       cancelReady();publish("BUSY");return;
     }
     if(state==="ERROR"){busySeen=false;responseSeen=false;cancelReady();publish("ERROR");return;}
     if(state==="ACTION"){cancelReady();publish("ACTION");return;}
     if(busySeen&&o.signature&&o.signature!==baseline)responseSeen=true;
     const fallback=state==="UNKNOWN"&&responseSeen&&!!o.signature;
     if(busySeen&&(state==="IDLE"||fallback)){
       const fingerprint=state+":"+o.signature+":"+o.terminal;
       if(readyTimer&&readySignature!==fingerprint)cancelReady();
       if(!readyTimer){
         readySignature=fingerprint;
         readyTimer=setTimeout(()=>{
           readyTimer=0;readySignature="";
           const next=observed();
           const valid=next.state==="IDLE"||(next.state==="UNKNOWN"&&responseSeen&&!!next.signature);
           if(route(url)===route(location.href)&&busySeen&&valid&&next.signature===o.signature&&next.state===state){
             busySeen=false;responseSeen=false;baseline=next.signature;publish("READY");
           }else scan();
         },state==="IDLE"||o.terminal?1800:4500);
       }
       return;
     }
     cancelReady();
     if(last==="READY"&&(state==="IDLE"||state==="UNKNOWN"))return;
     if(!busySeen&&state==="IDLE")baseline=o.signature;
     publish(state);
   }
   window.__floatingPhase=()=>{scan();return last||"UNKNOWN";};
   window.__floatingSnapshot=()=>{
     scan();
     let title=document.title||"ChatGPT";
     if(/^ChatGPT$/i.test(title.trim())){
       const active=Array.from(document.querySelectorAll('nav a[href],a[aria-current="page"][href]')).find(a=>route(a.href||"")===route(location.href));
       const label=(active?.innerText||"").trim();
       if(label)title=label;
     }
     return {phase:last||"UNKNOWN",title:title.slice(0,100),url:location.href};
   };
   const start=()=>{new MutationObserver(()=>{if(!timer)timer=setTimeout(()=>{timer=0;scan();},180);}).observe(document.documentElement,{subtree:true,childList:true,attributes:true,attributeFilter:["aria-label","title","data-testid","disabled","aria-busy","data-stream-active","data-is-streaming"]});scan();setInterval(scan,2500);};
   if(document.documentElement)start();else document.addEventListener("DOMContentLoaded",start,{once:true});
 }
 let sequence=0,ackCounter=0;
 const pending=new Map();
 if(bridge())bridge().onmessage=e=>{const [key,ok]=String(e.data).split("|");const waiter=pending.get(key);if(waiter){pending.delete(key);clearTimeout(waiter.timeout);ok==="1"?waiter.resolve():waiter.reject(Error("transfer rejected"));}};
 const send=o=>new Promise((resolve,reject)=>{const ack=String(++ackCounter);const timeout=setTimeout(()=>{pending.delete(ack);reject(Error("transfer timeout"));},15000);pending.set(ack,{resolve,reject,timeout});post({...o,ack});});
 async function transfer(url,name){
   const id=Date.now()+"-"+(++sequence);
   try{
     const target=new URL(url,location.href);
     if(target.protocol!=="blob:"&&target.protocol!=="data:"&&target.origin!==location.origin)throw Error("cross-origin");
     const response=await fetch(url,{credentials:"same-origin"});
     if(!response.ok)throw Error("HTTP "+response.status);
     if(response.redirected&&new URL(response.url).origin!==location.origin)throw Error("cross-origin redirect");
     const mime=response.headers.get("content-type")||"application/octet-stream";
     await send({kind:"begin",id,name:name||"download.bin",mime});
     const reader=response.body.getReader();
     while(true){const {value,done}=await reader.read();if(done)break;
       for(let i=0;i<value.length;i+=32768){let chunk=value.subarray(i,i+32768),s="";for(let j=0;j<chunk.length;j++)s+=String.fromCharCode(chunk[j]);await send({kind:"chunk",id,data:btoa(s)});}
     }
     await send({kind:"end",id});
   }catch(e){post({kind:"abort",id});}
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
