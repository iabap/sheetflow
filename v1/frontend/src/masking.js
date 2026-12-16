// Mirrors the personal vocabulary validator. Preview stays in this tab and
// uses illustrative markers, never the reversible aliases used on the wire.
export function readTerms(saved,draft){
  const terms=[...new Set([...saved,...draft.split(/\r\n?|\n/)].map(s=>s.trim()).filter(Boolean))]
  if(terms.length>100)return {terms,error:'最多保存 100 项，请减少词条。'}
  const invalid=terms.findIndex(s=>[...s].length<2||[...s].length>100||/[\p{Cc}\p{Cs}\p{Zl}\p{Zp}]/u.test(s))
  return {terms,error:invalid<0?'':'第 '+(invalid+1)+' 项应为 2–100 个字符，不能包含控制字符。'}
}

export function previewMask(text,terms){
  if(!text||!terms.length)return {text,count:0}
  const words=[...terms].sort((a,b)=>b.length-a.length).map(t=>t.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'))
  const markers=new Map()
  let count=0
  const masked=text.replace(new RegExp(words.join('|'),'gu'),word=>{
    if(!markers.has(word))markers.set(word,'〔隐藏'+(markers.size+1)+'〕')
    count++
    return markers.get(word)
  })
  return {text:masked,count}
}
