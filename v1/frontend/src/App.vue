<script setup>
import { defineAsyncComponent, provide, computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { api,LOGIN_PATH } from './api.js'
import {roles,hashRoute} from './platform.js'

const routes = [
  { id: 'studio', label: 'Excel 合成', component: defineAsyncComponent(()=>import('./FlowStudio.vue')) },
  { id: 'run', label: '使用模板', component: defineAsyncComponent(()=>import('./FlowRun.vue')) },
  { id: 'history', label: '运行记录', component: defineAsyncComponent(()=>import('./FlowHistory.vue')) },
  { id: 'settings', label: '系统设置', component: defineAsyncComponent(()=>import('./SystemSettings.vue')) },
]
const routeId = ref(hashRoute(location.hash).id)
const studioLink=ref(0)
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
  return id!=='studio'||grants.value.publishers.length
}))
const homeRoute = computed(() => allowed.value[0])
const activeRoute = computed(() => allowed.value.find(route => route.id === routeId.value) || homeRoute.value)
const sessionMessage = ref('')
const activePage=ref(null)
function revisit(event,id){
  if(activeRoute.value.id!==id)return
  // An editor can be open on the default route even when the URL has no hash.
  event.preventDefault()
  if(activePage.value?.showHome?.()!==false)window.scrollTo(0,0)
}
const settingsTab=ref('')
provide('settingsTab',settingsTab)
function openAccount(){settingsTab.value='account'}
function startChatSession(username){
  try{
    if(sessionStorage.getItem('flow-chat-owner')!==username)clearChats()
    sessionStorage.setItem('flow-chat-owner',username)
  }catch{}
}
function clearChats(){
  try{for(const key of Object.keys(sessionStorage))if(key.startsWith('flow-chat:'))sessionStorage.removeItem(key)}catch{}
}
async function logout(){
  if(dirty.value&&!confirm('有未保存的改动，确定退出吗？'))return
  try{await api.logout();clearChats();dirty.value=false;location.replace(LOGIN_PATH)}
  catch(e){if(e.status===401)location.replace(LOGIN_PATH);else alert(e.message)}
}
function syncRoute() {
  if(dirty.value&&!confirm('有未保存的改动。离开并放弃吗？')){
    runner=studio=null
    history.replaceState(null,'','#'+routeId.value)
    return
  }
  dirty.value=false
  if(location.hash!=='#settings')settingsTab.value=''
  routeId.value=hashRoute(location.hash).id
  if(routeId.value!=='studio')studio=null
  else if(location.hash.includes('?'))studioLink.value++
  if(routeId.value!=='run')runner=null
  window.scrollTo(0,0)
}
function unload(e){if(dirty.value){e.preventDefault();e.returnValue=''}}
onMounted(async()=>{window.addEventListener('beforeunload',unload);try{grants.value=await api.access();startChatSession(grants.value.user?.username);ready.value=true}catch(e){if(e.status===401)expire(e.message);else loadError.value=e.message}})
onBeforeUnmount(()=>window.removeEventListener('beforeunload',unload))
function expire(message) { clearChats();sessionMessage.value = message }
onMounted(() => window.addEventListener('hashchange', syncRoute))
onBeforeUnmount(() => window.removeEventListener('hashchange', syncRoute))
</script>

<template>
  <header class="topbar">
    <div class="topbar-inner">
      <a class="brand" :href="'#'+homeRoute.id" aria-label="SheetFlow 返回首页" title="返回首页" @click.exact="revisit($event,homeRoute.id)">
        <svg aria-hidden="true" viewBox="0 0 24 24" width="23" height="23"><rect x="2" y="2" width="20" height="20" rx="4" fill="var(--green)"/><path fill="none" stroke="white" stroke-width="1.4" d="M6 8h12M6 12h12M6 16h12M11 8v8"/></svg>
        SheetFlow
      </a>
      <nav aria-label="主导航">
        <a v-for="route in allowed" :key="route.id" :href="`#${route.id}`" @click.exact="revisit($event,route.id)" :aria-current="activeRoute.id === route.id ? 'page' : undefined"><svg v-if="route.id==='settings'" aria-hidden="true" viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="1.6"><path d="m10 2 4 0 1 3 3-1 2 3-2 3 2 2-1 4-3 1-1 3h-5l-1-3-3-1-1-4 2-2-2-3 2-3 3 1z"/><circle cx="12" cy="11" r="3"/></svg>{{ route.label }}</a>
      </nav>
      <div v-if="ready" class="account">
        <a href="#settings" @click="openAccount">
          <b>{{grants.user.displayName}}</b>
          <small v-if="grants.user.displayName!==roles[grants.user.role]">{{roles[grants.user.role]}}</small>
        </a>
        <button @click="logout">退出</button>
      </div>
    </div>
  </header>
  <main class="shell">
    <section v-if="sessionMessage" class="panel" aria-labelledby="signin-title">
      <h1 id="signin-title">请先登录</h1>
      <p role="alert">{{ sessionMessage }}</p>
      <a class="action-link" :href="LOGIN_PATH">登录工作台</a>
    </section>
    <p v-else-if="!ready" role="status">{{loadError||'正在读取当前主体权限…'}}</p>
    <component v-else ref="activePage" @access="grants=$event" :grants="grants" @dirty="dirty=$event" :is="activeRoute.component" :key="activeRoute.id==='studio'?'studio'+studioLink:activeRoute.id" @unauthorized="expire" />
  </main>
</template>
