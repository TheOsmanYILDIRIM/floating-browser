const test=require("node:test"),assert=require("node:assert/strict");
const {words,raw,compact,estimate,collectTurns,mergeTurns,scanHistory,mergeCached,createTranscriptCache,conversationKey,exportName,compactAsync,runSlices,collectTurnWork,visibleMetadata,scanHistoryComplete,compactViewport,recentChatLinks,openRecentSidebar,openRecentSearch}=require("../app/src/main/assets/chat-tools.js");
test("Turkish Unicode tokens and local estimate",()=>{assert.deepEqual(words("İSTANBUL, ışık ve şehir!"),["istanbul","ışık","şehir"]);assert.ok(estimate("şğü")>=1);});
test("keeps user instructions, recent answers and technical facts exactly",()=>{
 const old=Array.from({length:32},(_,i)=>"Bu eski açıklama şehir görselleri ve taş yüzeylerin genel görünümüne odaklanır. "+["Görsel uyum renk dengesi sağlar.","Yüzey görünümü doğal kalır.","Yerleşim biçimleri farklılaşır."][i%3]).join("\n\n");
 const turns=[{role:"user",text:"Surları değiştirme.  \n  İki mod yeterli."},{role:"assistant",text:old+"\n\nGitHub: https://github.com/example/repo\n\ncommit abc1234\n\nBu işlem başarısız, tamamlanmadı."},...Array.from({length:5},(_,i)=>({role:i%2?"user":"assistant",text:"Son mesaj "+i+"  \n  Satır"}))];
 const out=compact(turns);assert.ok(out.length<raw(turns).length);assert.ok(out.includes(turns[0].text));assert.ok(out.includes("commit abc1234"));assert.ok(out.includes("https://github.com/example/repo"));assert.ok(out.includes("Bu işlem başarısız, tamamlanmadı."));for(const t of turns.slice(-4))assert.ok(out.includes(t.text));assert.equal(out,compact(turns));
});
test("small transcripts remain intact",()=>{const t=[{role:"user",text:"Merhaba"},{role:"assistant",text:"Tamam."}];assert.equal(compact(t),raw(t));});

test("long unique unbroken prose remains intact",()=>{
 const old=Array.from({length:100},(_,i)=>"Yerleşim "+i+" görsel dengesi şehir dokusuna katkı sağlar.").join(" ");
 const turns=[{role:"assistant",text:old},...Array.from({length:5},(_,i)=>({role:"user",text:"Yeni "+i}))];
 const text=compact(turns);assert.equal(text,raw(turns));
});
test("DOM code marker preserves entire old assistant answer",()=>{
 const code="val answer = 42\n\n"+Array.from({length:100},()=>"ordinary text with spacing").join("\n\n");
 const turns=[{role:"assistant",text:code,hasCode:true},...Array.from({length:5},(_,i)=>({role:"user",text:"Yeni "+i}))];assert.ok(compact(turns).includes(code));
});

