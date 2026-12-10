<script setup>
import { ref } from 'vue'
import TemplateReview from '../src/TemplateReview.vue'
const panel=ref(null), busy=ref(false)
const fixture=__M2_FIXTURES__
const bytes=s=>Uint8Array.from(atob(s),c=>c.charCodeAt(0))
const input=bytes(fixture.template)
function sample(){return new File([input],'合成母版.xlsx',{type:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'})}
async function verify(body){const data=new Uint8Array(await body.get('template').arrayBuffer());if(data.length!==input.length||!data.every((v,i)=>v===input[i]))throw new Error('此离线预览只支持内置合成母版。其他母版需在接入 M1 后端的试用环境中核验。')}
const adapter={async validateTemplate(body){await verify(body);return fixture.report},async previewTemplate(body){await verify(body);const a=document.createElement('a');a.href='data:application/vnd.openxmlformats-officedocument.spreadsheetml.sheet;base64,'+fixture.output;a.download='三行合同样张.xlsx';document.body.appendChild(a);a.click();a.remove()}}
</script>
<template><main><header class="banner"><small>询证函工作台 · M2 交互预览</small><h1>核对 Excel 母版</h1><p>不用登录，也不连接试用数据库。使用已验证的合成样例体验校验和下载；此页不会发布方案。</p><button type="button" :disabled="busy" @click="panel.selectFile(sample())">试用内置合成母版</button></header><TemplateReview ref="panel" :profile-id="1" :adapter="adapter" @state="busy=$event.busy" /></main></template>
<style>body{margin:0;background:#f4f7f8;color:#173544;font:15px/1.5 system-ui,sans-serif}main{max-width:900px;margin:0 auto;padding:24px 16px}.banner{background:#163a47;color:white;padding:20px 26px;border-radius:8px;margin-bottom:14px}.banner h1{font-size:26px;margin:5px 0}.banner p{max-width:70ch}.banner button{background:#fff;color:#115260;font:inherit;font-weight:650;border:0;border-radius:4px;padding:8px 16px;cursor:pointer}</style>
