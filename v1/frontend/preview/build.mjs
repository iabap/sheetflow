import {build} from 'vite'
import vue from '@vitejs/plugin-vue'
import {readFile,mkdir,writeFile} from 'node:fs/promises'
import {fileURLToPath} from 'node:url'
const path=s=>fileURLToPath(new URL(s,import.meta.url))
const fixture=async name=>(await readFile(path('../../backend/samples/m1/'+name))).toString('base64')
// Display fixture metadata only after byte-for-byte equality with the bundled M1 input.
const report={valid:true,sheets:['函面','往来'],missing:[],errors:[],hits:[['CUSTOMER_NAME','函面!A2'],['CUSTOMER_CODE','函面!A3'],['TOTAL_BALANCE','函面!B4'],['CONTRACT.CONTRACT_NO','函面!A6'],['CONTRACT.RECEIVABLE_BALANCE','函面!B6'],['LEDGER.GL_ACCOUNT','往来!A1'],['LEDGER.AMOUNT','往来!B1']].map(([key,cell])=>({key,cell}))}
const bundle=await build({configFile:false,plugins:[vue()],define:{'process.env.NODE_ENV':'"production"',__M2_FIXTURES__:JSON.stringify({report,template:await fixture('合成母版.xlsx'),output:await fixture('三行合同样张.xlsx')})},build:{write:false,lib:{entry:path('main.js'),formats:['iife'],name:'TemplateReviewDemo'}}})
const outputs=[bundle].flat().flatMap(o=>o.output),js=outputs.find(o=>o.type==='chunk').code,css=outputs.filter(o=>o.fileName.endsWith('.css')).map(o=>o.source).join('\n')
const target=path('../preview-output/');await mkdir(target,{recursive:true});await writeFile(path('../preview-output/index.html'),`<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>询证函 · 母版核对（隔离预览）</title><style>${css}</style><body><div id="app"></div><script>${js.replace(/<\/script/gi,'<\\/script')}</script></body></html>`)