class FakeElement{
  constructor(attrs={},text="",parentElement=null){this.attrs=attrs;this.innerText=text;this.textContent=text;this.parentElement=parentElement;}
  getAttribute(k){return this.attrs[k]||null;}
  closest(s){for(let p=this;p;p=p.parentElement)if(p.attrs.hidden||p.attrs["aria-hidden"]==="true")return p;return null;}
  querySelector(){return null;}
  querySelectorAll(){return [];}
  contains(e){for(let p=e;p;p=p.parentElement)if(p===this)return true;return false;}
}
test("mixed ChatGPT DOM generations are collected together in chronological order",()=>{
 const root=new FakeElement();
 const a=new FakeElement({"data-turn":"user","data-turn-id":"1"},"ilk",root);
 const wrapper=new FakeElement({"data-turn":"assistant","data-testid":"conversation-turn-2"},"outer",root);
 const b=new FakeElement({"data-message-author-role":"assistant","data-message-id":"b"},"ikinci",wrapper);
 const c=new FakeElement({"data-chatgpt-search-unit-key":"3:user"},"üçüncü",root);
 const d=new FakeElement({"data-message-role":"assistant"},"dördüncü",root);
 const duplicate=new FakeElement({"data-message-author-role":"assistant","data-message-id":"b"},"ikinci",root);
 const hidden=new FakeElement({"data-message-role":"user","aria-hidden":"true"},"gizli",root);
 const doc={querySelectorAll:()=>[a,wrapper,b,c,d,duplicate,hidden]};
 assert.deepEqual(collectTurns(doc).map(t=>[t.role,t.text]),[["user","ilk"],["assistant","ikinci"],["user","üçüncü"],["assistant","dördüncü"]]);
});
const row=i=>({id:"message-"+i,role:i%2?"user":"assistant",text:"mesaj "+i});
test("virtualized history merges overlapping windows and preserves repeated messages with distinct IDs",()=>{
 const a=[row(4),row(5),row(6)],b=[row(2),row(3),row(4)],c=[row(6),row(7)];
 let m=mergeTurns(a,b,true);assert.equal(m.gap,false);m=mergeTurns(m.turns,c,false);
 assert.deepEqual(m.turns.map(x=>x.id),Array.from({length:6},(_,i)=>"message-"+(i+2)));
 assert.equal(mergeTurns([row(1)],[row(9)],false).gap,true);
 assert.equal(mergeTurns([{...row(1),text:"aynı"}],[{...row(3),text:"aynı"}],false).turns.length,2);
});
test("manual history scan walks both directions, restores position, and does not duplicate rows",async()=>{
 const all=Array.from({length:30},(_,i)=>row(i));const scroll={scrollHeight:3000,clientHeight:400,scrollTop:1300};
 const read=()=>{const start=Math.floor(scroll.scrollTop/100);return all.slice(Math.max(0,start-1),Math.min(30,start+5));};
 const result=await scanHistory({read,scroller:scroll,alive:()=>true,progress:()=>{},wait:async()=>{},now:()=>0});
 assert.equal(result.reason,"edges");assert.deepEqual(result.turns.map(x=>x.id),all.map(x=>x.id));assert.equal(scroll.scrollTop,1300);
});
test("manual history cancellation does not report complete coverage",async()=>{
 const scroll={scrollHeight:2000,clientHeight:400,scrollTop:1200};let reads=0;
 const result=await scanHistory({read:()=>[row(1)],scroller:scroll,alive:()=>reads<2,progress:()=>{},wait:async()=>{reads++;},now:()=>0});
 assert.equal(result.reason,"stopped");assert.equal(scroll.scrollTop,1200);
});

test("cache merges stable overlapping IDs and rejects a changed branch",()=>{
 const before=[row(1),row(2),row(3),row(4)],later=[{...row(3),text:"updated"},row(4),row(5)];
 const merged=mergeCached(before,later);assert.equal(merged.compatible,true);assert.deepEqual(merged.turns.map(x=>x.id),[1,2,3,4,5].map(i=>"message-"+i));assert.equal(merged.turns[2].text,"updated");
 assert.equal(mergeCached(before,[row(2),row(7)]).compatible,false);
});
test("cache can extend from a unique text anchor without message IDs",()=>{
 const noid=i=>({...row(i),id:""});const m=mergeCached([noid(1),noid(2)],[noid(2),noid(3)]);assert.equal(m.compatible,true);assert.equal(m.turns.length,3);
});
test("cache expiry, memory limits and conversation isolation",()=>{
 let time=0;const cache=createTranscriptCache({now:()=>time,ttl:100,maxChars:400,maxEntries:2});
 cache.put("a",[row(1),row(2)],{coverage:"edges",attempted:true});assert.equal(cache.get("a").coverage,"edges");
 time=50;cache.put("b",[row(3)]);assert.equal(cache.get("b").rows[0].id,"message-3");assert.equal(cache.get("a").rows.length,2);
 time=100;assert.equal(cache.get("a"),null);assert.ok(cache.get("b"));
 cache.put("c",Array.from({length:10},(_,i)=>row(i)),{coverage:"edges"});assert.equal(cache.get("c").coverage,"limited");assert.ok(cache.get("c").rows.length<10);assert.equal(cache.get("c").rows.at(-1).id,"message-9");
});
test("cache keeps complete coverage for an overlapping window, not a changed branch",()=>{
 const cache=createTranscriptCache();cache.put("a",[row(1),row(2),row(3)],{coverage:"edges",attempted:true});
 cache.put("a",[row(2),row(3)]);assert.equal(cache.get("a").coverage,"edges");assert.equal(cache.get("a").attempted,true);
 cache.put("a",[row(2),row(8)]);assert.equal(cache.get("a").coverage,"partial");assert.equal(cache.get("a").attempted,false);
});
test("conversation keys and UTF-8 TXT names are scoped",()=>{
 assert.equal(conversationKey("https://chatgpt.com/g/p/c/abc-123?x=1"),"https://chatgpt.com/c/abc-123");assert.equal(conversationKey("https://chatgpt.com/"),"");assert.equal(conversationKey("https://evil.test/c/abc"),"");assert.equal(conversationKey("https://chatgpt.com.evil.test/c/abc"),"");
 assert.equal(exportName("Şehir / plan","compact",new Date("2026-12-19T10:00:00Z")),"Şehir _ plan-compact-2026-12-19.txt");
});

