import { computed, onMounted, onUnmounted, ref } from 'vue'
import { describe, getCheckin, posterUrl } from './activities.js'
import { UserMessage } from './auth.js'

export const labels = {
  UNSET: '未设置', SCHEDULED: '待开始', OPEN: '签到中', STOPPED: '已结束', ENDED: '已结束'
}

// 服务端时间为北京时间。根据服务器返回的时间差计时，不要求手机时间与服务器一致。
export function deadline(until, serverTime) {
  return Date.now() + Date.parse(until + '+08:00') - Date.parse(serverTime + '+08:00')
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
  let expires = 0, next = 0, version = 0, timer, pending = false

  function tick() {
    const now = Date.now()
    seconds.value = Math.max(0, Math.ceil((expires - now) / 1000))
    if (!pending && !document.hidden && retry.value && now >= next) load()
  }
  function update(data) {
    activity.value = data
    failure.value = ''
    retry.value = true
    expires = data.qr ? deadline(data.qr.expiresAt, data.serverTime) : 0
    next = Date.now() + 5000
    if (expires) next = Math.min(next, expires)
    if (data.state === 'SCHEDULED') next = Math.min(next, deadline(data.setting.opensAt, data.serverTime))
    seconds.value = Math.max(0, Math.ceil((expires - Date.now()) / 1000))
  }
  async function load() {
    if (pending) return
    const request = ++version
    pending = true
    try {
      const data = await getCheckin(id)
      if (request === version) update(data)
    } catch (e) {
      if (request !== version) return
      failure.value = describe(e)
      retry.value = ![401, 404, 409].includes(e.status)
      next = Date.now() + 5000
    } finally {
      if (request === version) pending = false
    }
  }
  async function change(action) {
    const request = ++version
    pending = true
    try {
      const data = await action()
      if (request === version) update(data)
    } finally {
      if (request === version) pending = false
    }
  }
  function focus() { if (!document.hidden) load() }
  onMounted(() => {
    load()
    timer = setInterval(tick, 250)
    document.addEventListener('visibilitychange', focus)
  })
  onUnmounted(() => {
    version++
    clearInterval(timer)
    document.removeEventListener('visibilitychange', focus)
  })
  return { activity, loading, failure, retry, seconds, qrUrl, load, change }
}
