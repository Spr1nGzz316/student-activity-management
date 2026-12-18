import { computed, onMounted, onUnmounted, ref, shallowRef } from 'vue'
import { UserMessage } from './auth.js'
import { runDemo } from './activityDemos.js'

const active = ['preparing', 'racing', 'verifying', 'ending', 'saving', 'applying', 'cleaning']

export function useConcurrencyDemo(initial, onUpdate, onUnavailable) {
  const state = shallowRef(initial)
  const loading = ref('')
  const problem = ref('')
  const activeRound = computed(() => active.includes(state.value.phase))
  const busy = computed(() => !!loading.value || activeRound.value)
  let timer, pending, disposed = false

  function schedule() {
    clearTimeout(timer)
    if (!disposed && activeRound.value && !problem.value && !document.hidden) timer = setTimeout(request, 1500)
  }
  async function request(action = 'state') {
    if (disposed || pending || (action !== 'state' && (problem.value || activeRound.value))) return false
    clearTimeout(timer)
    const controller = new AbortController()
    pending = controller
    loading.value = action
    const { signal } = controller
    const deadline = setTimeout(() => controller.abort(), action === 'state' ? 12000 : 45000)
    try {
      const next = await runDemo(state.value, action, signal)
      if (controller !== pending) return false
      state.value = next
      problem.value = ''
      // 看状态、核对名单和写入都取回最新一轮；写成功后刷新同一行。
      onUpdate?.(next, action)
      return true
    } catch (e) {
      if (controller === pending) {
        // A missing round, including one already cleaned in another window, is not retryable.
        // A 403 on a command may be an expired CSRF token; keep the read-only refresh available.
        if (e.status === 404 || (action === 'state' && e.status === 403)) onUnavailable?.()
        else problem.value = e instanceof UserMessage ? e.message :
          (signal.aborted ? '请求超时。' : '网络连接异常。') + '请同步本轮进度，操作不会自动重发。'
      }
      return false
    } finally {
      clearTimeout(deadline)
      if (controller === pending) {
        pending = null
        loading.value = ''
        schedule()
      }
    }
  }

  function resume() {
    if (document.hidden) clearTimeout(timer)
    else if (activeRound.value && !problem.value) request()
  }
  onMounted(() => {
    schedule()
    document.addEventListener('visibilitychange', resume)
  })
  onUnmounted(() => {
    disposed = true
    clearTimeout(timer)
    pending?.abort()
    pending = null
    document.removeEventListener('visibilitychange', resume)
  })
  return { state, loading, busy, problem, request }
}
