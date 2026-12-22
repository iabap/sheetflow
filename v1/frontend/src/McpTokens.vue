<script setup>
import {computed,onMounted,ref} from 'vue'
import {api} from './api.js'
import {mcpConfig,timestamp} from './platform.js'
import {useApiActions} from './useApiActions.js'

const props=defineProps({subjects:Array})
const emit=defineEmits(['unauthorized'])
const {error,busy,run}=useApiActions(emit)
const tokens=ref([]),name=ref(''),days=ref(90),created=ref(null),notice=ref('')
const script=ref('/absolute/path/v1/mcp/sheetflow-mcp.mjs'),subject=ref(props.subjects[0]||'')
const config=computed(()=>mcpConfig(window.location.origin,script.value,created.value.token,subject.value))
async function refresh(){tokens.value=await api.tokens()}
onMounted(()=>run('load',refresh))
function create(){
  run('create',async()=>{
    notice.value=''
    created.value=await api.createToken({name:name.value.trim(),expiresDays:days.value||undefined})
    name.value=''
    await refresh()
  })
}
function revoke(item){
  if(!confirm('撤销「'+item.name+'」？使用此令牌的客户端会立即失去访问权限。'))return
  run('revoke',async()=>{
    await api.revokeToken(item.id)
    if(created.value?.id===item.id)created.value=null
    notice.value='已撤销「'+item.name+'」。'
    await refresh()
  })
}
async function copy(value){
  try{await navigator.clipboard.writeText(value);notice.value='已复制到剪贴板。'}
  catch{notice.value='浏览器无法访问剪贴板，请选中文本手动复制。'}
}
function expired(item){return item.expiresAt&&Date.parse(item.expiresAt)<=Date.now()}
</script>
<template>
  <section aria-label="MCP 访问令牌">
    <h3>MCP 访问令牌</h3>
    <small>允许本地 MCP 客户端读取可见模板、上传文件试算和同步个人草稿。每人最多 10 个有效令牌。</small>
    <form v-if="!created" @submit.prevent="create">
      <label>令牌名称<input required v-model="name" maxlength="80" placeholder="例如，办公电脑上的 Codex"></label>
      <label>有效天数<input type="number" v-model.number="days" min="1" max="3650" placeholder="留空长期有效"></label>
      <button class="primary" :disabled="!!busy||!name.trim()">创建令牌</button>
    </form>
    <div v-else class="secret">
      <b>仅显示一次，请妥善保存令牌和配置。</b>
      <div class="row"><code>{{created.token}}</code><button @click="copy(created.token)">复制令牌</button></div>
      <label>本地脚本绝对路径<input v-model="script" spellcheck="false"></label>
      <label v-if="subjects.length">默认主体<select v-model="subject">
        <option value="">调用时指定</option><option v-for="code in subjects" :key="code">{{code}}</option>
      </select></label>
      <details open>
        <summary>MCP 客户端配置 · Node.js 18+</summary>
        <pre>{{config}}</pre>
      </details>
      <div class="row"><button @click="copy(config)">复制 JSON 配置</button>
        <button class="primary" @click="created=null;notice=''">已保存，关闭</button></div>
    </div>
    <p v-if="error" role="alert" class="bad">{{error}}</p>
    <p role="status">{{notice}}</p>
    <div class="table-scroll" v-if="tokens.length">
      <table>
        <thead><tr><th>名称 / 前缀</th><th>创建时间</th><th>最后使用</th><th>到期时间</th><th>状态 / 操作</th></tr></thead>
        <tbody><tr v-for="item in tokens" :key="item.id">
          <td>{{item.name}}<br><code>{{item.prefix}}…</code></td>
          <td>{{timestamp(item.createdAt)}}</td>
          <td>{{item.lastUsedAt?timestamp(item.lastUsedAt):'尚未使用'}}</td>
          <td>{{item.expiresAt?timestamp(item.expiresAt):'长期有效'}}</td>
          <td><small v-if="item.revoked">已撤销</small><small v-else-if="expired(item)">已过期</small>
            <button v-else :disabled="!!busy" @click="revoke(item)">撤销</button></td>
        </tr></tbody>
      </table>
    </div>
  </section>
</template>
<style scoped>
section{border-block:1px solid #e1e9e5;padding:6px 0 20px;min-width:0}
form,.row{display:flex;flex-wrap:wrap;align-items:end;gap:12px}
form,.secret,.table-scroll{margin-top:14px}
label,.secret{display:grid;gap:6px;min-width:0;color:var(--secondary)}
form label:first-child{flex:1 1 210px}
input{min-width:0;width:100%}
.secret{background:var(--soft);padding:16px;border-radius:8px;gap:12px;grid-template-columns:minmax(0,1fr)}
.row{align-items:center;justify-content:space-between}
pre{background:#fff;padding:12px;border-radius:6px;white-space:pre-wrap;overflow-wrap:anywhere}
code,td:first-child{overflow-wrap:anywhere}
table{min-width:640px}
td:first-child{max-width:210px;white-space:normal}
p:not(:empty){margin-top:10px}
</style>
