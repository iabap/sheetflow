import {computed,onBeforeUnmount,shallowRef} from 'vue'
import {api} from './api.js'

export const activeJob=job=>job?.status==='QUEUED'||job?.status==='RUNNING'
export const percent=job=>job.progressTotal>0
  ?Math.max(0,Math.min(100,Math.floor(job.progressDone*100/job.progressTotal))):null
export const downloadUrl=job=>'/api/flows/runs/'+encodeURIComponent(job.runId)+'/download'

// Only one request at a time. A stopped poll cannot publish a late response.
export function pollWhile(fetchState,update,fail,delay=400){
  let stopped=false,timer
  async function tick(){
    try{
      const result=await fetchState()
      if(stopped||!update(result))return
    }catch(e){
      if(stopped)return
      fail(e)
      if(e.status===401||e.status===404)return
    }
    if(!stopped)timer=setTimeout(tick,delay)
  }
  timer=setTimeout(tick,delay)
  return ()=>{stopped=true;clearTimeout(timer)}
}

export function useFlowJob(emit,error){
  const job=shallowRef(null)
  const exporting=computed(()=>activeJob(job.value))
  let stop,closed=false
  function fail(e){
    if(e.status===401)emit('unauthorized',e.message)
    else if(e.status===404)job.value={status:'FAILED',phase:'无法读取任务',errorMessage:'请在运行记录中核对导出结果。'}
    else error.value=e.message
  }
  function update(next){
    job.value=next
    if(activeJob(next))return true
    stop?.()
    if(next.status==='COMPLETED'){
      const a=document.createElement('a')
      a.href=downloadUrl(next)
      a.download=next.outputFilename
      document.body.append(a)
      a.click()
      a.remove()
    }
    return false
  }
  async function submit(request){
    const queued=await request
    if(closed)return
    stop?.()
    if(update(queued))stop=pollWhile(()=>api.flowJob(queued.id),update,fail)
  }
  async function cancel(){
    const id=job.value.id
    try{
      const result=await api.flowJobCancel(id)
      if(!closed&&job.value?.id===id&&exporting.value)update(result)
    }catch(e){if(!closed)fail(e)}
  }
  onBeforeUnmount(()=>{closed=true;stop?.()})
  return {job,exporting,submit,cancel}
}
