// Keep plan indices for editing. A two-input operation starts its own group so it
// isn't shown as belonging only to the first source, or duplicated under both.
export function stepTree(plan,section,index){
  const nodes=[],byName=new Map(),children=new Map(),roots=[]
  const add=(key,i,item,inputs)=>{
    const name=item.name
    const parents=inputs.map(input=>byName.get(input))
    const node={key,index:i,name,op:item.op,inputs,parents:parents.filter(Boolean),
      number:key==='steps'?String(i+1).padStart(2,'0'):'',
      active:key===section&&i===index}
    if(!name||byName.has(name))node.issue=name?'名称重复':'名称为空'
    else if(parents.some(p=>!p))node.issue='检查输入'
    nodes.push(node)
    children.set(node,[])
    node.root=parents.length!==1||!parents[0]
    if(!node.root)children.get(parents[0]).push(node)
    else roots.push(node)
    if(name)byName.set(name,byName.has(name)?null:node)
  }
  plan.sources.forEach((s,i)=>add('sources',i,s,[]))
  plan.steps.forEach((s,i)=>add('steps',i,s,['join','append','reconcile'].includes(s.op)?[s.input,s.right]:[s.input]))

  // Only earlier nodes can be inputs. Trace in each direction separately so a
  // shared ancestor doesn't light up unrelated siblings.
  for(const node of nodes){
    node.downstream=node.parents.some(p=>p.active||p.downstream)
  }
  for(let i=nodes.length-1;i>=0;i--){
    const node=nodes[i]
    if(node.active||node.upstream)for(const p of node.parents)p.upstream=true
  }
  const rows=[]
  function visit(node,depth,guides,fork=false){
    const list=children.get(node)
    const branch=list.length>1
    rows.push({...node,depth,guides,fork,continues:!!list.length})
    list.forEach((child,i)=>visit(child,depth+Number(branch),
      i<list.length-1?[...guides,depth]:guides,branch))
  }
  for(const root of roots)visit(root,0,[])
  return rows
}
