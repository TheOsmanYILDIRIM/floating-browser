(()=> {
 if(window!==window.top||window.__floatingBrowserInstalled)return;window.__floatingBrowserInstalled=true;
 const bridge=()=>window.FloatingBridge;
 const post=o=>{if(bridge())bridge().postMessage(JSON.stringify(o));};
 const isChat=location.hostname==="chatgpt.com"||location.hostname==="chat.openai.com";
 if(isChat){
   let busySeen=false,last="",url=location.href,timer=0,readyTimer=0;
   const visible=e=>!!e&&e.getClientRects().length>0;
   function observed(){
     const all=sel=>Array.from(document.querySelectorAll(sel)).filter(visible);
     const labels=e=>[e.getAttribute?.("aria-label"),e.getAttribute?.("title"),e.getAttribute?.("data-testid"),e.innerText].filter(Boolean).join(" ");
     const stop=all('[data-testid="stop-button"],[data-testid="stop-generating-button"],button[aria-label="Stop generating"],button[aria-label="Stop streaming"],button[aria-label="Stop responding"],button[aria-label="Üretimi durdur"],button[aria-label="Yanıtı durdur"]').length>0;
     const composerButtons=all('#composer-submit-button,form[data-chatgpt-composer] button,[data-testid="composer-submit-button"],button[aria-label*="Stop" i],button[aria-label*="durdur" i]');
     const busy=stop||composerButtons.some(e=>/stop[- ](?:button|generating|streaming|responding|response)|(?:^|\s)stop(?:$|\s)|(?:yanıtı|üretimi|oluşturmayı|yanıt vermeyi) durdur|^durdur$/i.test(labels(e)))||
       all('[data-stream-active="true"],[data-is-streaming="true"],[data-message-author-role="assistant"][aria-busy="true"],[data-chatgpt-search-unit-key$=":assistant"][aria-busy="true"]').length>0;
     const alert=all('[role="alert"]').some(e=>/network error|something went wrong|error generating|bağlantı hatası|bir hata oluştu/i.test(e.innerText||""));
     const action=all('[role="dialog"] button').some(e=>/^(allow|approve|confirm|izin ver|onayla)$/i.test((e.innerText||"").trim()));
     const composer=all('#prompt-textarea,[data-testid="send-button"],[contenteditable="true"][role="textbox"],#composer-submit-button,form[data-chatgpt-composer] [contenteditable="true"],[contenteditable="true"].ProseMirror,button[aria-label="Send message"],button[aria-label="Send prompt"]').length>0;
     return alert?"ERROR":action?"ACTION":busy?"BUSY":composer?"IDLE":"UNKNOWN";
   }
   function publish(state){if(last!==state){last=state;post({kind:"phase",value:state,url:location.href});}}
   function scan(){
     if(url!==location.href){
       // The first message creates /c/... while it is already generating.
       const sameTurn=busySeen&&url.replace(/^https?:\/\/[^/]+/,"").split("?")[0]==="/"&&/^\/c\//.test(location.pathname||location.href.replace(/^https?:\/\/[^/]+/,""));
       url=location.href;busySeen=sameTurn;last="";clearTimeout(readyTimer);readyTimer=0;
     }
     const state=observed();
     if(state==="BUSY"){busySeen=true;}
     if(state==="ERROR"){busySeen=false;}
     if(state!=="IDLE"&&readyTimer){clearTimeout(readyTimer);readyTimer=0;}
     if(state==="IDLE"&&busySeen){
       if(!readyTimer)readyTimer=setTimeout(()=>{
         readyTimer=0;
         if(url===location.href&&observed()==="IDLE"&&busySeen){busySeen=false;publish("READY");}
         else scan();
       },1800);
       return;
     }
     if(last==="READY"&&state==="IDLE")return;
     publish(state);
   }
   window.__floatingPhase=()=>{scan();return last||"UNKNOWN";};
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
