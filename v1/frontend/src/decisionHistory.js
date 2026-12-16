// The model uses the exact, numbered question/answer transcript. Keep the
// original choice boundaries for display, including slashes inside an option.
export function captureDecision(id,card,answers,supplement){
  const items=card.questions.map(q=>{
    const {selected=[],custom=''}=answers[q.id]||{}
    return {question:q.question,selected:[...selected],custom:custom.trim(),
      others:(q.options||[]).filter(o=>!selected.includes(o))}
  })
  return {id,items,supplement}
}

const texts=values=>Array.isArray(values)&&values.length<=6&&values.every(s=>typeof s==='string')
export function retainedDecisions(turns,messages){
  if(!Array.isArray(turns))return []
  const ids=new Set(messages.filter(m=>m.role==='user').map(m=>m.id))
  return turns.filter(t=>t&&typeof t.id==='string'&&ids.has(t.id)&&typeof t.supplement==='string'&&
    Array.isArray(t.items)&&t.items.length>0&&t.items.length<=4&&t.items.every(q=>q&&
      typeof q.question==='string'&&texts(q.selected)&&typeof q.custom==='string'&&texts(q.others)))
}

// Old sessions only stored the two flattened messages. Require matching
// numbering AND the identical question before treating a pair as a card.
function legacyDecision(prompt,reply){
  if(!reply.startsWith('1. ')||!prompt.includes('\n1. '))return
  const start=prompt.lastIndexOf('\n1. ')
  const lines=prompt.slice(start+1).split('\n'),answers=reply.split('\n')
  if(lines.length>4||answers.length<lines.length)return
  const items=[]
  for(const [i,line] of lines.entries()){
    const prefix=(i+1)+'. ',response=answers[i]
    if(!line.startsWith(prefix)||!response.startsWith(prefix))return
    const colon=response.lastIndexOf('：',line.length)
    let end=colon
    while(end>=prefix.length&&!line.startsWith(response.slice(0,end)+' '))end=response.lastIndexOf('：',end-1)
    if(end<=prefix.length||!response.slice(end+1).trim())return
    const choices=line.slice(end+1).split(' / ').filter(Boolean)
    const selected=[]
    let custom=response.slice(end+1)
    while(custom){
      const hit=choices.filter(v=>custom===v||custom.startsWith(v+'、')).sort((a,b)=>b.length-a.length)[0]
      if(!hit)break
      selected.push(hit)
      custom=custom.slice(hit.length+1)
    }
    items.push({question:line.slice(prefix.length,end),selected,custom,others:choices.filter(o=>!selected.includes(o))})
  }
  return {items,supplement:answers.slice(lines.length).join('\n')}
}

export function displayThread(messages,turns,active){
  const entries=[]
  const byId=new Map(turns.map(t=>[t.id,t]))
  for(let i=0;i<messages.length;i++){
    const msg=messages[i],reply=messages[i+1]
    if(msg.role==='assistant'&&reply?.role==='user'){
      const editing=active?.questions?.length&&active.submittedId===reply.id
      const turn=byId.get(reply.id)||legacyDecision(msg.content,reply.content)
      if(editing||turn){
        // On a failed trial the questions are still editable. Don't repeat
        // the submitted copy above them; retain the separate user supplement.
        if(!editing)entries.push({id:msg.id,items:turn.items})
        const content=editing?active.supplement:turn.supplement
        if(content)entries.push({...reply,content})
        i++
        continue
      }
    }
    if(active?.questions?.length&&i===messages.length-1&&msg.role==='assistant'&&msg.content===active.message)continue
    entries.push(msg)
  }
  return entries
}
