import {computed,ref} from 'vue'
import {arrange,sourceProblem,unique} from './flowImport.js'

export function sourceQueue(inspect,onUnauthorized){
  const jobs=ref([])
  const rows=computed(()=>jobs.value.flatMap(job=>job.rows))
  const pending=computed(()=>jobs.value.some(j=>j.state==='queued'||j.state==='running'))
  const visible=computed(()=>jobs.value.filter(j=>j.state!=='done'))
  let next=0,stopped=false,drained
  function add(files){
    const valid=[],invalid=[]
    for(const file of files){
      if(sourceProblem([file]))invalid.push(file)
      else valid.push(file)
    }
    const error=sourceProblem([...jobs.value.map(j=>j.file),...valid])
    if(error)return error
    for(const file of valid)jobs.value.push({id:++next,file,state:'queued',rows:[]})
    pump()
    return invalid.length?invalid.map(f=>f.name).join('、')+' · '+sourceProblem(invalid):''
  }
  function retry(job){
    if(job.state!=='failed')return
    job.state='queued'
    job.error=''
    pump()
  }
  function remove(job){
    jobs.value=jobs.value.filter(j=>j!==job)
  }
  function removeRow(row){
    const job=jobs.value.find(j=>j.rows.includes(row))
    job.rows.splice(job.rows.indexOf(row),1)
    if(!job.rows.length)remove(job)
  }
  function pump(){
    if(stopped)return
    let slots=3-jobs.value.filter(j=>j.state==='running').length
    for(const job of jobs.value){
      if(slots===0)break
      if(job.state!=='queued')continue
      slots--
      run(job)
    }
    if(!pending.value){
      // Assign automatic names in selection order, preserving manual edits on earlier imports.
      const copies=rows.value.map(row=>({...row}))
      arrange(copies,true)
      const names=new Map(),used=new Set()
      for(const row of rows.value)if(row.assigned)used.add(row.name.trim().toLowerCase())
      copies.forEach(({name},i)=>{
        if(rows.value[i].assigned&&!names.has(name))names.set(name,rows.value[i].name)
      })
      copies.forEach(({name},i)=>{
        const row=rows.value[i]
        if(row.assigned)return
        if(!names.has(name))names.set(name,unique(name,used))
        row.name=names.get(name)
        row.assigned=true
      })
      drained?.()
      drained=null
    }
  }
  async function run(job){
    job.state='running'
    job.percent=0
    try{
      const sheets=await inspect(job.file,p=>job.percent=p)
      if(!sheets.length)throw Error('没有可识别的工作表')
      job.rows=sheets.map((s,index)=>({...s,index,file:job.file,multiple:sheets.length>1,enabled:!s.hidden&&!s.warning}))
      arrange(job.rows,true)
      job.state='done'
    }catch(e){
      job.state='failed'
      job.error=e.message
      if(e.status===401&&!stopped){stopped=true;drained?.();onUnauthorized(e.message)}
    }
    pump()
  }
  return {jobs,rows,pending,visible,add,retry,remove,removeRow,
    stop(){stopped=true;drained?.()},
    idle(){return pending.value&&!stopped?new Promise(resolve=>{drained=resolve}):Promise.resolve()}}
}
