/* Manual local conversation tools: no external requests or observers. */
(function(){
"use strict";
const stop=new Set("ve veya ile için bir bu şu o da de ki ama ancak gibi olarak olan oldu olmak daha çok en her ise ben sen biz siz onlar var yok the a an and or of to in is are be for with on that this it as at from by".split(" "));
function words(s){return (s.toLocaleLowerCase("tr").match(/[\p{L}\p{N}_]+/gu)||[]).filter(w=>w.length>1&&!stop.has(w));}
function estimate(s){return Math.ceil(new TextEncoder().encode(s).length/4);}
function raw(turns){return turns.map(t=>(t.role==="user"?"Kullanıcı":"Asistan")+":\n"+t.text).join("\n\n");}
const critical=/(?:https?:\/\/|sandbox:\/|(?:^|\s)[\w.-]+\/[\w./-]+|\b[0-9a-f]{7,40}\b|\b\d+(?:[.,]\d+)?\s*(?:%|px|dp|ms|mb|gb|fps)|\x60|(?:^|\n)\s*[-*|]|(?:^|[^\p{L}])(?:değil|değildir|yapma|yasak|hata|başarısız|engellendi|not|never|failed|error|must|commit|sha|karar|onay|sonraki|next)(?:$|[^\p{L}]))/iu;
function compact(turns){
  const rows=[];turns.forEach((t,i)=>{
    if(t.role==="user"||i>=turns.length-4){rows.push({i,text:t.text,keep:true});return;}
    // Keep fenced code in its entirety, as well as lists and technical paragraphs.
    if(t.hasCode||/\x60{3}/.test(t.text)){rows.push({i,text:t.text,keep:true});return;}
    for(const part of t.text.split(/\n\s*\n/)){
      const text=part.trim();if(!text)continue;
      if(critical.test(text)||text.length<=650){rows.push({i,text,keep:critical.test(text)});continue;}
      // A large uninterrupted prose block should not be lost just because it exceeds the budget.
      const sentences=typeof Intl.Segmenter==="function"?Array.from(new Intl.Segmenter("tr",{granularity:"sentence"}).segment(text),v=>v.segment):text.split(/(?<=[.!?…])\s+/u);
      let chunk="";for(const sentence of sentences){if(chunk&&chunk.length+sentence.length>650){rows.push({i,text:chunk.trim(),keep:false});chunk="";}chunk+=sentence+" ";}
      if(chunk.trim())rows.push({i,text:chunk.trim(),keep:false});
    }
  });
  const optional=rows.filter(x=>!x.keep),mandatory=rows.filter(x=>x.keep);
  const size=optional.reduce((n,x)=>n+x.text.length,0);
  if(size<1200)return raw(turns);
  const candidates=optional.length<=240?optional:optional.filter((_,i)=>Math.floor(i*240/optional.length)!==Math.floor((i-1)*240/optional.length)).slice(0,240);
  const n=candidates.length,bags=candidates.map(x=>words(x.text.slice(0,12000))),df=new Map();
  for(const bag of bags)for(const w of new Set(bag))df.set(w,(df.get(w)||0)+1);
  function vector(bag){const counts=new Map();for(const w of bag)counts.set(w,(counts.get(w)||0)+1);let sq=0;
    for(const [w,c] of counts){const v=(1+Math.log(c))*(1+Math.log((n+1)/((df.get(w)||0)+1)));counts.set(w,v);sq+=v*v;}
    const norm=Math.sqrt(sq)||1;for(const [w,v] of counts)counts.set(w,v/norm);return counts;}
  function sim(a,b){let s=0;if(a.size>b.size)[a,b]=[b,a];for(const [w,v] of a)s+=v*(b.get(w)||0);return Math.min(1,s);}
  const vs=bags.map(vector),graph=vs.map((v,i)=>Float64Array.from(vs.map((w,j)=>i===j?0:sim(v,w))));
  const degree=graph.map(r=>r.reduce((a,b)=>a+b,0));let rank=Array(n).fill(1/n);
  for(let k=0;k<16;k++){const next=Array(n).fill(.15/n);let dangling=0;
    for(let j=0;j<n;j++){if(!degree[j]){dangling+=rank[j];continue;}for(let i=0;i<n;i++)next[i]+=.85*rank[j]*graph[j][i]/degree[j];}
    rank=next.map(v=>v+.85*dangling/n);}
  const top=Math.max(...rank,1/n),selected=new Set(),redundancy=new Float64Array(n);
  const protectedVectors=mandatory.slice(-100).map(x=>vector(words(x.text.slice(0,12000))));
  for(let i=0;i<n;i++)for(const v of protectedVectors)redundancy[i]=Math.max(redundancy[i],sim(vs[i],v));
  let used=0;const budget=Math.ceil(size*.40);
  while(selected.size<n){let best=-1,score=-Infinity;
    for(let i=0;i<n;i++){if(selected.has(i)||used+candidates[i].text.length>budget)continue;
      const relevance=.82*rank[i]/top+.18*(candidates[i].i/Math.max(1,turns.length-1));
      const v=.7*relevance-.3*redundancy[i];if(v>score){score=v;best=i;}}
    if(best<0)break;selected.add(best);candidates[best].keep=true;used+=candidates[best].text.length;
    for(let i=0;i<n;i++)redundancy[i]=Math.max(redundancy[i],graph[best][i]);}
  const grouped=Array.from({length:turns.length},()=>[]);for(const row of rows)if(row.keep)grouped[row.i].push(row.text);
  return raw(turns.map((t,i)=>({role:t.role,text:grouped[i].join("\n\n")})).filter(t=>t.text));
}
if(typeof module==="object"&&module.exports){module.exports={words,raw,compact,estimate};return;}
if(window!==window.top||window.__floatingChatTools||!["chatgpt.com","chat.openai.com"].includes(location.hostname))return;
let panel=null,route="",generation=0,galleryTicket="";
const role=e=>e.getAttribute("data-message-author-role")||e.getAttribute("data-message-role")||e.getAttribute("data-turn")||({"assistant-message":"assistant","user-message":"user"})[e.getAttribute("data-testid")]||e.querySelector("h4[data-conversation-role]")?.getAttribute("data-conversation-role");
function turns(includeText=true){
  for(const sel of ['[data-message-author-role]','[data-message-role]','[data-testid="assistant-message"],[data-testid="user-message"]','article[data-turn],section[data-turn]','[data-chatgpt-search-unit-key]']){
    const list=Array.from(document.querySelectorAll(sel)).filter(e=>["user","assistant"].includes(role(e)));
    if(list.length)return list.filter(e=>!e.parentElement?.closest(sel)||role(e.parentElement.closest(sel))!==role(e)).map(e=>({el:e,role:role(e),text:includeText?(e.querySelector('[data-markdown-text-style],.markdown,[data-bubble-text]')||e).innerText?.trim()||"":"",hasCode:includeText&&!!e.querySelector("pre")}));
  }return [];
}
function el(tag,text,cls){const e=document.createElement(tag);if(text!=null)e.textContent=text;if(cls)e.className=cls;return e;}
function button(label,action,cls){const b=el("button",label,cls);b.type="button";b.addEventListener("click",e=>{if(!e.isTrusted)return;if(location.href!==route){close();return;}action();});return b;}
function close(){generation++;panel?.remove();panel=null;}
async function copy(text,status,area){try{await navigator.clipboard.writeText(text);status.textContent="Kopyalandı";return;}catch(_){}
  const node=area||el("textarea");if(!area){node.value=text;status.after(node);}node.focus();node.select();try{if(document.execCommand("copy")){status.textContent="Kopyalandı";if(!area)node.remove();return;}}catch(_){}status.textContent="Metin seçildi; Android kopyalama menüsünü kullan.";
}
function shell(title,subtitle){
  close();route=location.href;panel=el("div");panel.style.cssText="position:fixed;inset:0;z-index:2147483647;isolation:isolate";const root=panel.attachShadow({mode:"closed"});
  const style=el("style",":host{color-scheme:dark} *{box-sizing:border-box} .sheet{position:absolute;inset:0;background:#101217;color:#f1f2f6;display:flex;flex-direction:column;padding:14px;gap:12px;font:14px/1.45 system-ui,sans-serif;overflow:hidden} header{display:flex;align-items:center;justify-content:space-between;gap:8px} h2{font-size:20px;margin:0;font-weight:650;letter-spacing:-.3px} small,.muted{color:#a5acbb;font-size:12px} button{font:inherit;color:#e9eaf0;background:#222733;border:1px solid #343c4b;border-radius:12px;padding:9px 12px;min-height:42px;cursor:pointer} button.primary{background:#c8d9ff;color:#17233b;border-color:transparent;font-weight:650} button:focus-visible{outline:2px solid #a5bdff} .row{display:flex;align-items:center;gap:8px;flex-wrap:wrap} .row button{flex:1} .stat{padding:12px;background:#1a1e28;border:1px solid #2c3240;border-radius:14px;white-space:pre-line} textarea{background:#181c25;color:#f1f2f6;border:1px solid #343c4b;border-radius:14px;padding:12px;font:13px/1.5 system-ui,sans-serif;resize:none;flex:1;min-height:80px;width:100%} .scroll{flex:1;min-height:0;overflow:auto;overscroll-behavior:contain}.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(130px,1fr));gap:10px}.card{min-width:0;background:#1a1e28;border:1px solid #2b3240;border-radius:14px;padding:9px;display:flex;flex-direction:column;gap:7px}.card canvas{width:100%;height:110px;object-fit:contain;background:#12151c;border-radius:8px}.name{font-size:12px;overflow-wrap:anywhere}.card button{font-size:12px;padding:6px;min-height:34px}.empty{padding:20px;color:#a5acbb;text-align:center}.status{min-height:18px;overflow-wrap:anywhere;font-size:12px;color:#b8c8e9} [hidden]{display:none!important}");
  const sheet=el("section",null,"sheet"),head=el("header"),titles=el("div");titles.append(el("h2",title),el("small",subtitle));head.append(titles,button("Kapat",close));sheet.append(head);root.append(style,sheet);document.documentElement.append(panel);return sheet;
}
function openCompact(){
  const source=turns().filter(t=>t.text).map(({role,text,hasCode})=>({role,text,hasCode}));
  const sheet=shell("Sohbeti aktar","Yalnız bu sayfaya yüklenmiş mesajlar • Yerel işlem");
  const controls=el("div",null,"row"),stats=el("div",null,"stat"),area=el("textarea"),status=el("div",null,"status");
  area.readOnly=true;const full=raw(source);let short=null,mode="raw";
  const fmt=text=>text.length.toLocaleString("tr-TR")+" karakter · ~"+estimate(text).toLocaleString("tr-TR")+" token";
  const update=()=>{area.value=mode==="raw"?full:short;stats.textContent=source.length+" yüklü mesaj\nHam: "+fmt(full)+"\nCompact: "+(short===null?"Hesaplanıyor…":fmt(short)+" · %"+(full.length?Math.round((1-short.length/full.length)*100):0)+" azaltma")+"\nToken sayıları yaklaşık";a.className=mode==="raw"?"primary":"";b.className=mode==="compact"?"primary":"";};
  const a=button("Ham",()=>{mode="raw";update();}),b=button("Compact",()=>{if(short!==null){mode="compact";update();}});
  b.disabled=true;controls.append(a,b);sheet.append(controls,stats,area,status,button("Metni kopyala",()=>copy(area.value,status,area),"primary"));update();
  const current=generation;
  setTimeout(()=>{if(current!==generation)return;try{short=compact(source);b.disabled=false;update();}catch(_){status.textContent="Compact hesaplanamadı; ham metin kullanılabilir.";stats.textContent="Ham: "+fmt(full)+"\nCompact: kullanılamıyor";}},0);
  if(!source.length)status.textContent="Yüklenmiş sohbet mesajı bulunamadı.";
}
function fileName(node,url,index){
  const explicit=node.getAttribute("download")||node.getAttribute("alt")||node.getAttribute("aria-label")||node.getAttribute("title")||"";
  if(explicit.trim())return {label:explicit.trim().slice(0,200),known:/\.[a-z0-9]{2,8}$/i.test(explicit.trim())};
  if(node.tagName==="A"||node.tagName==="BUTTON"){const text=node.innerText?.trim();if(text)return {label:text.slice(0,200),known:/\.[a-z0-9]{2,8}$/i.test(text)};}
  try{const path=decodeURIComponent(new URL(url,location.href).pathname.split("/").pop());if(/\.[a-z0-9]{2,8}$/i.test(path))return {label:path.slice(0,200),known:true};}catch(_){}
  return {label:(node.tagName==="VIDEO"?"Video":node.tagName==="IMG"?"Görsel":"Bağlantı")+" "+(index+1),known:false};
}
function items(source){
  const out=[],seen=new Set();
  for(const t of source)for(const node of t.el.querySelectorAll("img,video,a[href],button")){
    const tag=node.tagName;let kind,url="";
    if(tag==="IMG"){if(!node.complete||!node.naturalWidth||!node.naturalHeight)continue;kind="image";url=node.currentSrc||node.src;}
    else if(tag==="VIDEO"){kind="video";url=node.currentSrc||node.src||"";}
    else if(tag==="BUTTON"){if(!/\.[a-z0-9]{2,8}$/i.test((node.innerText||"").trim()))continue;kind="file";}
    else{url=node.getAttribute("href")||"";if(!/^(https?:|sandbox:|blob:|\/)/i.test(url))continue;kind=node.hasAttribute("download")||/^sandbox:/i.test(url)||/\.(zip|apk|pdf|docx?|xlsx?|pptx?|csv|txt|json|py|mp4|gif|png|jpe?g|webp)(?:[?#]|$)/i.test(url)?"file":"link";}
    const name=fileName(node,url,out.length),key=url?kind+"|"+url:kind+"|"+name.label;
    if(seen.has(key))continue;seen.add(key);out.push({node,kind,url,...name});
  }return out;
}
function pixels(item,maxSide,maxPixels){
  const n=item.node,w=item.kind==="image"?n.naturalWidth:n.videoWidth,h=item.kind==="image"?n.naturalHeight:n.videoHeight;
  if(!w||!h||(item.kind==="video"&&n.readyState<2)||!n.isConnected)return null;
  const scale=Math.min(1,maxSide/Math.max(w,h),Math.sqrt(maxPixels/(w*h)));
  const canvas=el("canvas");canvas.width=Math.max(1,Math.round(w*scale));canvas.height=Math.max(1,Math.round(h*scale));
  try{canvas.getContext("2d").drawImage(n,0,0,canvas.width,canvas.height);return canvas;}catch(_){return null;}
}
function localName(item){return item.label.replace(/\.[a-z0-9]{2,8}$/i,"").replace(/[^\p{L}\p{N}._ -]/gu,"_").slice(0,100)||"gorsel";}
function visibleFallback(item){
  const image=pixels(item,1600,1600*1600);if(!image)return;
  const sheet=shell("Görsel önizlemesi","CORS kısıtlı • Yalnız ekrandaki pikseller kaydedilecek");
  const stage=el("div");stage.style.cssText="flex:1;min-height:0;display:flex;align-items:center;justify-content:center;overflow:hidden";
  image.style.cssText="max-width:100%;max-height:100%;width:auto;height:auto;object-fit:contain;display:block";stage.append(image);
  const status=el("div","Tam çözünürlük yeniden indirilmeyecek.","status");
  const save=button("Ekrandaki görüntüyü kaydet",()=>{
    const r=image.getBoundingClientRect(),v=window.visualViewport,w=v?.width||innerWidth,h=v?.height||innerHeight,x=v?.offsetLeft||0,y=v?.offsetTop||0;
    if(!window.FloatingBridge||!galleryTicket||!w||!h||!r.width||!r.height){status.textContent="Ekran görüntüsü köprüsü kullanılamıyor.";return;}
    const left=(r.left-x)/w,top=(r.top-y)/h,right=(r.right-x)/w,bottom=(r.bottom-y)/h;
    if(left<-.002||top<-.002||right>1.002||bottom>1.002){status.textContent="Görselin tamamı ekranda değil.";return;}
    window.FloatingBridge.postMessage(JSON.stringify({kind:"gallery-visible",ticket:galleryTicket,url:location.href,name:localName(item)+"-ekran.png",left:Math.max(0,left),top:Math.max(0,top),right:Math.min(1,right),bottom:Math.min(1,bottom)}));
    status.textContent="Ekran pikselleri kaydediliyor; sonucu İndirmeler bölümünde görebilirsin.";
  },"primary");
  sheet.append(stage,status,save,button("Galeriye dön",openGallery));
}
function savePixels(item,status){
  const canvas=pixels(item,4096,8*1024*1024);if(!canvas){status.textContent="Görsel artık bellekte değil.";return;}
  const current=generation;try{canvas.toBlob(blob=>{
    if(current!==generation||location.href!==route)return;
    if(!blob){status.textContent="Tarayıcı mevcut pikselleri dışarı aktaramadı.";return;}
    if(typeof window.__floatingDownload!=="function"){status.textContent="İndirme köprüsü kullanılamıyor.";return;}
    const url=URL.createObjectURL(blob),name=localName(item);
    try{window.__floatingDownload(url,name+"-goruntu.png");status.textContent="Mevcut pikseller kaydediliyor · "+canvas.width+"×"+canvas.height;}
    finally{URL.revokeObjectURL(url);}
  },"image/png");}catch(_){visibleFallback(item);}
}
function openGallery(){
  const source=turns(false),entries=items(source),sheet=shell("Sohbet galerisi","Yüklü içerik • Önizlemeler için yeni ağ isteği yok");
  const filters=el("div",null,"row"),scroll=el("div",null,"scroll"),grid=el("div",null,"grid"),status=el("div",null,"status"),more=button("Daha fazla",()=>{limit+=24;render();});
  let type="all",limit=24;const tabs=[["all","Tümü"],["image","Resim"],["video","Video"],["file","Dosya"],["link","Link"]];
  function render(){grid.replaceChildren();const matching=entries.filter(x=>type==="all"||x.kind===type);
    for(const item of matching.slice(0,limit)){
      const card=el("div",null,"card");if(item.kind==="image"||item.kind==="video"){const thumb=pixels(item,320,320*320);if(thumb)card.append(thumb);}
      card.append(el("div",item.label,"name"),el("small",({image:"Resim",video:"Video",file:"Dosya",link:"Bağlantı"})[item.kind]));
      card.append(button("Sohbette göster",()=>{close();item.node.scrollIntoView({block:"center"});}));
      if(item.kind==="image")card.append(button("Mevcut görseli kaydet",()=>savePixels(item,status)));
      if(item.known)card.append(button("Adı kopyala",()=>copy(item.label,status)));
      if(item.url&&!/^(blob:|data:)/i.test(item.url))card.append(button("Linki kopyala",()=>{let url=item.url;try{url=new URL(url,location.href).href;}catch(_){}copy(url,status);}));
      grid.append(card);
    }
    if(!matching.length)grid.append(el("div","Bu kategoride yüklü içerik yok.","empty"));
    more.hidden=matching.length<=limit;status.textContent=matching.length+" öğe • "+Math.min(limit,matching.length)+" gösteriliyor";
  }
  for(const [k,label] of tabs){const b=button(label,()=>{type=k;limit=24;for(const c of filters.children)c.className="";b.className="primary";render();});if(k==="all")b.className="primary";filters.append(b);}
  scroll.append(grid,more);sheet.append(filters,scroll,status);render();
}
window.__floatingChatTools={open(which,ticket){if(which==="compact")openCompact();else if(which==="gallery"){galleryTicket=typeof ticket==="string"?ticket:"";openGallery();}},close};
})();
