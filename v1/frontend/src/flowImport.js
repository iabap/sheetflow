import {output} from './flow.js'

export function sourceProblem(files){
  if(files.some(f=>!f.size||f.size>50*1024*1024||!/^.+[.](xlsx?|csv)$/i.test(f.name)))
    return '请选择每份不超过 50 MB 的非空 .xlsx / .xls / .csv 文件'
  if(files.length>64||files.reduce((n,f)=>n+f.size,0)>100*1024*1024)
    return '一次最多 64 份文件，合计不超过 100 MB'
  return ''
}

export function unique(name,names,max=80){
  let base=name.trim().slice(0,max).trim()||'数据'
  let value=base
  for(let n=2;names.has(value.toLowerCase());n++){
    const suffix=' '+n
    value=base.slice(0,max-suffix.length).trim()+suffix
  }
  names.add(value.toLowerCase())
  return value
}

function signature(r){
  return JSON.stringify([r.index===0?null:r.sheet,r.header,[...r.fields].sort()])
}
export function hasSameStructure(rows){
  const seen=new Set()
  for(const r of rows){
    if(!r.enabled||!r.fields.length)continue
    const key=signature(r)
    if(seen.has(key))return true
    seen.add(key)
  }
  return false
}
export function arrange(rows,combine){
  const names=new Set(),groups=new Map()
  for(const r of rows){
    const key=signature(r)
    const base=r.multiple?r.sheet:r.file.name.replace(/\.(xlsx?|csv)$/i,'')
    if(combine&&r.enabled&&r.fields.length&&groups.has(key))r.name=groups.get(key)
    else {
      r.name=unique(base,names)
      if(r.enabled&&r.fields.length)groups.set(key,r.name)
    }
  }
}

export function importPlan(rows){
  const chosen=rows.filter(r=>r.enabled),byName=new Map(),sheetNames=new Set()
  if(!chosen.length)throw Error('请选中至少一张有表头的工作表')
  const problem=sourceProblem(chosen.map(r=>r.file))
  if(problem)throw Error(problem+'，同一文件每引用一次计一份')
  for(const row of chosen){
    if(row.warning||!row.fields.length)throw Error('请检查「'+row.sheet+'」的表头行')
    const name=row.name.trim()
    if(!name)throw Error('请填写数据源名称')
    const group=byName.get(name)||[]
    if(group.length&&signature(group[0])!==signature(row))
      throw Error('「'+name+'」的表头、表头行号或工作表位置不同，请分开命名')
    group.push(row)
    byName.set(name,group)
  }
  if(byName.size>16)throw Error('一次最多 16 个数据源，请减少勾选或合并同结构的表')
  const sources=[],outputs=[],groups=[]
  for(const [name,group] of byName){
    const {sheet,header}=group[0]
    sources.push({name,sheet:group.every(r=>r.sheet===sheet)?sheet:'',header})
    groups.push(group.map(r=>r.file))
    const safe=name.replace(/[\[\]:?*\\/'\x00-\x1f]/g,' ').trim()
    outputs.push(output(unique(safe,sheetNames,31),name))
  }
  return {plan:{instructions:'',sources,steps:[],outputs},groups}
}
