import test from 'node:test'
import assert from 'node:assert/strict'
import {money,issuesFor,classification} from '../src/report.js'
test('report keeps precise decimal strings and distinguishes zero from missing',()=>{assert.equal(money('99999999999999999.01'),'99,999,999,999,999,999.01');assert.equal(money('-50'),'-50.00');assert.equal(money('0.00'),'0.00');assert.equal(money(null),'—')})
test('row numbers are source-specific; shared warnings are not posted amounts',()=>{const l={group:'A',arLines:[{row:4}],ledgerLines:[],blocked:false};const issues=[{source:'ar',row:4},{source:'ledger',row:4},{source:'ledger',row:2,groups:['A','B']}];assert.deepEqual(issuesFor(l,issues),[issues[0],issues[2]]);assert.equal(classification(l,[issues[2]]),'告警');assert.equal(classification({...l,blocked:true},issues),'阻断')})
