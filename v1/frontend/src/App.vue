<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api,LOGIN_PATH } from './api.js'
import NewBatch from './NewBatch.vue'
import BatchHistory from './BatchHistory.vue'
import ProfileSettings from './ProfileSettings.vue'

const routes = [
  { id: 'new', label: '新建批次', component: NewBatch },
  { id: 'history', label: '批次记录', component: BatchHistory },
  { id: 'settings', label: '方案设置', component: ProfileSettings },
]
const routeId = ref(location.hash.slice(1))
const grants=ref({publishers:[],operators:[]}), ready=ref(false), loadError=ref(''), dirty=ref(false)
const allowed=computed(()=>routes.filter(r=>r.id!=='settings'||grants.value.publishers.length))
const activeRoute = computed(() => allowed.value.find(route => route.id === routeId.value) || routes[0])
const sessionMessage = ref('')
function syncRoute() { if(dirty.value&&!confirm('有未发布的改动。离开并放弃吗？')){history.replaceState(null,'','#'+routeId.value);return} dirty.value=false;routeId.value = location.hash.slice(1) }
function unload(e){if(dirty.value){e.preventDefault();e.returnValue=''}}
onMounted(async()=>{window.addEventListener('beforeunload',unload);try{grants.value=await api.access();ready.value=true}catch(e){if(e.status===401)expire(e.message);else loadError.value=e.message}})
onBeforeUnmount(()=>window.removeEventListener('beforeunload',unload))
function expire(message) { sessionMessage.value = message }
onMounted(() => window.addEventListener('hashchange', syncRoute))
onBeforeUnmount(() => window.removeEventListener('hashchange', syncRoute))
</script>

<template>
  <header class="topbar">
    <div class="topbar-inner">
      <div class="brand"><svg aria-hidden="true" viewBox="0 0 24 24" width="21" height="21"><path fill="currentColor" d="M2 4h20v16H2z"/><path fill="none" stroke="white" stroke-width="1.5" d="m3 6 9 7 9-7"/></svg>询证函生成器 <span class="badge">V1 内测</span></div>
      <nav aria-label="主导航">
        <a v-for="route in allowed" :key="route.id" :href="`#${route.id}`" :aria-current="activeRoute.id === route.id ? 'page' : undefined"><svg v-if="route.id==='settings'" aria-hidden="true" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.6"><path d="m10 2 4 0 1 3 3-1 2 3-2 3 2 2-1 4-3 1-1 3h-5l-1-3-3-1-1-4 2-2-2-3 2-3 3 1z"/><circle cx="12" cy="11" r="3"/></svg>{{ route.label }}</a>
      </nav>
    </div>
  </header>
  <div class="scope" role="note">仅限合成数据内测 · 请勿上传真实 SAP 或客户数据 · 不生成正式函号，不得正式发函</div>
  <main class="shell">
    <section v-if="sessionMessage" class="panel" aria-labelledby="signin-title">
      <h1 id="signin-title">请先登录</h1>
      <p role="alert">{{ sessionMessage }}</p>
      <a class="action-link" :href="LOGIN_PATH">登录工作台</a>
    </section>
    <p v-else-if="!ready" role="status">{{loadError||'正在读取当前主体权限…'}}</p>
    <component v-else :grants="grants" @dirty="dirty=$event" :is="activeRoute.component" :key="activeRoute.id" @unauthorized="expire" />
  </main>
</template>
