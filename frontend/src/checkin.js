import { computed, onMounted, onUnmounted, ref } from 'vue'
import { describe, getCheckin, posterUrl } from './activities.js'
import { UserMessage } from './auth.js'

export const labels = {
  UNSET: '未设置', SCHEDULED: '待开始', OPEN: '签到中', STOPPED: '已结束', ENDED: '已结束'
}

// requestedAt 是单调时钟的请求发出时刻。扣除传输耗时，也不受设备调时影响。
export function deadline(until, serverTime, requestedAt) {
  return requestedAt + (Date.parse(until + '+08:00') - Date.parse(serverTime + '+08:00'))
}

export function locate() {
  if (!window.isSecureContext || !navigator.geolocation) {
    throw new UserMessage('此页面暂时无法定位，请使用手机浏览器打开安全链接并允许定位。')
  }
  return new Promise((resolve, reject) => navigator.geolocation.getCurrentPosition(
    ({ coords }) => resolve({
      latitude: Number(coords.latitude.toFixed(6)), longitude: Number(coords.longitude.toFixed(6))
    }),
    error => reject(new UserMessage(error.code === 1
      ? '未获得定位权限，请在浏览器设置中允许使用位置后重试。'
      : '未能获取当前位置，请确认已开启定位服务后重试。')),
    { enableHighAccuracy: true, timeout: 12000, maximumAge: 0 }
  ))
}

// 管理窗口与独立投屏都向后端读取当前码。倒计时归零立即隐藏旧码，后台标签恢复时重新校时。
export function useCheckin(id) {
  const activity = ref(null)
  const failure = ref('')
  const retry = ref(true)
  const loading = computed(() => !activity.value && !failure.value)
  const seconds = ref(0)
  const qrUrl = computed(() => {
    const a = activity.value
    if (!a?.qr || !seconds.value || failure.value) return ''
    return posterUrl(a) + '/checkin#' + a.qr.code
  })
  const tickMs = 250, pollMs = 5000, retryMs = 500
  let expires = 0, next = 0, version = 0, timer, pendingSince = null, confirmedAt = 0, late = 0

  function remaining(now) {
    return Math.max(0, Math.ceil((expires - now - tickMs) / 1000))
  }
  function hideCode() {
    expires = 0
    seconds.value = 0
  }
  function tick() {
    const now = performance.now()
    if (pendingSince != null && now - pendingSince >= pollMs) hideCode()
    seconds.value = remaining(now)
    if (pendingSince == null && !document.hidden && retry.value && now >= next) load()
  }
  function update(data, requestedAt) {
    const now = performance.now()
    failure.value = ''
    retry.value = true
    // 另一窗口可能已结束签到。超过正常轮询周期的快照即使码还没到期，也不能再展示。
    if (now - requestedAt >= pollMs) {
      hideCode()
      next = now + Math.min(pollMs, retryMs * (2 ** late))
      late = Math.min(late + 1, 4)
      return
    }
    activity.value = data
    confirmedAt = requestedAt
    late = 0
    // 预留一次计时器间隔。收到时已过期的码不展示，稍后重新获取。
    expires = data.qr ? deadline(data.qr.expiresAt, data.serverTime, requestedAt) : 0
    next = now + pollMs
    if (expires) next = Math.min(next, Math.max(now + retryMs, expires))
    if (data.state === 'SCHEDULED') next = Math.min(next, deadline(data.setting.opensAt, data.serverTime, requestedAt))
    seconds.value = remaining(now)
  }
  async function read(force) {
    if (!force && pendingSince != null) return
    const request = ++version
    const requestedAt = pendingSince = performance.now()
    try {
      const data = await getCheckin(id)
      if (request === version) update(data, requestedAt)
    } catch (e) {
      if (request !== version) return
      failure.value = describe(e)
      retry.value = ![401, 404, 409].includes(e.status)
      hideCode()
      next = performance.now() + pollMs
    } finally {
      if (request === version) pendingSince = null
    }
  }
  function load() { return read(false) }
  function recheck() {
    // 从记录页返回时不能重新挂载隐藏前的码；读新状态并使在途读请求作废。
    hideCode()
    return read(true)
  }
  async function change(action) {
    const request = ++version
    const requestedAt = pendingSince = performance.now()
    try {
      const data = await action()
      if (request === version) update(data, requestedAt)
    } finally {
      if (request === version) pendingSince = null
    }
  }
  function focus() {
    if (!document.hidden) {
      const now = performance.now()
      if (now - confirmedAt >= pollMs) hideCode()
      else seconds.value = remaining(now)
      load()
    }
  }
  onMounted(() => {
    load()
    timer = setInterval(tick, tickMs)
    document.addEventListener('visibilitychange', focus)
  })
  onUnmounted(() => {
    version++
    clearInterval(timer)
    document.removeEventListener('visibilitychange', focus)
  })
  return { activity, loading, failure, retry, seconds, qrUrl, load, recheck, change }
}
