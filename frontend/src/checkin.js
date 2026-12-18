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
    if (a?.state !== 'OPEN' || !a.qr || !seconds.value || failure.value) return ''
    return posterUrl(a) + '/checkin#' + a.qr.code
  })
  const tickMs = 250, pollMs = 5000, timeoutMs = 8000, retryMs = 500
  const slow = '网络较慢，签到状态暂未确认。'
  let expires = 0, next = 0, version = 0, timer, pendingRead, writing = false, confirmedAt = 0, failures = 0

  function remaining(now) {
    return Math.max(0, Math.ceil((expires - now - tickMs) / 1000))
  }
  function hideCode() {
    expires = 0
    seconds.value = 0
  }
  function uncertain(message) {
    failure.value = message
    hideCode()
  }
  function waitToRetry(message, canRetry = true, minimumDelay = retryMs) {
    uncertain(message)
    retry.value = canRetry
    next = performance.now() + Math.max(minimumDelay, Math.min(pollMs, retryMs * (2 ** failures)))
    failures = Math.min(failures + 1, 4)
  }
  function tick() {
    const now = performance.now()
    if (pendingRead && now - pendingRead.startedAt >= pollMs) uncertain(slow)
    seconds.value = remaining(now)
    if (!document.hidden && retry.value && now >= next) read()
  }
  function update(data, requestedAt) {
    const now = performance.now()
    // 慢响应不再卡住首次加载，也不能用未经确认的状态或旧码覆盖最后一次确认。
    if (now - requestedAt >= pollMs) {
      waitToRetry(slow)
      return
    }
    failure.value = ''
    retry.value = true
    activity.value = data
    confirmedAt = requestedAt
    failures = 0
    // 预留一次计时器间隔。收到时已过期的码不展示，稍后重新获取。
    expires = data.state === 'OPEN' && data.qr ? deadline(data.qr.expiresAt, data.serverTime, requestedAt) : 0
    next = now + pollMs
    if (expires) next = Math.min(next, Math.max(now + retryMs, expires))
    if (data.state === 'SCHEDULED') next = Math.min(next, deadline(data.setting.opensAt, data.serverTime, requestedAt))
    seconds.value = remaining(now)
    return true
  }
  function cancelRead() {
    const read = pendingRead
    pendingRead = null
    if (!read) return
    clearTimeout(read.timeout)
    read.controller.abort()
  }
  async function read(force = false, strict = false) {
    if (writing || (pendingRead && !force)) return
    const request = ++version
    cancelRead()
    const current = { controller: new AbortController(), startedAt: performance.now() }
    pendingRead = current
    current.timeout = setTimeout(() => {
      if (request !== version) return
      version++
      cancelRead()
      waitToRetry(slow)
    }, timeoutMs)
    try {
      const data = await getCheckin(id, current.controller.signal)
      if (request === version && update(data, current.startedAt)) return data
    } catch (e) {
      if (request !== version) return
      waitToRetry(describe(e), ![401, 404, 409].includes(e.status), pollMs)
      if (strict) throw e
    } finally {
      clearTimeout(current.timeout)
      if (request === version) pendingRead = null
    }
  }
  function load(strict = false) {
    // 从记录页返回时不能重新挂载隐藏前的码；读新状态并使在途读请求作废。
    hideCode()
    return read(true, strict === true)
  }
  async function change(action) {
    const request = ++version
    cancelRead()
    hideCode()
    const requestedAt = performance.now()
    writing = true
    try {
      const data = await action()
      if (request === version) update(data, requestedAt)
    } catch (e) {
      // 写操作可能已到达服务器，只读状态确认，不自动再次下发。
      if (request === version) waitToRetry('正在重新确认签到状态。', e.status !== 401)
      throw e
    } finally {
      if (request === version) writing = false
    }
  }
  function focus() {
    if (!document.hidden) {
      const now = performance.now()
      if (now - confirmedAt >= pollMs) hideCode()
      else seconds.value = remaining(now)
      if (retry.value) read()
    }
  }
  function online() {
    if (!document.hidden && retry.value) load()
  }
  onMounted(() => {
    read()
    timer = setInterval(tick, tickMs)
    document.addEventListener('visibilitychange', focus)
    window.addEventListener('online', online)
  })
  onUnmounted(() => {
    version++
    cancelRead()
    clearInterval(timer)
    document.removeEventListener('visibilitychange', focus)
    window.removeEventListener('online', online)
  })
  return { activity, loading, failure, retry, seconds, qrUrl, load, change }
}
