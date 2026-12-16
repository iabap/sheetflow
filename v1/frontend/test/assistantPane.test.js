import test from 'node:test'
import assert from 'node:assert/strict'
import {assistantSize,defaultAssistantWidth} from '../src/assistantPane.js'

test('assistant splits the entire workspace equally, keeping the user width for restoration',()=>{
  const pref={width:446,split:false}
  assert.equal(assistantSize(1406,pref).width,446)
  pref.split=true
  for(const total of [1017,1105,1246,1406,1558])assert.equal(assistantSize(total,pref).width,total/2)
  pref.split=false
  assert.equal(assistantSize(1406,pref).width,446)
})

test('assistant drag bounds leave room for both panels and do not overwrite preferred width',()=>{
  const pref={width:810}
  assert.equal(assistantSize(1100,pref).width,560)
  assert.equal(assistantSize(1500,pref).width,810)
  assert.equal(assistantSize(1500,{width:3000}).width,900)
  assert.equal(assistantSize(1406,{width:-30}).width,320)
  assert.equal(assistantSize(1406,{width:NaN}).width,defaultAssistantWidth)
})
