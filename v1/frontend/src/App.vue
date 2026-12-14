<script setup>
import { defineAsyncComponent, provide, computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api,LOGIN_PATH } from './api.js'
import NewBatch from './NewBatch.vue'
import BatchHistory from './BatchHistory.vue'
import ProfileSettings from './ProfileSettings.vue'

const routes = [
  { id: 'studio', label: 'Excel 合成', component: defineAsyncComponent(()=>import('./FlowStudio.vue')) },
  { id: 'run', label: '使用模板', component: defineAsyncComponent(()=>import('./FlowRun.vue')) },
  { id: 'new', label: '询证函批次', component: NewBatch },
  { id: 'history', label: '批次记录', component: BatchHistory },
  { id: 'settings', label: '询证函设置', component: ProfileSettings },
]
const routeId = ref(location.hash.slice(1))
let transfer=null
provide('batchTransfer',{
  send(packet){transfer=packet;location.hash='new'},
  take(){const packet=transfer;transfer=null;return packet}
})
let runner=null,studio=null
provide('flowHandoff',{
  toRunner(packet){runner=packet;location.hash='run'},
  takeRunner(){const packet=runner;runner=null;return packet},
  toStudio(packet){studio=packet;location.hash='studio'},
  takeStudio(){const packet=studio;studio=null;return packet}
})
const grants=ref({publishers:[],operators:[]}), ready=ref(false), loadError=ref(''), dirty=ref(false)
const allowed=computed(()=>routes.filter(({id})=>{
  if(id==='run')return grants.value.operators.length||grants.value.publishers.length
  return !['settings','studio'].includes(id)||grants.value.publishers.length
}))
const activeRoute = computed(() => allowed.value.find(route => route.id === routeId.value) || allowed.value[0])
const sessionMessage = ref('')
const wide=computed(()=>['studio','run'].includes(activeRoute.value?.id))
function syncRoute() {
  if(dirty.value&&!confirm('有未保存的改动。离开并放弃吗？')){
    transfer=runner=studio=null
    history.replaceState(null,'','#'+routeId.value)
    return
  }
  dirty.value=false
  routeId.value=location.hash.slice(1)
  if(routeId.value!=='new')transfer=null
  if(routeId.value!=='studio')studio=null
  if(routeId.value!=='run')runner=null
}
function unload(e){if(dirty.value){e.preventDefault();e.returnValue=''}}
onMounted(async()=>{window.addEventListener('beforeunload',unload);try{grants.value=await api.access();ready.value=true}catch(e){if(e.status===401)expire(e.message);else loadError.value=e.message}})
onBeforeUnmount(()=>window.removeEventListener('beforeunload',unload))
function expire(message) { sessionMessage.value = message }
onMounted(() => window.addEventListener('hashchange', syncRoute))
onBeforeUnmount(() => window.removeEventListener('hashchange', syncRoute))
</script>

<template>
  <header class="topbar">
    <div class="topbar-inner" :class="{wide}">
      <div class="brand"><svg aria-hidden="true" viewBox="0 0 24 24" width="23" height="23"><rect x="2" y="2" width="20" height="20" rx="4" fill="var(--green)"/><path fill="none" stroke="white" stroke-width="1.4" d="M6 8h12M6 12h12M6 16h12M11 8v8"/></svg>Excel 工作台 <span class="badge">V1 内测</span></div>
      <nav aria-label="主导航">
        <a v-for="route in allowed" :key="route.id" :href="`#${route.id}`" :aria-current="activeRoute.id === route.id ? 'page' : undefined"><svg v-if="route.id==='settings'" aria-hidden="true" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.6"><path d="m10 2 4 0 1 3 3-1 2 3-2 3 2 2-1 4-3 1-1 3h-5l-1-3-3-1-1-4 2-2-2-3 2-3 3 1z"/><circle cx="12" cy="11" r="3"/></svg>{{ route.label }}</a>
      </nav>
    </div>
  </header>
  <main class="shell" :class="{wide}">
    <section v-if="sessionMessage" class="panel" aria-labelledby="signin-title">
      <h1 id="signin-title">请先登录</h1>
      <p role="alert">{{ sessionMessage }}</p>
      <a class="action-link" :href="LOGIN_PATH">登录工作台</a>
    </section>
    <p v-else-if="!ready" role="status">{{loadError||'正在读取当前主体权限…'}}</p>
    <component v-else :grants="grants" @dirty="dirty=$event" :is="activeRoute.component" :key="activeRoute.id" @unauthorized="expire" />
  </main>
</template>
