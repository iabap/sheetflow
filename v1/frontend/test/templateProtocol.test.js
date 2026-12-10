import test from 'node:test'
import assert from 'node:assert/strict'
import {appendReplacement,templateRequest,JXLS} from '../src/templateProtocol.js'
const file=new File(['synthetic'],'样本.xlsx')
test('validation, preview and publish carry the same protocol and file',()=>{for(const mode of [JXLS,'ANCHOR_V1']){const v=templateRequest(42,file,mode),p=templateRequest(42,file,mode,0),pub=new FormData();appendReplacement(pub,{mode,file,valid:true});for(const body of [v,p,pub]){assert.equal(body.get('templateMode'),mode);assert.equal(body.get('template'),file)}assert.equal(p.get('rows'),'0');assert.equal(v.has('rows'),false)}})
test('inherit without a template; never publish unvalidated, unsupported or busy input',()=>{const b=new FormData();appendReplacement(b,{});assert.equal([...b].length,0);for(const state of [{file,mode:JXLS,valid:false},{file,valid:true,mode:'UNKNOWN'},{busy:true}])assert.throws(()=>appendReplacement(b,state));assert.equal([...b].length,0)})
