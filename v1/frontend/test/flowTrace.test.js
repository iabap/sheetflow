import {test} from 'node:test'
import assert from 'node:assert/strict'
import {traceIndex,destinations,fileForRow,sourceIndex} from '../src/flowTrace.js'

const line={sheet:'明细',cell:'AA8',start:'AA11',input:'汇总',field:'余额',mode:'rows',count:2,rows:[2,5]}
const total={...line,mode:'sum',cell:'AA9',start:'AA13'}
test('展开位置与分组后的来源按行号双向对应，不按单元格值猜测',()=>{
  const index=traceIndex({traces:[line,total]})
  assert.equal(index.get('明细').has('AA8'),false)
  assert.deepEqual(index.get('明细').get('AA12').rows,[5])
  assert.deepEqual(destinations(index,'汇总',5,'余额').map(t=>t.address),['AA12','AA13'])
  assert.deepEqual(destinations(index,'汇总',1,'余额'),[])
  assert.deepEqual(destinations(index,'汇总',2,'未开票'),[])
  assert.equal(index.get('明细').get('AA13').total,2)
})
test('空明细没有来源行，空合计可查看取值规则。预览最多100行',()=>{
  const index=traceIndex({traces:[{...line,count:0,rows:[]},{...total,count:0,rows:[]},{...line,start:'AA100'}]})
  assert.deepEqual([...index.get('明细').keys()],['AA13','AA100'])
  assert.deepEqual(index.get('明细').get('AA13').rows,[])
  assert.equal(traceIndex(null).size,0)
})
test('按实际拆分字段找文件，完整保留前导零',()=>{
  const stage={name:'明细',fields:['编号','客户'],rows:[{values:['1','01']}]}
  const files=[{key:'1'},{key:'01'}]
  assert.equal(fileForRow({files},{input:'底稿',field:'编号',keys:{明细:'客户'}},stage,0),1)
  assert.equal(fileForRow({files},{input:'明细',field:'编号'},stage,0),0)
  assert.equal(fileForRow({files},{input:'明细',field:'未知'},stage,0),-1)
})
test('重名文件中无法区分的原始行不跳转',()=>{
  const origin={source:'销售',file:'单据',sheet:'订单',row:5}
  const row={origins:[origin],originCount:1}
  assert.equal(sourceIndex({rows:[row]},origin),0)
  assert.equal(sourceIndex({rows:[row,row]},origin),-1)
  assert.equal(sourceIndex({rows:[row]},{...origin,sheet:'另一张表'}),-1)
})
