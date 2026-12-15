import { computed, onMounted, onUnmounted, ref } from 'vue'
import { describe, getPublicActivity, registrationClosedReason } from './activities.js'

// 投屏、宣传页和报名页都读取服务端的当前状态，不把手机号或姓名存在浏览器存储中。
export function usePublicActivity(code, { title = '', interval = 30000, paused = () => false } = {}) {
  const detail = ref(null)
  const activity = computed(() => detail.value?.activity)
  const closedReason = computed(() => activity.value ? registrationClosedReason(activity.value) : '')
  const loading = ref(true)
  const failure = ref('')
  const retry = ref(false)
  const stale = ref(false)
  let sequence = 0
  let inFlight = false
  let timer

  async function load(silent = false) {
    if (silent && (document.hidden || inFlight || paused())) return
    const request = ++sequence
    inFlight = true
    if (!silent) {
      loading.value = !detail.value
      failure.value = ''
    }
    try {
      const result = await getPublicActivity(code)
      if (request !== sequence || (silent && paused())) return
      detail.value = result
      document.title = title + result.activity.name
      failure.value = ''
      stale.value = false
    } catch (e) {
      if (request !== sequence || (silent && paused())) return
      retry.value = ![404, 410].includes(e.status)
      if (retry.value && detail.value) {
        stale.value = true
      } else {
        detail.value = null
        document.title = '高校学生活动管理系统'
        failure.value = describe(e)
      }
    } finally {
      if (request === sequence) {
        inFlight = false
        loading.value = false
      }
    }
  }
  const refresh = () => load(true)
  function restore(event) {
    if (event.persisted) refresh()
  }
  onMounted(() => {
    load()
    timer = setInterval(refresh, interval)
    window.addEventListener('pageshow', restore)
    window.addEventListener('online', refresh)
    document.addEventListener('visibilitychange', refresh)
  })
  onUnmounted(() => {
    sequence++
    clearInterval(timer)
    window.removeEventListener('pageshow', restore)
    window.removeEventListener('online', refresh)
    document.removeEventListener('visibilitychange', refresh)
  })
  return { activity, detail, closedReason, loading, failure, retry, stale, load }
}
