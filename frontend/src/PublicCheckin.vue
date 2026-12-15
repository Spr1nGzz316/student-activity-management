<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { describe, scanCheckin, submitCheckin } from './activities.js'
import { deadline, locate } from './checkin.js'
import Icon from './Icon.vue'

const props = defineProps({ code: String })
const phone = ref('')
const pass = ref(null)
const receipt = ref(null)
const loading = ref(true)
const retry = ref(false)
const failure = ref('')
const error = ref('')
const action = ref('')
const buttonText = computed(() => ({ locating: '正在定位…', submitting: '正在提交…' })[action.value] || '定位并签到')
const seconds = ref(0)
const remaining = computed(() => Math.floor(seconds.value / 60) + ':' + String(seconds.value % 60).padStart(2, '0'))
let expires, closes, interval
// 动态码放在片段里，不写入服务器访问日志。两分钟凭证只在本页内存中使用。
let qr = location.hash.slice(1)
history.replaceState(null, '', location.pathname)

function end(message) {
  pass.value = null
  failure.value = message
  retry.value = false
  phone.value = ''
  error.value = ''
  clearInterval(interval)
}
function tick() {
  const now = performance.now()
  seconds.value = Math.max(0, Math.ceil((Math.min(expires, closes) - now) / 1000))
  if (seconds.value === 0 && action.value !== 'submitting') {
    end(now >= closes ? '签到已结束，当前无法签到' : '临时签到凭证已过期，请重新扫码')
  }
}
async function scan() {
  if (!/^[A-Za-z0-9_-]{43}$/.test(qr)) {
    loading.value = false
    end('请重新扫描现场的动态签到二维码')
    return
  }
  loading.value = true
  failure.value = ''
  try {
    const requestedAt = performance.now()
    const data = await scanCheckin(props.code, qr)
    qr = ''
    pass.value = data
    document.title = '现场签到 · ' + data.name
    expires = deadline(data.expiresAt, data.serverTime, requestedAt)
    closes = deadline(data.closesAt, data.serverTime, requestedAt)
    interval = setInterval(tick, 250)
    tick()
  } catch (e) {
    failure.value = describe(e)
    retry.value = ![404, 409, 410].includes(e.status)
  } finally {
    loading.value = false
  }
}
async function submit() {
  if (action.value || !pass.value) return
  const mobile = phone.value.replace(/[\s-]/g, '')
  if (!/^1[3-9]\d{9}$/.test(mobile)) {
    error.value = '请输入正确的 11 位手机号'
    return
  }
  error.value = ''
  action.value = 'locating'
  try {
    const coords = await locate()
    tick()
    if (!pass.value) return
    action.value = 'submitting'
    receipt.value = await submitCheckin(props.code, { token: pass.value.token, phone: mobile, ...coords })
    clearInterval(interval)
    pass.value.token = ''
    phone.value = ''
  } catch (e) {
    if ([404, 409, 410].includes(e.status)) end(describe(e))
    else if (pass.value) error.value = describe(e)
  } finally {
    action.value = ''
  }
}
// 有些扫码器会复用原标签，同一活动的新码只改变地址片段，此时也要重新验码。
function rescan() {
  if (location.hash) location.reload()
}
onMounted(() => {
  window.addEventListener('hashchange', rescan)
  scan()
})
onUnmounted(() => {
  clearInterval(interval)
  window.removeEventListener('hashchange', rescan)
})
</script>

<template>
  <main class="event-view">
    <div v-if="loading || failure" class="gate" role="status">
      <Icon name="clock" :size="42"/>
      <h1>{{ loading ? '正在核对现场二维码…' : failure }}</h1>
      <button v-if="!loading && retry" class="btn outline" @click="scan">重新验证</button>
    </div>
    <article v-else-if="pass" class="poster compact">
      <div class="poster-top">
        <img src="/campus.svg" alt="">
        <div class="poster-brand"><Icon name="logo" :size="24"/>高校学生活动管理系统</div>
        <div class="poster-tag">现场签到</div>
        <h1>{{ pass.name }}</h1>
      </div>
      <div class="poster-body">
        <div class="poster-info">
          <div><Icon name="pin"/><span>{{ pass.location }}</span></div>
          <div v-if="!receipt"><Icon name="clock"/><span>剩余签到时间 <b :class="{ urgent: seconds <= 20 }">{{ remaining }}</b></span></div>
        </div>
        <div v-if="receipt" role="status" class="success">
          <Icon name="check" :size="32"/>
          <h2>签到成功</h2>
          <p>签到时间：{{ receipt.checkedInAt.replace('T', ' ') }}</p>
        </div>
        <form v-else class="signup-form" @submit.prevent="submit">
          <label>报名手机号
            <input name="phone" v-model="phone" type="tel" inputmode="tel" autocomplete="tel" required
                   maxlength="20" placeholder="请输入报名时的手机号" :disabled="!!action">
          </label>
          <p class="muted">提交时需允许定位，仅用于核对你是否在会场范围内，不保存你的坐标。</p>
          <p v-if="error" role="alert">{{ error }}</p>
          <button type="submit" class="btn solid" :disabled="!!action">
            <Icon name="pin"/>{{ buttonText }}
          </button>
        </form>
      </div>
    </article>
  </main>
</template>

<style scoped>
.poster-info b { margin-left:8px; color:var(--blue); font-size:18px; font-variant-numeric:tabular-nums }
.poster-info b.urgent { color:#b83043 }
.signup-form [role=alert] { margin-top:12px }
.gate { max-width:430px; padding-inline:18px }
</style>
