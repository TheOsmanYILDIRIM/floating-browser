(()=> {
 if(window.__floatingBrowserInstalled)return;window.__floatingBrowserInstalled=true;
 const bridge=()=>window.FloatingBridge;
 const post=o=>{if(bridge())bridge().postMessage(JSON.stringify(o));};
 const isChat=location.hostname==="chatgpt.com"||location.hostname==="chat.openai.com";
 if(isChat){
   let busySeen=false,last="",url=location.href,timer=0,readyTimer=0;
   const visible=e=>!!e&&e.getClientRects().length>0;
   function scan(){
     if(url!==location.href){url=location.href;busySeen=false;last="";clearTimeout(readyTimer);}
     const all=sel=>Array.from(document.querySelectorAll(sel)).filter(visible);
     const busy=all('[data-testid="stop-button"],button[aria-label="Stop generating"],button[aria-label="Stop streaming"],button[aria-label="Üretimi durdur"]').length>0;
     const alert=all('[role="alert"]').some(e=>/network error|something went wrong|error generating|bağlantı hatası|bir hata oluştu/i.test(e.innerText||""));
     const action=all('button').some(e=>/^(allow|approve|confirm|izin ver|onayla)$/i.test((e.innerText||"").trim())&&!!e.closest('[role="dialog"]'));
     const composer=all('#prompt-textarea,[data-testid="send-button"],[contenteditable="true"][role="textbox"]').length>0;
     let state=alert?"ERROR":action?"ACTION":busy?"BUSY":composer?"IDLE":"UNKNOWN";
     if(busy){busySeen=true;clearTimeout(readyTimer);readyTimer=0;}
     if(state==="IDLE"&&busySeen){if(!readyTimer)readyTimer=setTimeout(()=>{readyTimer=0;busySeen=false;last="READY";post({kind:"phase",value:"READY"});},1800);return;}
     if(state!=="IDLE"&&readyTimer){clearTimeout(readyTimer);readyTimer=0;}
     if(last==="READY"&&state==="IDLE")return;
     if(last!==state){last=state;post({kind:"phase",value:state});}
   }
   const start=()=>{new MutationObserver(()=>{clearTimeout(timer);timer=setTimeout(scan,180);}).observe(document.documentElement,{subtree:true,childList:true,attributes:true,attributeFilter:["aria-label","data-testid","disabled","class"]});scan();setInterval(scan,2500);};
   if(document.documentElement)start();else document.addEventListener("DOMContentLoaded",start,{once:true});
 }
 let sequence=0;
 async function transfer(url,name){
   const id=Date.now()+"-"+(++sequence);
   try{
     const target=new URL(url,location.href);
     if(target.protocol!=="blob:"&&target.protocol!=="data:"&&target.origin!==location.origin)throw Error("cross-origin");
     const response=await fetch(url,{credentials:"same-origin"});
     if(!response.ok)throw Error("HTTP "+response.status);
     const mime=response.headers.get("content-type")||"application/octet-stream";
     post({kind:"begin",id,name:name||"download.bin",mime});
     const reader=response.body.getReader();
     while(true){const {value,done}=await reader.read();if(done)break;
       for(let i=0;i<value.length;i+=32768){let chunk=value.subarray(i,i+32768),s="";for(let j=0;j<chunk.length;j++)s+=String.fromCharCode(chunk[j]);post({kind:"chunk",id,data:btoa(s)});}
     }
     post({kind:"end",id});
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
