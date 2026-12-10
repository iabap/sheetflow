import { ref } from 'vue'

export function useApiActions(emit) {
  const busy = ref('')
  const error = ref('')
  async function run(action, operation) {
    if (busy.value) return
    error.value = ''
    busy.value = action
    try {
      return await operation()
    } catch (failure) {
      const message = failure?.message || '操作未成功，请稍后重试。'
      if (failure?.status === 401) emit('unauthorized', message)
      else error.value = message
    } finally {
      busy.value = ''
    }
  }
  return { busy, error, run }
}
