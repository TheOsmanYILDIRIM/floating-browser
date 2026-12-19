/* Local conversation tools with a bounded, temporary RAM cache. */
(function(){
"use strict";
const stop=new Set("ve veya ile için bir bu şu o da de ki ama ancak gibi olarak olan oldu olmak daha çok en her ise ben sen biz siz onlar var yok the a an and or of to in is are be for with on that this it as at from by".split(" "));
function words(s){return (s.toLocaleLowerCase("tr").match(/[\p{L}\p{N}_]+/gu)||[]).filter(w=>w.length>1&&!stop.has(w));}
function estimate(s){return Math.ceil(new TextEncoder().encode(s).length/4);}
function raw(turns){return turns.map(t=>(t.role==="user"?"Kullanıcı":"Asistan")+":\n"+t.text).join("\n\n");}
const critical=/(?:https?:\/\/|sandbox:\/|(?:^|\s)[\w.-]+\/[\w./-]+|\b[0-9a-f]{7,40}\b|\b\d+(?:[.,]\d+)?\s*(?:%|px|dp|ms|mb|gb|fps)|\x60|(?:^|\n)\s*[-*|]|(?:^|[^\p{L}])(?:değil|değildir|yapma|yasak|hata|başarısız|engellendi|not|never|failed|error|must|commit|sha|karar|onay|sonraki|next)(?:$|[^\p{L}]))/iu;
function* compactWork(turns){
  const rows=[];for(let i=0;i<turns.length;i++){
    const t=turns[i];yield;
    if(t.role==="user"||i>=turns.length-4){rows.push({i,text:t.text,keep:true});continue;}
    // Keep fenced code in its entirety, as well as lists and technical paragraphs.
    if(t.hasCode||/\x60{3}/.test(t.text)){rows.push({i,text:t.text,keep:true});continue;}
    for(const part of t.text.split(/\n\s*\n/)){
      yield;const text=part.trim();if(!text)continue;
      if(critical.test(text)||text.length<=650){rows.push({i,text,keep:critical.test(text)});continue;}
      // A large uninterrupted prose block should not be lost just because it exceeds the budget.
      const sentences=typeof Intl.Segmenter==="function"?Array.from(new Intl.Segmenter("tr",{granularity:"sentence"}).segment(text),v=>v.segment):text.split(/(?<=[.!?…])\s+/u);
      let chunk="";for(const sentence of sentences){if(chunk&&chunk.length+sentence.length>650){rows.push({i,text:chunk.trim(),keep:false});chunk="";}chunk+=sentence+" ";}
      if(chunk.trim())rows.push({i,text:chunk.trim(),keep:false});
    }
  }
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
  const vs=bags.map(vector),graph=[];
  for(let i=0;i<n;i++){graph.push(Float64Array.from(vs.map((w,j)=>i===j?0:sim(vs[i],w))));yield;}
  const degree=graph.map(r=>r.reduce((a,b)=>a+b,0));let rank=Array(n).fill(1/n);
  for(let k=0;k<16;k++){yield;const next=Array(n).fill(.15/n);let dangling=0;
    for(let j=0;j<n;j++){if(!degree[j]){dangling+=rank[j];continue;}for(let i=0;i<n;i++)next[i]+=.85*rank[j]*graph[j][i]/degree[j];}
    rank=next.map(v=>v+.85*dangling/n);}
  const top=Math.max(...rank,1/n),selected=new Set(),redundancy=new Float64Array(n);
  const protectedVectors=mandatory.slice(-100).map(x=>vector(words(x.text.slice(0,12000))));
  for(let i=0;i<n;i++){for(const v of protectedVectors)redundancy[i]=Math.max(redundancy[i],sim(vs[i],v));yield;}
  let used=0;const budget=Math.ceil(size*.40);
  while(selected.size<n){yield;let best=-1,score=-Infinity;
    for(let i=0;i<n;i++){if(selected.has(i)||used+candidates[i].text.length>budget)continue;
      const relevance=.82*rank[i]/top+.18*(candidates[i].i/Math.max(1,turns.length-1));
      const v=.7*relevance-.3*redundancy[i];if(v>score){score=v;best=i;}}
    if(best<0)break;selected.add(best);candidates[best].keep=true;used+=candidates[best].text.length;
    for(let i=0;i<n;i++)redundancy[i]=Math.max(redundancy[i],graph[best][i]);}
  const grouped=Array.from({length:turns.length},()=>[]);for(const row of rows)if(row.keep)grouped[row.i].push(row.text);
  return raw(turns.map((t,i)=>({role:t.role,text:grouped[i].join("\n\n")})).filter(t=>t.text));
}
function finishWork(work){let step;do{step=work.next();}while(!step.done);return step.value;}
function compact(turns){return finishWork(compactWork(turns));}
// Cooperative fallback: real task boundaries, not a chain of microtasks.
async function runSlices(work,alive=()=>true,{now=()=>performance.now(),pause=()=>new Promise(r=>setTimeout(r,0)),budget=6}={}){
  while(alive()){
    const start=now();let step,iterations=0;
    do{step=work.next();if(step.done)return step.value;}while(++iterations<128&&now()-start<budget);
    await pause();
  }
  work.return?.();return null;
}
function compactAsync(turns,alive,options){return runSlices(compactWork(turns),alive,options);}
const TURN_SELECTOR=['[data-message-author-role]','[data-message-role]','[data-testid="assistant-message"]','[data-testid="user-message"]','article[data-turn]','section[data-turn]','[data-chatgpt-search-unit-key]','[data-testid^="conversation-turn-"]','[data-turn-id]'].join(",");
const BODY_SELECTOR='[data-markdown-text-style],.markdown,[data-bubble-text]';
const role=e=>{
  const r=e.getAttribute("data-message-author-role")||e.getAttribute("data-message-role")||e.getAttribute("data-turn")||({"assistant-message":"assistant","user-message":"user"})[e.getAttribute("data-testid")];
  if(r)return r;
  const key=e.getAttribute("data-chatgpt-search-unit-key")||"";
  const suffix=key.match(/(?:^|:)(user|assistant)$/i);if(suffix)return suffix[1].toLowerCase();
  return e.querySelector("h4[data-conversation-role]")?.getAttribute("data-conversation-role");
};
function* collectTurnWork(doc,includeText=true,memo=null){
  // A combined selector is ordered by the DOM; never return just the first matching family.
  const candidates=Array.from(doc.querySelectorAll(TURN_SELECTOR)).map(el=>({el,role:role(el)})).filter(t=>["user","assistant"].includes(t.role)&&!t.el.closest('[hidden],[aria-hidden="true"]'));
  const byElement=new Map(candidates.map(t=>[t.el,t])),children=new Map();
  for(const t of candidates){
    yield;for(let p=t.el.parentElement;p;p=p.parentElement){
      if(!byElement.has(p))continue;
      if(!children.has(p))children.set(p,[]);
      children.get(p).push(t);break;
    }
  }
  // Prefer message-bearing leaf candidates to broad wrappers; a wrapper with exactly
  // one same-role child can supply its stable ID without duplicating the message.
  const out=[];
  for(const t of candidates){
    yield;if(children.has(t.el))continue;
    const el=t.el;
    let host=el;
    for(let p=el.parentElement;p;p=p.parentElement){
      const outer=byElement.get(p);if(!outer)continue;
      if(outer.role!==t.role||children.get(p)?.length!==1)break;
      host=p;
    }
    const id=el.getAttribute("data-message-id")||host.getAttribute("data-message-id")||el.getAttribute("data-turn-id")||host.getAttribute("data-turn-id")||el.getAttribute("data-chatgpt-search-unit-key")||host.getAttribute("data-chatgpt-search-unit-key")||(/^conversation-turn-/.test(host.getAttribute("data-testid")||"")?host.getAttribute("data-testid"):"")||"";
    let text="",hasCode=false;
    if(includeText){
      const cached=memo?.get(el);
      if(cached&&cached.id===id&&cached.role===t.role){text=cached.text;hasCode=cached.hasCode;}
      else{
        const read=e=>{const visible=e.innerText;return (typeof visible==="string"&&visible.trim()?visible:e.textContent||"").trim();};
        const bodies=Array.from(el.querySelectorAll(BODY_SELECTOR)).filter(e=>!e.parentElement?.closest(BODY_SELECTOR)||!el.contains(e.parentElement.closest(BODY_SELECTOR)));
        text=bodies.map(read).filter(Boolean).join("\n\n")||read(el);hasCode=!!el.querySelector("pre");
        memo?.set(el,{id,role:t.role,text,hasCode});
      }
    }
    out.push({el:host,role:t.role,id:id?t.role+":"+id:"",text,hasCode});
  }
  // A responsive duplicate of the same message may be mounted simultaneously.
  const ids=new Set();return out.filter(t=>!t.id||(!ids.has(t.id)&&!!ids.add(t.id)));
}
function collectTurns(doc,includeText=true,memo=null){return finishWork(collectTurnWork(doc,includeText,memo));}
function sameTurn(a,b){return a.role===b.role&&(a.id&&b.id?a.id===b.id:a.text===b.text);}
function mergeCached(existing,incoming){
  if(!existing.length)return {turns:incoming.slice(),compatible:true};
  if(!incoming.length)return {turns:existing.slice(),compatible:true};
  const index=new Map();existing.forEach((t,i)=>{if(t.id)index.set(t.id,i);});
  let shift=null;
  for(let i=0;i<incoming.length;i++){const old=index.get(incoming[i].id);if(old===undefined)continue;
    if(shift===null)shift=old-i;else if(shift!==old-i)return {turns:incoming.slice(),compatible:false};}
  if(shift===null){
    // When IDs are missing, find an unambiguous exact-text anchor. Do not
    // join unrelated snapshots or repeated-message branches by guesswork.
    const unique=new Map();
    existing.forEach((t,i)=>{const k=t.role+"\0"+t.text;unique.set(k,unique.has(k)?-1:i);});
    for(let i=0;i<incoming.length;i++){const j=unique.get(incoming[i].role+"\0"+incoming[i].text);
      if(j===undefined||j<0||!sameTurn(existing[j],incoming[i]))continue;
      if(shift===null)shift=j-i;else if(shift!==j-i)return {turns:incoming.slice(),compatible:false};}
    if(shift===null){
      if(existing.length===incoming.length&&existing.every((t,i)=>sameTurn(t,incoming[i])))return {turns:incoming.slice(),compatible:true};
      return {turns:incoming.slice(),compatible:false};
    }
  }
  for(let j=Math.max(0,shift);j<Math.min(existing.length,shift+incoming.length);j++)
    if(!sameTurn(existing[j],incoming[j-shift]))return {turns:incoming.slice(),compatible:false};
  const rows=[];for(let j=Math.min(0,shift);j<Math.max(existing.length,shift+incoming.length);j++)rows.push(incoming[j-shift]||existing[j]);
  return {turns:rows,compatible:true};
}
const CACHE_TTL=30*60*1000,CACHE_MAX_CHARS=4*1024*1024;
function createTranscriptCache({now=()=>Date.now(),ttl=CACHE_TTL,maxChars=CACHE_MAX_CHARS,maxEntries=4}={}){
  const map=new Map();
  function prune(){for(const [key,e] of map)if(now()-e.at>=ttl)map.delete(key);}
  function get(key){prune();return map.get(key)||null;}
  function put(key,rows,{coverage="partial",attempted=false,merge=true}={}){
    if(!key||!rows.length)return get(key);
    const old=get(key),result=merge&&old?mergeCached(old.rows,rows):{turns:rows.slice(),compatible:true};
    const keep=[];let chars=0,limited=false;
    for(let i=result.turns.length-1;i>=0;i--){const t=result.turns[i],cost=t.text.length+(t.id||"").length+96;
      if(chars+cost>maxChars){limited=true;break;}
      keep.push({id:t.id||"",role:t.role,text:t.text,hasCode:!!t.hasCode});chars+=cost;
    }
    keep.reverse();if(!keep.length){map.delete(key);return null;}
    const complete=!limited&&result.compatible&&(coverage==="edges"||merge&&old?.coverage==="edges"&&result.turns.length===old.rows.length);
    const entry={rows:keep,chars,at:now(),coverage:complete?"edges":limited?"limited":"partial",attempted:attempted||!!(result.compatible&&old?.attempted)};
    map.delete(key);map.set(key,entry);
    let total=Array.from(map.values()).reduce((n,e)=>n+e.chars,0);
    while(map.size>maxEntries||total>maxChars){const first=map.keys().next().value;total-=map.get(first).chars;map.delete(first);}
    return map.get(key)||null;
  }
  return {get,put,prune};
}
function conversationKey(href){
  const origin=String(href).match(/^https:\/\/(chatgpt\.com|chat\.openai\.com)(?=\/|[?#]|$)/i);if(!origin)return "";
  const path=String(href).slice(origin[0].length).split(/[?#]/,1)[0];
  const id=path.match(/(?:^|\/)c\/([a-zA-Z0-9_-]+)(?:\/|$)/);
  return id?origin[0].toLowerCase()+"/c/"+id[1]:"";
}
function exportName(title,mode,date=new Date()){
  const name=String(title||"sohbet").replace(/[^\p{L}\p{N}._ -]/gu,"_").replace(/^[. ]+|[. ]+$/g,"").slice(0,70)||"sohbet";
  return name+"-"+(mode==="compact"?"compact":"ham")+"-"+date.toISOString().slice(0,10)+".txt";
}
function mergeTurns(existing,incoming,prepend){
  if(!existing.length)return {turns:incoming.slice(),gap:false};
  if(!incoming.length)return {turns:existing.slice(),gap:false};
  // Fast linear alignment for normal overlapping windows; retain the previous
  // conservative fallback for ambiguous or disjoint snapshots.
  const aligned=mergeCached(existing,incoming);if(aligned.compatible)return {turns:aligned.turns,gap:false};
  const left=prepend?incoming:existing,right=prepend?existing:incoming;
  // A fully overlapping snapshot adds nothing, even if the scroll position changes.
  for(let i=0;i<=existing.length-incoming.length;i++){
    if(sameTurn(existing[i],incoming[0])&&incoming.every((t,j)=>sameTurn(existing[i+j],t)))return {turns:existing.slice(),gap:false};
  }
  for(let i=0;i<=incoming.length-existing.length;i++){
    if(sameTurn(incoming[i],existing[0])&&existing.every((t,j)=>sameTurn(incoming[i+j],t)))return {turns:incoming.slice(),gap:false};
  }
  for(let n=Math.min(left.length,right.length);n>0;n--){
    if(sameTurn(left[left.length-n],right[0])&&right.slice(0,n).every((t,i)=>sameTurn(left[left.length-n+i],t)))return {turns:left.slice(0,left.length-n).concat(right),gap:false};
  }
  // No shared boundary: retain both snapshots but never claim complete coverage.
  const ids=new Set();return {turns:left.concat(right).filter(t=>!t.id||(!ids.has(t.id)&&!!ids.add(t.id))),gap:true};
}
function messageScroller(doc,rows,style){
  for(const row of rows.slice().reverse()){
    for(let p=row.el.parentElement;p;p=p.parentElement){
      if(p.scrollHeight>p.clientHeight+2&&/auto|scroll|overlay/.test(style(p).overflowY||""))return p;
    }
  }
  return doc.scrollingElement;
}
async function scanHistory({read,scroller,alive,progress,wait=ms=>new Promise(resolve=>setTimeout(resolve,ms)),maxSteps=140,maxMillis=55000,stepDelay=150,edgeDelay=420,now=()=>Date.now()}){
  const start=now(),original=scroller.scrollTop,originalBottom=scroller.scrollHeight-scroller.clientHeight-original;
  const initial=await read()||[];
  let collected=initial,gap=false,steps=0,reason="limit",stopped=false;
  const live=()=>alive()&&steps<maxSteps&&now()-start<maxMillis;
  const sample=async(prepend)=>{
    const next=await read();if(!alive()||!next)return;
    const merged=mergeTurns(collected,next,prepend);
    collected=merged.turns;gap=gap||merged.gap;progress(collected.length,collected);return next;
  };
  const pause=async ms=>{await wait(ms);return live();};
  let upDone=false,downDone=false;
  try{
    // Start at the existing position, not a jump across a virtualized transcript.
    let stable=0;
    while(live()){
      const before=scroller.scrollTop,extent=scroller.scrollHeight,oldCount=collected.length;
      const delta=Math.max(64,Math.floor(scroller.clientHeight*.70));
      scroller.scrollTop=Math.max(0,before-delta);steps++;
      if(!await pause(scroller.scrollTop<=1?edgeDelay:stepDelay))break;
      await sample(true);
      if(scroller.scrollTop<=1&&scroller.scrollHeight===extent&&oldCount===collected.length)stable++;else stable=0;
      if(stable>=3){upDone=true;break;}
    }
    // Return to the starting point via overlapping windows, then reach the end.
    // This also handles a transcript opened in its middle.
    stable=0;
    while(live()){
      const before=scroller.scrollTop,extent=scroller.scrollHeight,oldCount=collected.length;
      const bottom=Math.max(0,extent-scroller.clientHeight);
      if(bottom-before<=1){
        steps++;if(!await pause(edgeDelay))break;await sample(false);
        if(scroller.scrollHeight===extent&&oldCount===collected.length)stable++;else stable=0;
        if(stable>=2){downDone=true;break;}continue;
      }
      scroller.scrollTop=Math.min(bottom,before+Math.max(64,Math.floor(scroller.clientHeight*.70)));steps++;
      if(!await pause(stepDelay))break;await sample(false);
    }
    stopped=!alive();reason=upDone&&downDone&&!gap?"edges":stopped?"stopped":gap?"gap":"limit";
  }finally{
    // New older turns may have been prepended: restore distance from bottom,
    // not the obsolete absolute scroll offset.
    if(alive.restore?.()!==false)scroller.scrollTop=Math.max(0,scroller.scrollHeight-scroller.clientHeight-originalBottom);
  }
  return {turns:collected,reason,gap,steps};
}
if(typeof module==="object"&&module.exports){module.exports={words,raw,compact,estimate,collectTurns,mergeTurns,scanHistory,messageScroller,mergeCached,createTranscriptCache,conversationKey,exportName,compactAsync,runSlices,collectTurnWork};return;}
if(window!==window.top||window.__floatingChatTools||!["chatgpt.com","chat.openai.com"].includes(location.hostname))return;
let panel=null,route="",generation=0,galleryTicket="";
let textMemo=new WeakMap();
const turns=(includeText=true)=>collectTurns(document,includeText);
const stripRows=rows=>rows.filter(t=>t.text).map(({role,text,hasCode,id})=>({role,text,hasCode,id}));
async function readRowsAsync(alive=()=>true){
  const rows=await runSlices(collectTurnWork(document,true,textMemo),alive,{pause:()=>new Promise(r=>setTimeout(r,mini?24:12))});
  return rows?stripRows(rows):null;
}
const transcriptCache=createTranscriptCache();
let cacheKey="",dirty=true,lastCapture=-Infinity,lastPhase="",mini=false,autoJob=null,manualScanning=false,captureJob=null,powerLimited=false;
function markDirty(records){
  if(!records||records.length>64){dirty=true;textMemo=new WeakMap();return;}
  for(const r of records){
    let p=r.target?.nodeType===1?r.target:r.target?.parentElement;
    for(;p;p=p.parentElement){if(p.matches?.(TURN_SELECTOR)){textMemo.delete(p);dirty=true;}}
    for(const node of r.addedNodes||[]){if(node.matches?.(TURN_SELECTOR)||node.querySelector?.(TURN_SELECTOR)){dirty=true;}}
  }
}
function onPhase(phase){
  if(phase!==lastPhase){dirty=true;lastPhase=phase;textMemo=new WeakMap();}
  if(phase==="BUSY"||phase==="ACTION"){stopAuto();captureJob=null;}
}
function stopAuto(){
  const job=autoJob;if(!job)return;
  job.cancelled=true;autoJob=null;
  if(location.href===job.page&&job.rows.length)transcriptCache.put(job.key,job.rows,{attempted:true});
  job.restore();
}
function setMini(value){mini=!!value;if(!mini)stopAuto();}
function scheduleCapture(key){
  if(captureJob||!dirty||Date.now()-lastCapture<(powerLimited?30000:12000))return;
  const job={key,page:location.href};captureJob=job;
  const alive=()=>captureJob===job&&location.href===job.page&&!autoJob&&!manualScanning&&!["BUSY","ACTION"].includes(lastPhase);
  const start=async()=>{
    if(!alive()){if(captureJob===job)captureJob=null;return;}
    dirty=false;lastCapture=Date.now();
    try{const rows=await readRowsAsync(alive);if(alive()&&rows?.length)transcriptCache.put(key,rows);}
    catch(_){dirty=true;}
    finally{if(captureJob===job){captureJob=null;if(location.href===job.page&&mini&&!powerLimited&&["IDLE","READY"].includes(lastPhase))autoHistory(key);}}
  };
  if(typeof requestIdleCallback==="function")requestIdleCallback(start,{timeout:3000});else setTimeout(start,200);
}
function autoHistory(key){
  const entry=transcriptCache.get(key);
  if(!mini||powerLimited||captureJob||autoJob||manualScanning||panel||!entry||entry.attempted||entry.coverage==="edges"||entry.coverage==="limited")return;
  const rows=turns(false),scroller=messageScroller(document,rows,p=>getComputedStyle(p));
  if(!rows.length||!scroller||scroller.scrollHeight<=scroller.clientHeight+2)return;
  const page=location.href,originalBottom=scroller.scrollHeight-scroller.clientHeight-scroller.scrollTop,originalStyle=scroller.style?.scrollBehavior;
  if(scroller.style)scroller.style.scrollBehavior="auto";
  const job={key,page,rows:entry.rows,cancelled:false,restored:false,restore(){
    if(this.restored)return;this.restored=true;
    if(location.href===page)scroller.scrollTop=Math.max(0,scroller.scrollHeight-scroller.clientHeight-originalBottom);
    if(scroller.style)scroller.style.scrollBehavior=originalStyle||"";
  }};
  autoJob=job;
  const alive=()=>autoJob===job&&!job.cancelled&&mini&&!powerLimited&&!panel&&location.href===page&&!["BUSY","ACTION"].includes(lastPhase);
  alive.restore=()=>false;
  scanHistory({read:()=>readRowsAsync(alive),scroller,alive,stepDelay:350,edgeDelay:750,maxMillis:75000,progress:(_,snapshot)=>{job.rows=snapshot;}})
    .then(result=>{if(autoJob!==job||location.href!==page)return;
      transcriptCache.put(key,result.turns,{coverage:result.reason,attempted:true,merge:result.reason!=="edges"});
    }).catch(()=>{if(autoJob===job&&location.href===page)transcriptCache.put(key,job.rows,{attempted:true});})
    .finally(()=>{if(autoJob===job){autoJob=null;job.restore();dirty=true;}});
}
function cacheTick(isMini,phase,limited=false){
  powerLimited=!!limited;setMini(isMini);if(powerLimited)stopAuto();
  const key=conversationKey(location.href);transcriptCache.prune();
  if(key!==cacheKey){stopAuto();captureJob=null;cacheKey=key;dirty=true;lastCapture=-Infinity;textMemo=new WeakMap();}
  onPhase(phase);
  if(!key||phase==="BUSY"||phase==="ACTION"||autoJob||manualScanning||panel)return;
  if(!transcriptCache.get(key))dirty=true;
  scheduleCapture(key);
  if(mini&&!powerLimited&&(phase==="IDLE"||phase==="READY"))autoHistory(key);
}
function el(tag,text,cls){const e=document.createElement(tag);if(text!=null)e.textContent=text;if(cls)e.className=cls;return e;}
function button(label,action,cls){const b=el("button",label,cls);b.type="button";b.addEventListener("click",e=>{if(!e.isTrusted)return;if(location.href!==route){close();return;}action();});return b;}
function close(){generation++;panel?.remove();panel=null;}
async function copy(text,status,area){try{await navigator.clipboard.writeText(text);status.textContent="Kopyalandı";return;}catch(_){}
  const node=area||el("textarea");if(!area){node.value=text;status.after(node);}node.focus();node.select();try{if(document.execCommand("copy")){status.textContent="Kopyalandı";if(!area)node.remove();return;}}catch(_){}status.textContent="Metin seçildi; Android kopyalama menüsünü kullan.";
}
function shell(title,subtitle){
  stopAuto();close();route=location.href;panel=el("div");panel.style.cssText="position:fixed;inset:0;z-index:2147483647;isolation:isolate";const root=panel.attachShadow({mode:"closed"});
  const style=el("style",":host{color-scheme:dark} *{box-sizing:border-box} .sheet{position:absolute;inset:0;background:#101217;color:#f1f2f6;display:flex;flex-direction:column;padding:14px;gap:12px;font:14px/1.45 system-ui,sans-serif;overflow:hidden} header{display:flex;align-items:center;justify-content:space-between;gap:8px} h2{font-size:20px;margin:0;font-weight:650;letter-spacing:-.3px} small,.muted{color:#a5acbb;font-size:12px} button{font:inherit;color:#e9eaf0;background:#222733;border:1px solid #343c4b;border-radius:12px;padding:9px 12px;min-height:42px;cursor:pointer} button.primary{background:#c8d9ff;color:#17233b;border-color:transparent;font-weight:650} button:focus-visible{outline:2px solid #a5bdff} .row{display:flex;align-items:center;gap:8px;flex-wrap:wrap} .row button{flex:1} .stat{padding:12px;background:#1a1e28;border:1px solid #2c3240;border-radius:14px;white-space:pre-line} textarea{background:#181c25;color:#f1f2f6;border:1px solid #343c4b;border-radius:14px;padding:12px;font:13px/1.5 system-ui,sans-serif;resize:none;flex:1;min-height:80px;width:100%} .scroll{flex:1;min-height:0;overflow:auto;overscroll-behavior:contain}.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(130px,1fr));gap:10px}.card{min-width:0;background:#1a1e28;border:1px solid #2b3240;border-radius:14px;padding:9px;display:flex;flex-direction:column;gap:7px}.card canvas{width:100%;height:110px;object-fit:contain;background:#12151c;border-radius:8px}.name{font-size:12px;overflow-wrap:anywhere}.card button{font-size:12px;padding:6px;min-height:34px}.empty{padding:20px;color:#a5acbb;text-align:center}.status{min-height:18px;overflow-wrap:anywhere;font-size:12px;color:#b8c8e9} [hidden]{display:none!important}");
  const sheet=el("section",null,"sheet"),head=el("header"),titles=el("div");titles.append(el("h2",title),el("small",subtitle));head.append(titles,button("Kapat",close));sheet.append(head);root.append(style,sheet);document.documentElement.append(panel);return sheet;
}
function openCompact(){
  stopAuto();captureJob=null;const key=conversationKey(location.href),cached=transcriptCache.get(key);
  let source=cached?.rows||[];
  const sheet=shell("Sohbeti aktar","Yerel metin önbelleği • 30 dk");
  const controls=el("div",null,"row"),stats=el("div",null,"stat"),area=el("textarea"),status=el("div",null,"status");
  area.readOnly=true;let full=raw(source),short=null,mode="raw",scanning=false,cancelScan=false,compute=0;
  const fmt=text=>{const bytes=new TextEncoder().encode(text).length;return text.length.toLocaleString("tr-TR")+" karakter · ~"+Math.ceil(bytes/4).toLocaleString("tr-TR")+" token · "+(bytes/1024).toLocaleString("tr-TR",{maximumFractionDigits:1})+" KB";};
  let fullStats="",shortStats="";
  const update=()=>{const preview=mode==="raw"?full:(short??full);area.value=preview.length>24000?preview.slice(0,24000)+"\n\n… Önizleme sınırlı; TXT dosyası metnin tamamını içerir.":preview;stats.textContent=source.length+" toplanan mesaj\nHam: "+fullStats+"\nCompact: "+(short===null?"Hesaplanıyor…":shortStats+" · %"+(full.length?Math.round((1-short.length/full.length)*100):0)+" azaltma")+"\nToken sayıları yaklaşık";a.className=mode==="raw"?"primary":"";b.className=mode==="compact"?"primary":"";};
  const a=button("Ham",()=>{mode="raw";update();}),b=button("Compact",()=>{if(short!==null){mode="compact";update();}});
  const current=generation,page=route;
  const present=()=>current===generation&&location.href===page;
  function calculate(){
    const revision=++compute;full=raw(source);fullStats=fmt(full);short=null;shortStats="";mode="raw";b.disabled=true;update();
    const alive=()=>present()&&revision===compute&&!scanning;
    compactAsync(source,alive).then(value=>{if(!alive()||value===null)return;short=value;shortStats=fmt(short);b.disabled=false;update();})
      .catch(()=>{if(alive()){status.textContent="Compact hesaplanamadı; ham metin kullanılabilir.";stats.textContent="Ham: "+fullStats+"\nCompact: kullanılamıyor";}});
  }
  const history=button("Tüm geçmişi tara",async()=>{
    if(scanning){cancelScan=true;history.textContent="Durduruluyor…";return;}
    const rows=turns(),scroller=messageScroller(document,rows,p=>getComputedStyle(p));
    if(!scroller){status.textContent="Sohbetin kaydırma alanı bulunamadı. Yalnız toplanan mesajlar kullanılabilir.";return;}
    scanning=true;manualScanning=true;cancelScan=false;history.textContent="Taramayı durdur";++compute;b.disabled=true;save.disabled=true;
    const alive=()=>present()&&!cancelScan;alive.restore=()=>location.href===page;
    const read=()=>readRowsAsync(alive);
    const originalStyle=scroller.style?.scrollBehavior;
    if(scroller.style)scroller.style.scrollBehavior="auto";
    status.textContent="Eski mesajlar taranıyor. ChatGPT gerekirse kendi normal sayfa yüklemesini yapabilir.";
    try{
      const result=await scanHistory({read,scroller,alive,progress:n=>{if(present())status.textContent=n+" mesaj toplandı · Geçmiş taranıyor…";}});
      if(conversationKey(location.href)===key&&key)transcriptCache.put(key,result.turns,{coverage:result.reason,attempted:true,merge:result.reason!=="edges"});
      if(!present())return;
      source=transcriptCache.get(key)?.rows||(result.turns.length>=source.length||result.reason==="edges"?result.turns:source);
      status.textContent=result.reason==="edges"?"Kaydırma alanının iki ucu tarandı. Sunucuda başka mesaj olup olmadığı doğrulanamaz.":result.reason==="stopped"?"Tarama durduruldu; toplanan bölüm kullanılabilir.":result.reason==="gap"?"Bazı mesaj aralıkları örtüşmedi; geçmiş eksik olabilir.":"Tarama sınırına ulaşıldı; geçmiş eksik olabilir.";
    }catch(_){if(present())status.textContent="Geçmiş taraması başarısız; önceden toplanan mesajlar korunuyor.";}
    finally{manualScanning=false;if(scroller.style)scroller.style.scrollBehavior=originalStyle||"";if(present()){scanning=false;save.disabled=false;history.textContent="Tüm geçmişi tara";calculate();}}
  });
  const save=button("Downloads'a TXT kaydet",()=>{
    const text=mode==="compact"?short:full;
    if(!text||typeof window.__floatingDownload!=="function"){status.textContent="Kaydedilecek metin veya indirme köprüsü bulunamadı.";return;}
    const blob=new Blob([text],{type:"text/plain;charset=utf-8"}),name=exportName(document.title,mode),url=URL.createObjectURL(blob);
    try{window.__floatingDownload(url,name);status.textContent=name+" · Kaydetme isteği gönderildi. Sonucu İndirmeler'de kontrol et.";}
    finally{URL.revokeObjectURL(url);}
  },"primary");
  controls.append(a,b);sheet.append(controls,stats,area,status,history,save);calculate();
  const initRevision=compute;
  readRowsAsync(()=>present()&&compute===initRevision&&!scanning).then(rows=>{
    if(!rows?.length||!present()||compute!==initRevision||scanning)return;
    const latest=key?transcriptCache.put(key,rows):null;const next=latest?.rows||rows;
    if(next.length!==source.length||next.some((t,i)=>t.text!==source[i]?.text||t.id!==source[i]?.id)){source=next;calculate();}
  }).catch(()=>{});
  status.textContent=cached?.coverage==="edges"?"Önbellek: kaydırma alanının iki ucu tarandı; sunucudaki bütünlük garanti edilmez.":cached?.coverage==="limited"?"Önbellek boyut sınırına ulaştı; son tam mesajlar tutuluyor.":source.length?"Mesajlar otomatik biriktirilir. İkon modunda uygun olduğunda geçmiş de taranır.":"Yüklenmiş sohbet mesajı bulunamadı; geçmişi taramayı deneyebilirsin.";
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
window.__floatingChatTools={open(which,ticket){if(which==="compact")openCompact();else if(which==="gallery"){galleryTicket=typeof ticket==="string"?ticket:"";openGallery();}},close,cacheTick,setMini,markDirty,onPhase};
})();
