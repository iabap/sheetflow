<script setup>
import {ref,computed,nextTick} from 'vue'
import {api} from './api.js'
import {readTerms,previewMask} from './masking.js'

const props=defineProps({disabled:Boolean})
const emit=defineEmits(['unauthorized'])
const dialog=ref(null),shown=ref(false),loading=ref(false),saving=ref(false),loaded=ref(false)
const kept=ref([]),draft=ref(''),example=ref(''),error=ref(''),notice=ref('')
const parsed=computed(()=>readTerms(kept.value,draft.value))
const preview=computed(()=>parsed.value.error?null:previewMask(example.value,parsed.value.terms))
const count=computed(()=>parsed.value.terms.length)
let generation=0
function fail(e){
  if(e.status===401)emit('unauthorized',e.message)
  error.value=e.message
}
async function open(){
  if(props.disabled||shown.value)return
  shown.value=true
  notice.value=''
  await nextTick()
  dialog.value.showModal()
  await load()
}
async function load(){
  const call=++generation
  loading.value=true
  error.value=''
  try{
    const result=await api.masking()
    if(call!==generation)return
    if(!Array.isArray(result?.terms))throw Error('无法读取脱敏词，请重试。')
    kept.value=result.terms
    loaded.value=true
  }catch(e){if(call===generation)fail(e)}
  finally{if(call===generation)loading.value=false}
}
function reveal(){
  draft.value=[...kept.value,draft.value].filter(Boolean).join('\n')
  kept.value=[]
}
function reset(){
  generation++
  kept.value=[]
  draft.value=example.value=error.value=''
  loaded.value=shown.value=false
}
async function save(){
  if(!loaded.value||saving.value||parsed.value.error)return
  saving.value=true
  error.value=''
  try{
    const result=await api.saveMasking(parsed.value.terms)
    notice.value=result.terms.length?'已保存 '+result.terms.length+' 项':'已清空个人脱敏词'
    dialog.value.close()
  }catch(e){fail(e)}
  finally{saving.value=false}
}
</script>
<template>
<span class="mask-entry">
  <button type="button" class="link mask-open" :disabled="disabled" @click="open">脱敏规则</button>
  <small v-if="notice" role="status">{{notice}}</small>
</span>
<Teleport to="body">
  <dialog v-if="shown" ref="dialog" class="mask-settings" aria-label="脱敏规则" @cancel="saving&&$event.preventDefault()" @close="reset">
    <header><h2>脱敏规则</h2><button type="button" aria-label="关闭脱敏规则" :disabled="saving" @click="dialog.close()">×</button></header>
    <div class="mask-body">
      <h3>哪些内容会发给模型</h3>
      <dl>
        <dt>模板助手</dt>
        <dd>可见对话、业务规则、配置、表名、列名、短标签、部分代码值及结构统计。数据源名称可能来自文件名。不向模型发送原文件。获授权的模型可读取脱敏样本。开启 Python 辅助核算后，沙箱读取全表，模型可见核算数值。仅命中脱敏规则的内容会被替换。</dd>
        <dt>AI 数据体检</dt>
        <dd>只发结构与异常统计，如行列数、分组匹配数和异常位置。文件名、客户名、具体金额和明细留在工作台。</dd>
      </dl>
      <details>
        <summary>查看内置筛选规则</summary>
        <ul>
          <li>模板标签最多 24 个字符，每页最多 65 个。常见数字日期替换为省略号，过滤含连续 4 位数字、@、联系人、电话、地址、邮编及多数含“公司”的标签。模板公式和受保护的固定文字只提供位置。</li>
          <li>提取代码值时跳过姓名、客户、账号、金额、合同、编号等列。只保留由字母、数字、下划线、斜杠或短横线组成的短代码，最多 16 个字符。每表最多 8 列，每列最多 12 个不同值。</li>
          <li>参考成品在工作台比对，可发送结构、字段匹配、候选规则及差异统计。</li>
        </ul>
      </details>
      <p class="boundary">对话和配置中的姓名、公司名等不会全部自动识别。可在下方添加需要隐藏的原文。</p>
      <section>
        <div class="mask-heading"><h3>我的脱敏词</h3><small v-if="loaded">{{count}} / 100 项</small></div>
        <p>词表按账号加密保存，从下一次请求起生效。发给模型时用临时代号替换原文，工作台里的对话、原文件和导出内容不变。已发送的内容无法撤回。</p>
        <p v-if="loading" role="status">正在读取…</p>
        <template v-else-if="loaded">
          <div v-if="kept.length" class="mask-kept">
            <span>已隐藏 {{kept.length}} 项，新增时会保留</span>
            <button type="button" :disabled="saving" @click="reveal">显示原文</button>
          </div>
          <textarea v-model="draft" aria-label="自定义脱敏词" :disabled="saving" rows="4" autocomplete="off" autocorrect="off" :spellcheck="false"
            :placeholder="kept.length?'继续添加，每行一项':'每行一项，例如公司全名、联系人姓名、客户代码'"></textarea>
          <small>每行一项，每项 2–100 个字符。按原文匹配，区分大小写，同一位置优先匹配长词。删除对应行并保存即可移除。</small>
          <p v-if="parsed.error" role="alert">{{parsed.error}}</p>
          <details>
            <summary>预览替换效果</summary>
            <input v-model="example" aria-label="脱敏预览文本" maxlength="1000" autocomplete="off" :spellcheck="false" placeholder="输入一段文字试试，不会调用模型">
            <div v-if="example&&preview" class="mask-example" role="status">
              <small>匹配 {{preview.count}} 处 · 示意代号</small>
              <p>{{preview.text}}</p>
            </div>
          </details>
        </template>
        <p v-if="error" role="alert">{{error}} <button v-if="!loaded" type="button" @click="load">重新读取</button></p>
      </section>
    </div>
    <footer><button type="button" :disabled="saving" @click="dialog.close()">取消</button>
      <button type="button" class="primary" :disabled="saving||!loaded||!!parsed.error" @click="save">{{saving?'正在保存…':'保存规则'}}</button></footer>
  </dialog>