test("cooperative compact is identical to sync and yields repeatedly",async()=>{
 const old=Array.from({length:260},(_,i)=>"Yerleşim "+i+" için farklı doğal dokular kullanılır.").join("\n\n");
 const rows=[{role:"assistant",text:old},...Array.from({length:5},(_,i)=>row(i))];let pauses=0;
 const output=await compactAsync(rows,()=>true,{now:()=>0,pause:async()=>{pauses++;}});
 assert.equal(output,compact(rows));assert.ok(pauses>1);
});
test("cooperative work cancels between slices",async()=>{
 let active=true,worked=0;function* work(){for(let i=0;i<500;i++){worked++;yield;}return 42;}
 const out=await runSlices(work(),()=>active,{now:()=>0,pause:async()=>{active=false;}});
 assert.equal(out,null);assert.ok(worked<500);
});
test("asynchronous history reads honor cancellation",async()=>{
 const scroll={scrollHeight:2000,clientHeight:400,scrollTop:1200};let active=true,reads=0;
 const out=await scanHistory({read:async()=>{reads++;if(reads===2)active=false;return [row(reads)];},scroller:scroll,alive:()=>active,progress:()=>{},wait:async()=>{},now:()=>0});
 assert.equal(out.reason,"stopped");assert.equal(out.turns.length,1);assert.equal(scroll.scrollTop,1200);
});
test("DOM memo avoids re-reading unchanged messages",()=>{
 const root=new FakeElement(),msg=new FakeElement({"data-message-id":"a","data-message-role":"user"},"hello",root);
 let reads=0;Object.defineProperty(msg,"innerText",{get(){reads++;return "hello";}});
 const doc={querySelectorAll:()=>[msg]},memo=new WeakMap();
 collectTurns(doc,true,memo);collectTurns(doc,true,memo);assert.equal(reads,1);
 memo.delete(msg);collectTurns(doc,true,memo);assert.equal(reads,2);
});

test("overlapping long history merges with updated message text",()=>{
 const rows=Array.from({length:2000},(_,i)=>row(i));
 const next=rows.slice(1900).map(x=>({...x}));next[99].text="updated latest answer";next.push(row(2000));
 const merged=mergeTurns(rows,next,false);assert.equal(merged.gap,false);assert.equal(merged.turns.length,2001);assert.equal(merged.turns[1999].text,"updated latest answer");
});

