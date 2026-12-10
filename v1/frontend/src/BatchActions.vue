<script setup>
import { api } from './api.js'
import { useApiActions } from './useApiActions.js'

const props = defineProps({ batch: { type: Object, required: true }, eligibleCount: { type: Number, required: true }, readOnly:Boolean, allOrNothing:Boolean })
const emit = defineEmits(['updated', 'unauthorized'])
const { busy, error, run } = useApiActions(emit)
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
    <el-button v-if="!readOnly && batch.status === 'PREVIEW'" type="primary" :loading="busy === 'generate'" :disabled="!!busy || !eligibleCount || (allOrNothing && eligibleCount<batch.report.letters.length)" @click="generate">{{eligibleCount<batch.report.letters.length?(allOrNothing?'整批通过后生成':`仅生成已通过的 ${eligibleCount} 封`):`生成全部 ${eligibleCount} 封内测函`}}</el-button>
    <el-button v-if="batch.status==='GENERATED'" :disabled="!!busy" @click="run('register',()=>api.export(batch.id,'register'))">单独下载台账</el-button>
    <el-button v-if="batch.status === 'GENERATED'" type="primary" :loading="busy === 'download'" :disabled="!!busy" @click="download">{{readOnly?'下载 ZIP':'下载内测 ZIP'}}</el-button>
    <p v-if="batch.status === 'PREVIEW' && !eligibleCount" class="hint">没有通过预检的函件。</p>
    <p v-if="error" class="inline-error" role="alert">{{ error }}</p>
  </div>
</template>
