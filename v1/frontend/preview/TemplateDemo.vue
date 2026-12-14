<script setup>
import TemplateReview from '../src/TemplateReview.vue'
const fixture=__M2_FIXTURES__
const mime='application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
const input=Uint8Array.from(atob(fixture.template),c=>c.charCodeAt(0))
async function verify(body){
  const data=new Uint8Array(await body.get('template').arrayBuffer())
  if(data.length!==input.length||!data.every((v,i)=>v===input[i]))throw new Error('离线预览仅支持标准模板。请在工作台的方案设置中校验自定义文件。')
}
function download(bytes,name){
  const a=document.createElement('a')
  a.href='data:'+mime+';base64,'+bytes
  a.download=name
  document.body.appendChild(a)
  a.click()
  a.remove()
}
const adapter={
  standardFile:async()=>new File([input],'询证函标准模板.xlsx',{type:mime}),
  standardTemplate:async()=>download(fixture.template,'询证函标准模板.xlsx'),
  async validateTemplate(body){await verify(body);return fixture.report},
  async viewTemplate(body){
    if(body.has('template'))await verify(body)
    return body.get('markup')==='true'?fixture.markup:fixture['view'+body.get('rows')]
  },
  async previewTemplate(body){
    if(body.has('template'))await verify(body)
    download(fixture['output'+body.get('rows')],body.get('rows')+'行样张.xlsx')
  }
}
</script>
<template>
  <main class="shell panel">
    <h1>企业往来询证函 · 模板示例</h1>
    <p class="hint">离线演示使用合成数据。自定义文件的校验、预览和发布请在工作台中完成。</p>
    <TemplateReview :profile-id="1" :adapter="adapter"/>
  </main>
</template>