test("compact removes only exact duplicate prose and preserves all unique technical text",()=>{
 const repeated="Bu açıklama yalnızca birebir aynı paragrafın başka bir yerde yeniden yazılması durumunda kısaltılacaktır. İçeriğin özgün anlamı korunur.";
 const unique=["TextRank ile MMR farklı görevleri yerine getirir.","Geçici bağlantıların süresi dolabilir.","Yeşil olduğunda iki ışık halkası oluşur.","CORS engelinde ekran görüntüsü kullanılır."];
 const rows=[{role:"assistant",text:repeated+"\n\n"+unique.join("\n\n")+"\n\n"+repeated},...Array.from({length:5},(_,i)=>row(i))];
 const out=compact(rows);assert.ok(out.length<raw(rows).length);assert.ok(out.includes(repeated));assert.ok(out.includes("sohbet mesajı 1, paragraf 1"));for(const s of unique)assert.ok(out.includes(s));
});
test("visible reference capture keeps URLs and tool labels, not hidden or signed values",()=>{
 const publicLink=new FakeElement({href:"https://github.com/owner/repo"},"GitHub");
 const signed=new FakeElement({href:"https://example.test/file?token=secret"},"temporary");
 const hidden=new FakeElement({href:"https://example.test/hidden","aria-hidden":"true"},"hidden");
 const tool=new FakeElement({"data-testid":"tool-name"},"GitHub");
 const host={querySelectorAll:s=>s==="a[href]"?[publicLink,signed,hidden]:[tool]};
 assert.deepEqual(visibleMetadata(host,"Answer"),["Bağlantı: GitHub — https://github.com/owner/repo","Görünür araç: GitHub"]);
});
test("history waits for delayed lazy loading and retries within one user action",async()=>{
 const all=Array.from({length:24},(_,i)=>row(i));let oldest=12,topWaits=0,time=0,passReads=0;
 const scroll={scrollHeight:1200,clientHeight:400,scrollTop:800};
 const read=()=>{const start=oldest+Math.floor(scroll.scrollTop/100);return all.slice(Math.max(oldest,start-1),Math.min(24,start+5));};
 const result=await scanHistoryComplete({read,scroller:scroll,alive:()=>true,progress:()=>{},seed:read(),now:()=>time,wait:async ms=>{time+=ms;if(scroll.scrollTop<=1&&++topWaits===4){oldest=0;scroll.scrollHeight=2400;scroll.scrollTop=1200;}},maxSteps:240,maxMillis:110000});
 assert.equal(result.turns.length,24);assert.deepEqual(result.turns.map(t=>t.id),all.map(t=>t.id));assert.equal(result.reason,"edges");
});

test("compact panel fits a zoomed desktop layout inside a small floating viewport",()=>{
 const v={width:800,height:500,scale:.3,offsetLeft:120,offsetTop:40};
 const r=compactViewport(v,980,1600);
 assert.equal(r.left,120);assert.equal(r.top,40);assert.equal(r.width,240);assert.equal(r.height,150);
 assert.ok(Math.abs(r.width*r.inverse-v.width)<.0001);
 assert.ok(Math.abs(r.height*r.inverse-v.height)<.0001);
});
test("compact panel follows resize, portrait and pinch zoom without altering page zoom",()=>{
 assert.deepEqual(compactViewport(null,320,240),{left:0,top:0,width:320,height:240,inverse:1});
 const r=compactViewport({width:160,height:200,scale:2,offsetLeft:10,offsetTop:20},320,400);
 assert.deepEqual(r,{left:10,top:20,width:320,height:400,inverse:.5});
});

test("manual scan keeps advancing with injected native clock across simulated minimization",async()=>{
 const all=Array.from({length:40},(_,i)=>row(i));const scroll={scrollHeight:4000,clientHeight:400,scrollTop:3200};let mini=false,backgroundReads=0,time=0;
 const result=await scanHistoryComplete({scroller:scroll,alive:()=>true,progress:()=>{},now:()=>time,
 read:async()=>{if(mini)backgroundReads++;const start=Math.floor(scroll.scrollTop/100);return all.slice(Math.max(0,start-1),Math.min(40,start+5));},
 wait:async ms=>{time+=ms;mini=true;},maxMillis:110000});
 assert.equal(result.reason,"edges");assert.equal(result.turns.length,40);assert.ok(backgroundReads>0);assert.equal(scroll.scrollTop,3200);
});

