<script setup>
import { computed } from 'vue'
import { api } from './api.js'
import { useApiActions } from './useApiActions.js'

const props = defineProps({ batch: { type: Object, required: true }, history: Boolean })
const emit = defineEmits(['updated', 'unauthorized'])
const { busy, error, run } = useApiActions(emit)
const letters = computed(() => props.batch.report?.letters ?? [])
const eligibleCount = computed(() => letters.value.filter(letter => letter.blocked === false).length)
const hasBlocked = computed(() => eligibleCount.value < letters.value.length)
const requiresAll = computed(() => props.batch.allOrNothing && hasBlocked.value)
const generateLabel = computed(() => {
  if (requiresAll.value) return '整批通过后生成'
  if (hasBlocked.value) return `仅生成已通过的 ${eligibleCount.value} 封`
  return `生成全部 ${eligibleCount.value} 封内测函`
})
function generate() {
  return run('generate', async () => emit('updated', await api.generate(props.batch.id)))
}
function download() {
  return run('download', () => api.download(props.batch.id))
}
</script>

<template>
  <div class="batch-actions">
    <el-button :disabled="!!busy" @click="run('issues',()=>api.export(batch.id,'issues'))">导出异常明细</el-button>
    <el-button v-if="batch.status === 'PREVIEW'" type="primary" :loading="busy === 'generate'" :disabled="!!busy || !eligibleCount || requiresAll" @click="generate">{{ generateLabel }}</el-button>
    <el-button v-if="batch.status==='GENERATED'" :disabled="!!busy" @click="run('register',()=>api.export(batch.id,'register'))">单独下载台账</el-button>
    <el-button v-if="batch.status === 'GENERATED'" type="primary" :loading="busy === 'download'" :disabled="!!busy" @click="download">{{ history ? '下载 ZIP' : '下载内测 ZIP' }}</el-button>
    <p v-if="batch.status === 'PREVIEW' && !eligibleCount" class="hint">没有通过预检的函件。</p>
    <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
  </div>
</template>
