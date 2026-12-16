// A template address can move after earlier detail bands expand. Only the
// engine knows which rows survived partitioning for the active file.
export function traceIndex(workbook){
  const sheets=new Map()
  for(const t of workbook?.traces||[]){
    const start=/^([A-Z]+)([1-9]\d*)$/.exec(t.start)
    if(!start||!t.input)continue
    const first=Number(start[2])
    const length=t.mode==='rows'?t.count:1
    for(let i=0;i<length&&first+i<=100;i++){
      const address=start[1]+(first+i)
      if(!sheets.has(t.sheet))sheets.set(t.sheet,new Map())
      sheets.get(t.sheet).set(address,{...t,address,
        rows:t.mode==='rows'?t.rows.slice(i,i+1):t.rows,
        total:t.mode==='rows'?1:t.count})
    }
  }
  return sheets
}

export function destinations(traces,name,row,field){
  const matches=[]
  for(const sheet of traces.values()){
    for(const entry of sheet.values()){
      if(entry.input===name&&(!field||entry.field===field)&&entry.rows.includes(row))matches.push(entry)
    }
  }
  return matches
}

// In a split trial the visible workbook covers only one group. Resolve a
// different file by the actual split key, then ask its own trace for the cell.
export function fileForRow(result,split,stage,row){
  if(!split||!result?.files||!stage?.rows[row])return -1
  const field=stage.name===split.input?split.field:split.keys?.[stage.name]||split.field
  const key=stage.rows[row].values[stage.fields.indexOf(field)]
  if(key==null||key==='')return -1
  return result.files.findIndex(f=>f.key===key)
}

export function sourceIndex(sample,origin){
  const matches=[]
  for(const [i,r] of (sample?.rows||[]).entries()){
    const at=r.origins[0]
    if(at&&r.originCount===1&&at.source===origin.source&&at.file===origin.file&&at.sheet===origin.sheet&&at.row===origin.row)matches.push(i)
  }
  return matches.length===1?matches[0]:-1
}