test("35 cached turns survive a sparse 31-turn remount",()=>{
 const all=Array.from({length:35},(_,i)=>row(i));
 const subset=all.filter((_,i)=>![4,10,20,30].includes(i));
 const merged=mergeCached(all,subset);
 assert.equal(merged.compatible,true);assert.deepEqual(merged.turns.map(t=>t.id),all.map(t=>t.id));
 const cache=createTranscriptCache();cache.put("a",all,{coverage:"edges"});
 cache.put("a",subset);assert.equal(cache.get("a").rows.length,35);
});
test("a second scan pass never drops earlier turns when DOM remounts sparsely",async()=>{
 const all=Array.from({length:35},(_,i)=>row(i));
 const sparse=all.filter((_,i)=>![4,10,20,30].includes(i));
 let reads=0,time=0;const counts=[];
 const scroll={scrollHeight:400,clientHeight:400,scrollTop:0};
 const result=await scanHistoryComplete({read:()=>++reads===1?all:sparse,scroller:scroll,alive:()=>true,
 progress:n=>counts.push(n),now:()=>time,wait:async ms=>{time+=ms;},seed:sparse});
 assert.equal(result.turns.length,35);assert.deepEqual(result.turns.map(t=>t.id),all.map(t=>t.id));
 assert.ok(counts.every((n,i)=>i===0||n>=counts[i-1]));
});
test("sparse windows fill internal gaps in chronological order and flag ambiguous regions",()=>{
 const m=mergeTurns([row(1),row(3),row(5)],[row(1),row(2),row(3),row(4),row(5)],false);
 assert.deepEqual(m.turns.map(t=>t.id),[1,2,3,4,5].map(i=>"message-"+i));
 const ambiguous=mergeTurns([row(1),row(3),row(5)],[row(1),row(4),row(5)],false);
 assert.equal(ambiguous.gap,true);assert.equal(ambiguous.turns.length,4);
 const conflict=mergeTurns([row(1),row(2),row(3)],[row(3),row(1)],false);
 assert.equal(conflict.gap,true);assert.equal(conflict.turns.length,3);
});

test("39/37 alternating mixed-ID snapshots retain all actual messages without inflation",async()=>{
 const all=Array.from({length:39},(_,i)=>row(i));all[8]={...all[8],id:""};all[15]={...all[15],id:""};
 const sparse=all.filter((_,i)=>i!==8&&i!==15).map((t,i)=>i%4===0?{...t,id:""}:t);
 let reads=0,time=0;const counts=[];
 const scroll={scrollHeight:400,clientHeight:400,scrollTop:0};
 const result=await scanHistoryComplete({read:()=>++reads%2?all:sparse,scroller:scroll,alive:()=>true,
 progress:n=>counts.push(n),now:()=>time,wait:async ms=>{time+=ms;},seed:sparse});
 assert.equal(result.turns.length,39);assert.deepEqual(result.turns.map(t=>t.text),all.map(t=>t.text));
 assert.ok(counts.every((n,i)=>i===0||n>=counts[i-1]));assert.ok(reads<30);
});
test("temporary missing IDs cannot duplicate known messages or erase their stable IDs",()=>{
 const rows=[row(1),row(2),row(3),row(4)];
 const a=mergeTurns(rows,[{...row(1),id:""},row(3),{...row(4),id:""}],false);
 assert.deepEqual(a.turns.map(t=>t.id),rows.map(t=>t.id));
 const b=mergeTurns(a.turns,[row(1),row(2),row(3),row(4),row(5)],false);
 assert.equal(b.turns.length,5);
});
test("positional conversation-turn test IDs do not masquerade as stable message IDs",()=>{
 const a=new FakeElement({"data-turn":"user","data-testid":"conversation-turn-1"},"ilk");
 const b=new FakeElement({"data-turn":"user","data-testid":"conversation-turn-1"},"başka");
 assert.deepEqual(collectTurns({querySelectorAll:()=>[a,b]}).map(t=>t.id),["",""]);
});
test("blocked scroller finishes with explicit partial result instead of burning entire budget",async()=>{
 let time=0;const scroll={scrollHeight:5000,clientHeight:400,get scrollTop(){return 2000;},set scrollTop(v){}};
 const result=await scanHistoryComplete({read:()=>[row(1)],scroller:scroll,alive:()=>true,progress:()=>{},now:()=>time,wait:async ms=>{time+=ms;}});
 assert.equal(result.reason,"stalled");assert.ok(result.steps<=5);assert.equal(result.turns.length,1);
});
test("jittering height at an already reached edge does not restart the scan forever",async()=>{
 let time=0;const scroll={scrollHeight:400,clientHeight:400,scrollTop:0};
 const result=await scanHistoryComplete({read:()=>[row(1)],scroller:scroll,alive:()=>true,progress:()=>{},now:()=>time,wait:async ms=>{time+=ms;scroll.scrollHeight=scroll.scrollHeight===400?401:400;}});
 assert.equal(result.turns.length,1);assert.ok(result.steps<40);
});

