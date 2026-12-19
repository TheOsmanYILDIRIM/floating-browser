const test=require("node:test"),assert=require("node:assert/strict");
const {words,raw,compact,estimate}=require("../app/src/main/assets/chat-tools.js");
test("Turkish Unicode tokens and local estimate",()=>{assert.deepEqual(words("İSTANBUL, ışık ve şehir!"),["istanbul","ışık","şehir"]);assert.ok(estimate("şğü")>=1);});
test("keeps user instructions, recent answers and technical facts exactly",()=>{
 const old=Array.from({length:32},(_,i)=>"Bu eski açıklama şehir görselleri ve taş yüzeylerin genel görünümüne odaklanır. "+["Görsel uyum renk dengesi sağlar.","Yüzey görünümü doğal kalır.","Yerleşim biçimleri farklılaşır."][i%3]).join("\n\n");
 const turns=[{role:"user",text:"Surları değiştirme.  \n  İki mod yeterli."},{role:"assistant",text:old+"\n\nGitHub: https://github.com/example/repo\n\ncommit abc1234\n\nBu işlem başarısız, tamamlanmadı."},...Array.from({length:5},(_,i)=>({role:i%2?"user":"assistant",text:"Son mesaj "+i+"  \n  Satır"}))];
 const out=compact(turns);assert.ok(out.length<raw(turns).length);assert.ok(out.includes(turns[0].text));assert.ok(out.includes("commit abc1234"));assert.ok(out.includes("https://github.com/example/repo"));assert.ok(out.includes("Bu işlem başarısız, tamamlanmadı."));for(const t of turns.slice(-4))assert.ok(out.includes(t.text));assert.equal(out,compact(turns));
});
test("small transcripts remain intact",()=>{const t=[{role:"user",text:"Merhaba"},{role:"assistant",text:"Tamam."}];assert.equal(compact(t),raw(t));});

test("long unbroken prose still contributes to compact",()=>{
 const old=Array.from({length:100},(_,i)=>"Yerleşim "+i+" görsel dengesi şehir dokusuna katkı sağlar.").join(" ");
 const turns=[{role:"assistant",text:old},...Array.from({length:5},(_,i)=>({role:"user",text:"Yeni "+i}))];
 const text=compact(turns);assert.ok(text.includes("Yerleşim"));assert.ok(text.length<raw(turns).length);
});
test("DOM code marker preserves entire old assistant answer",()=>{
 const code="val answer = 42\n\n"+Array.from({length:100},()=>"ordinary text with spacing").join("\n\n");
 const turns=[{role:"assistant",text:code,hasCode:true},...Array.from({length:5},(_,i)=>({role:"user",text:"Yeni "+i}))];assert.ok(compact(turns).includes(code));
});
