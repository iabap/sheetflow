import test from 'node:test'
import assert from 'node:assert/strict'
import {examples} from '../src/flow.js'
import {amount,calculation,changeSummary,excludedRows,upstreamRows} from '../src/stepComparison.js'

const line=(values,...rows)=>({values,originCount:rows.length,
  origins:rows.map(row=>({source:'底稿',file:'明细.xlsx',sheet:'Sheet1',row}))})
const sample=(name,fields,rows,count=rows.length)=>({name,fields,rows,count})

test('master example follows calculated amount back through both rows of the correct contract',()=>{
  const [,group,calc]=examples.master.plan.steps
  const fields=[...group.keys,'合同金额','已开票金额']
  const a=['1','120930','示例建材','BFGY25010211'],b=['1','120930','示例建材','BFGY26020311']
  const other=['2','122497','示例投资','BFGY26020311']
  const before=sample(group.input,fields,[
    line([...a,'1000000','1000000'],3),line([...b,'600000','500000'],4),
    line([...b,'200000','500000'],5),line([...other,'650000','650000'],6)])
  const summary=sample(group.name,fields,[before.rows[0],line([...b,'800000','500000'],4,5),before.rows[3]])
  const after=sample(calc.name,[...fields,calc.as],summary.rows.map((r,i)=>({...r,values:[...r.values,i===1?'300000':'0']})))
  const stages=[before,summary,after]
  assert.deepEqual(upstreamRows(calc,stages,1),[1])
  assert.deepEqual(upstreamRows(group,stages,1),[1,2])
  assert.deepEqual(upstreamRows(group,stages,-1),[])
  const display=calculation(calc,summary,after,1)
  assert.deepEqual(display.terms.map(t=>t.value),['800,000','500,000'])
  assert.equal(display.operator,'−')
  assert.equal(display.value,'300,000')
  assert.equal(changeSummary(calc,summary,after),'新增列「未开票金额」')
})

test('filters identify exclusions by unchanged rows, including truncated and duplicate samples',()=>{
  const a=line(['001'],2),b=line(['001'],3),c=line(['002'],4)
  const input=sample('原表',['编码'],[a,b,c])
  const result=sample('保留',['编码'],[b,c])
  const step={op:'filter',name:'保留',input:'原表'}
  assert.deepEqual(excludedRows(input,result),[0])
  assert.deepEqual(upstreamRows(step,[input,result],0),[1])
  assert.deepEqual(upstreamRows(step,[{...input,count:50},result],0),[])
  const partial=sample('保留',['编码'],[b],18)
  assert.deepEqual(excludedRows({...input,count:60},partial),[0])
  assert.deepEqual(excludedRows(input,{...result,count:0,rows:[]}),[0,1,2])
  const ambiguous=sample('原表',['编码'],[b,b,c])
  assert.deepEqual(excludedRows(ambiguous,result),[])
  assert.deepEqual(upstreamRows(step,[ambiguous,result],0),[])
})

test('joins require unambiguous keys on each side; append offsets use table counts',()=>{
  const join={op:'join',name:'关联',input:'订单',right:'回款',keys:['编号'],match:['订单号']}
  const input=sample('订单',['编号'],[line(['a'],2),line(['a'],3),line(['b'],4)])
  const other=sample('回款',['订单号'],[line(['a'],5)])
  const output=sample('关联',['编号'],input.rows)
  const stages=[input,other,output]
  assert.deepEqual(upstreamRows(join,stages,0),[])
  assert.deepEqual(upstreamRows(join,stages,1,'回款'),[0])
  assert.deepEqual(upstreamRows(join,stages,2,'回款'),[])
  assert.deepEqual(upstreamRows(join,stages,2),[2])
  const append={...join,op:'append'}
  const all=[input,other,{...output,rows:[...input.rows,...other.rows],count:4}]
  assert.deepEqual(upstreamRows(append,all,3,'回款'),[0])
  assert.deepEqual(upstreamRows(append,all,3),[])
  assert.deepEqual(upstreamRows(append,all,0,'回款'),[])
})

test('calculation displays server values without reevaluating formulas or coercing text and long amounts',()=>{
  const before=sample('源表',['货号','库存'],[line(['0012','50000000'],1)])
  const after=sample('计算',['结果'],[line(['0012-A'],1)])
  const formula={op:'formula',as:'结果',arg:'IF([库存]>0,[货号]&"-A","[忽略]")'}
  const detail=calculation(formula,before,after,0)
  assert.deepEqual(detail.terms.map(t=>t.label),['库存','货号'])
  assert.equal(detail.value,'0012-A')
  const concat={op:'calc',fn:'concat',field:'货号',arg:'-A',as:'结果',constant:true}
  assert.deepEqual(calculation(concat,before,after,0).terms.map(t=>t.value),['0012','-A'])
  assert.equal(amount('-9007199254740993.1200'),'-9,007,199,254,740,993.1200')
  assert.equal(amount('0002510990'),'0002510990')
})

test('ledger follows noncontiguous movements through subtotal insertion and resets the next group',()=>{
  const step=examples.master.plan.steps[8]
  const fields=[...step.keys,step.field]
  const input=sample(step.input,fields,[line(['A','X','800'],2),line(['B','X','120'],3),line(['A','X','-50'],4)])
  const output=sample(step.name,[...fields,'借方','贷方','滚动余额'],[
    line(['A','X','800','800','','800'],2),line(['A','X','-50','','50','750'],4),
    line(['A','X','','800','50','750'],2,4),line(['B','X','120','120','','120'],3),
    line(['B','X','','120','0','120'],3)])
  assert.deepEqual(upstreamRows(step,[input,output],1),[2])
  assert.deepEqual(upstreamRows(step,[input,output],2),[0,2])
  assert.deepEqual(upstreamRows(step,[input,output],3),[1])
  const credit=calculation(step,input,output,1)
  assert.equal(credit.operator,'−')
  assert.deepEqual(credit.terms.map(t=>t.value),['800','50'])
  assert.equal(calculation(step,input,output,2).label,'本组余额')
  assert.equal(calculation(step,input,output,3).terms[0].value,'0')
})

test('separate debit and credit keep credit-only rows and negative sales distinct from totals',()=>{
  const step={name:'流水',input:'原表',op:'ledger',keys:['合同'],field:'销售',match:['回款'],fn:'columns',arg:'摘要'}
  const fields=['合同','销售','回款','摘要']
  const input=sample('原表',fields,[line(['A','-30','','红冲'],2),line(['A','','20','收款'],3)])
  const output=sample('流水',[...fields,'借方','贷方','滚动余额'],[
    line(['A','-30','','红冲','-30','','-30'],2),line(['A','','20','收款','','20','-50'],3),
    line(['A','','','A 小计','-30','20','-50'],2,3)])
  assert.deepEqual(upstreamRows(step,[input,output],1),[1])
  assert.deepEqual(upstreamRows(step,[input,output],2),[0,1])
  assert.equal(calculation(step,input,output,1).terms[2].field,'回款')
  assert.equal(calculation(step,input,output,2).label,'本组余额')
})