test("recent chats read only original sidebar links, dedupe and retain project routes",()=>{
 const links=[
  new FakeElement({href:"/c/first?token=discard"},"First"),
  new FakeElement({href:"/g/g-p-project/c/first"},"First in project"),
  new FakeElement({href:"https://chatgpt.com/c/second"},"Second"),
  new FakeElement({href:"/share/third"},"Shared"),
  new FakeElement({href:"https://evil.test/c/other"},"External"),
  new FakeElement({href:"/c/new"},"New"),
  new FakeElement({href:"/c/empty"},"")
 ];
 let selector="";
 const result=recentChatLinks({querySelectorAll:s=>{selector=s;return links;}},"https://chatgpt.com");
 assert.ok(selector.includes("nav a[href]"));
 assert.deepEqual(result,[{title:"First in project",url:"https://chatgpt.com/g/g-p-project/c/first"},{title:"Second",url:"https://chatgpt.com/c/second"}]);
 assert.deepEqual(recentChatLinks({querySelectorAll:()=>links},"https://evil.test"),[]);
});
test("recent chat list stays bounded and preserves sidebar order",()=>{
 const links=Array.from({length:100},(_,i)=>new FakeElement({href:"/c/id-"+i},"Title "+i));
 const rows=recentChatLinks({querySelectorAll:()=>links},"https://chatgpt.com");
 assert.equal(rows.length,30);assert.equal(rows[0].title,"Title 0");assert.equal(rows[29].title,"Title 29");
});

test("history reader recognizes modern navigation roles and title attributes",()=>{
 let selector="";
 const rows=recentChatLinks({querySelectorAll:s=>{selector=s;return [new FakeElement({href:"/c/abc",title:"Named conversation"},"")]}},"https://chatgpt.com");
 assert.ok(selector.includes('[role="navigation"]'));assert.ok(selector.includes('a[data-testid^="history-item"]'));
 assert.deepEqual(rows,[{title:"Named conversation",url:"https://chatgpt.com/c/abc"}]);
});
test("history reader opens only known sidebar controls and never toggles an expanded one",()=>{
 let clicks=0;const button={getAttribute:()=>null,click:()=>clicks++,disabled:false};
 assert.equal(openRecentSidebar({querySelector:s=>s==='button[data-testid="open-sidebar-button"]'?button:null}),true);
 assert.equal(clicks,1);
 button.getAttribute=()=> "true";
 assert.equal(openRecentSidebar({querySelector:()=>button}),false);
 assert.equal(clicks,1);
 assert.equal(openRecentSidebar({querySelector:()=>null}),false);
});

test("explicit history search clicks only recognized search control",()=>{let n=0;const b={disabled:false,getAttribute:()=>null,click:()=>n++};assert.equal(openRecentSearch({querySelector:s=>s==='button[data-testid="search-chats-button"]'?b:null}),true);assert.equal(n,1);assert.equal(openRecentSearch({querySelector:()=>null}),false);});

test("chat search result links take priority over sidebar order",()=>{const results=[new FakeElement({href:"/c/search-result"},"Result")],nav=[new FakeElement({href:"/c/sidebar"},"Sidebar")];const rows=recentChatLinks({querySelectorAll:s=>s.startsWith('[role="dialog"]')?results:nav},"https://chatgpt.com");assert.deepEqual(rows.map(r=>r.title),["Result","Sidebar"]);});
