import test from 'node:test'
import assert from 'node:assert/strict'
import {textExtensions} from '../src/workbookText.js'

const cell=(address,attrs={})=>({address,align:'left',across:1,down:1,borders:'',wrapText:false,...attrs})
const blank=(address,attrs)=>cell(address,{blank:true,...attrs})
const extensions=(cells,occupied=()=>false)=>textExtensions([{cells}],[64,42,56,70,90],occupied)

test('a narrow customer name may use contiguous empty columns until the next value or binding',()=>{
  const row=[cell('A3'),cell('B3',{text:'xx客户'}),blank('C3'),blank('D3'),cell('E3')]
  assert.equal(extensions(row).get('A3'),0)
  assert.equal(extensions(row).get('B3'),126)
  assert.equal(extensions(row,c=>c.address==='D3').get('B3'),56)
  assert.equal(extensions(row,c=>c.address==='C3').get('B3'),0)
  assert.equal(extensions([blank('B3'),blank('C3')],c=>c.address==='B3').get('B3'),56)
})

test('empty formula results, notes, borders and merged regions block extension',()=>{
  for(const stop of [cell('C3',{text:''}),blank('C3',{note:'说明'}),blank('C3',{borders:'l'}),
    blank('C3',{down:2}),blank('C3',{across:2})]){
    assert.equal(extensions([cell('B3'),stop]).get('B3'),0)
  }
  assert.equal(extensions([cell('B3'),blank('C3',{borders:'r'}),blank('D3')]).get('B3'),56)
  assert.equal(extensions([cell('B3',{borders:'r'}),blank('C3')]).get('B3'),0)
  // C3 is occupied by a merge starting on the previous row.
  assert.equal(extensions([cell('B3'),blank('D3')]).get('B3'),0)
})

test('respect wrapped paragraphs, merged titles, alignment and older previews',()=>{
  for(const attrs of [{wrapText:true},{wrapText:undefined},{across:2},{align:'right'},{align:'center'}])
    assert.equal(extensions([cell('B3',attrs),blank('C3')]).has('B3'),false)
  const widths=Array(27).fill(35)
  widths[26]=110
  assert.equal(textExtensions([{cells:[cell('Z3'),blank('AA3')]}],widths,()=>false).get('Z3'),110)
})