</Teleport>
</template>

<style scoped>
.mask-entry{display:inline-flex;align-items:baseline;gap:6px;flex-wrap:wrap}
.mask-entry .mask-open,.mask-settings header button{border:0;background:transparent;color:var(--green);padding:0;height:auto;box-shadow:none;min-width:0}
.mask-entry .mask-open{text-decoration:underline;text-underline-offset:3px;font:inherit;white-space:nowrap}
.mask-entry small{color:var(--green);font-size:12px}
.mask-settings{--primary:var(--green);--hover:#0b5439;width:min(574px,calc(100% - 24px));max-width:none;max-height:90dvh;padding:0;border:1px solid #d7e1db;border-radius:14px;background:white;box-shadow:0 18px 48px #12271a28;color:#12271a;overflow:hidden}
.mask-settings[open]{display:flex;flex-direction:column}
.mask-settings::backdrop{background:#0c241950}
.mask-settings header,.mask-settings footer,.mask-heading,.mask-kept{display:flex;align-items:center;justify-content:space-between;gap:8px}
.mask-settings header,.mask-settings footer{flex:none;padding:13px 22px}
.mask-settings header{border-bottom:1px solid #e4ebe7}
.mask-settings header h2{font-size:17px}
.mask-settings header button{font-size:22px;line-height:1;width:28px;height:28px}
.mask-settings footer{border-top:1px solid #e4ebe7;justify-content:flex-end}
.mask-settings button{cursor:pointer;min-height:30px}
.mask-settings button:disabled{cursor:default}
.mask-settings footer button{padding:0 16px;height:35px;border:1px solid #d1ddd6;border-radius:7px;background:white;color:#203c30}
.mask-settings footer .primary{background:var(--green);color:white;border-color:var(--green)}
.mask-settings footer .primary:disabled{opacity:.5}
.mask-body{overflow:auto;overscroll-behavior:contain;min-height:0;padding:18px 22px;color:#43554c;line-height:1.65;overflow-wrap:anywhere}
.mask-body h3{color:#13291e;font-size:14px}
.mask-body dl{display:grid;grid-template-columns:auto 1fr;gap:7px 14px;margin-top:9px}
.mask-body dt{font-weight:550;color:#1d3b2e}
.mask-body summary{cursor:pointer;color:var(--green);font-weight:550;margin-top:9px}
.mask-body ul{padding-left:19px;margin:5px 0}
.mask-body li+li{margin-top:5px}
.boundary{margin-top:10px}
.mask-body section{border-top:1px solid #e0e8e3;margin-top:15px;padding-top:14px}
.mask-heading{margin-bottom:5px}
.mask-body small{display:block;color:#5d7066;font-size:12px}
.mask-kept{margin-top:8px;font-size:12px;flex-wrap:wrap}
.mask-kept button,.mask-body p button{padding:0;border:none;background:transparent;color:var(--green);text-decoration:underline}
.mask-body textarea,.mask-body input{display:block;box-sizing:border-box;width:100%;min-width:0;margin:9px 0 5px;border:1px solid #bfcfc6;border-radius:7px;color:var(--ink);font:inherit;padding:7px 10px}
.mask-body textarea{resize:vertical;min-height:70px}
.mask-example{background:#f1f8f4;color:#105839;padding:8px 10px;margin-top:8px;border-radius:7px;white-space:pre-wrap}
.mask-body [role=alert]{margin-top:7px;color:#a3381c}
@media(max-width:480px){.mask-settings header,.mask-settings footer{padding:10px 15px}.mask-body{padding:14px 15px}.mask-body dl{grid-template-columns:1fr;gap:3px}.mask-body dd+dt{margin-top:5px}}
</style>
