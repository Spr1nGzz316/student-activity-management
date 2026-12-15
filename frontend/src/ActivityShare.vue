<script setup>
import { computed, ref, onMounted, onUnmounted, watch } from 'vue'
import { QrcodeSvg } from 'qrcode.vue'
import { dateTime, describe, getActivity, period, posterUrl, signupUrl, registrationClosedReason } from './activities.js'
import { saveInvitation } from './shareImage.js'
import Sheet from './Sheet.vue'
import Icon from './Icon.vue'

const props = defineProps({ activity: Object, published: Boolean })
const emit = defineEmits(['close', 'edit'])
const current = ref(props.activity)
const signup = ref(false)
const qr = ref(null)
const link = ref(null)
const copying = ref(false)
const copied = ref(false)
const exporting = ref(false)
const error = ref('')
const refreshError = ref('')
const closedReason = computed(() => registrationClosedReason(current.value))
const now = ref(Date.now())
const expired = computed(() => current.value.pageExpiresAt &&
  Date.parse(current.value.pageExpiresAt + '+08:00') <= now.value)
const target = computed(() => signup.value ? signupUrl(current.value) : posterUrl(current.value))
const label = computed(() => signup.value ? '报名' : '宣传')
const projection = computed(() => posterUrl(current.value) + '/display' + (signup.value ? '?entry=register' : ''))
let timer, copyTimer
let checking = false

watch(target, () => {
  copied.value = false
  error.value = ''
})
async function refresh() {
  if (document.hidden || checking) return
  checking = true
  try {
    const data = await getActivity(current.value.id)
    current.value = data.activity
    if (closedReason.value) signup.value = false
    refreshError.value = ''
  } catch (e) {
    refreshError.value = describe(e)
  } finally {
    now.value = Date.now()
    checking = false
  }
}
async function copy() {
  if (copying.value) return
  const url = target.value
  copying.value = true
  error.value = ''
  try {
    await navigator.clipboard.writeText(url)
    if (target.value !== url) return
    copied.value = true
    clearTimeout(copyTimer)
    copyTimer = setTimeout(() => { copied.value = false }, 2200)
  } catch {
    link.value?.select()
    error.value = '请长按或选中链接后复制'
  } finally {
    copying.value = false
  }
}
async function save() {
  if (exporting.value) return
  exporting.value = true
  error.value = ''
  try {
    await saveInvitation(qr.value.querySelector('svg'), current.value, signup.value)
  } catch {
    error.value = '图片保存失败，请重试或直接复制链接'
  } finally {
    exporting.value = false
  }
}
onMounted(() => {
  timer = setInterval(refresh, 15000)
  document.addEventListener('visibilitychange', refresh)
})
onUnmounted(() => {
  clearInterval(timer)
  clearTimeout(copyTimer)
  document.removeEventListener('visibilitychange', refresh)
})
</script>

<template>
  <Sheet :title="published ? '发布成功' : '分享活动'" @close="emit('close')">
    <div class="sheet-body share">
      <h3 class="subject">{{ current.name }}</h3>
      <p class="muted">{{ period(current) }}</p>
      <template v-if="refreshError">
        <p role="alert">{{ refreshError }}</p>
        <button class="btn outline retry" @click="refresh">重新加载</button>
      </template>
      <template v-else-if="expired">
        <p class="warning">宣传页已于 {{ dateTime(current.pageExpiresAt) }} 失效</p>
        <p class="muted">编辑活动并延长宣传页有效期后，可继续使用原链接。</p>
      </template>
      <template v-else>
        <div role="group" aria-label="选择分享内容" class="switch">
          <button :aria-pressed="!signup" @click="signup = false">宣传页</button>
          <button :aria-pressed="signup" :disabled="!!closedReason" @click="signup = true">直接报名</button>
        </div>
        <p v-if="closedReason" class="hint">{{ closedReason }}，仍可分享宣传页。</p>
        <div class="code" ref="qr">
          <QrcodeSvg :value="target" :size="192" :margin="4" level="M" :aria-label="label + '二维码'"/>
          <strong>{{ signup ? '扫码进入报名页' : '扫码查看活动详情' }}</strong>
          <div class="muted">{{ signup ? '报名截止' : '宣传页有效至' }} {{ dateTime(signup ? current.registrationDeadline : current.pageExpiresAt) }}</div>
        </div>
        <div class="share-link">
          <input readonly :aria-label="label + '页链接'" ref="link" :value="target" @focus="$event.target.select()">
          <button class="btn solid" @click="copy" :disabled="copying" aria-live="polite">
            <Icon :name="copied ? 'check' : 'link'" :size="16"/>{{ copied ? '已复制' : '复制链接' }}
          </button>
        </div>
        <p v-if="error" role="alert">{{ error }}</p>
      </template>
    </div>
    <div class="sheet-foot share-actions">
      <template v-if="expired || refreshError">
        <button type="button" class="btn outline" @click="emit('close')">返回列表</button>
        <button v-if="!refreshError" type="button" class="btn solid" @click="emit('edit')">编辑活动</button>
      </template>
      <template v-else>
        <a :href="target" class="open" target="_blank" rel="noopener">查看{{ label }}页</a>
        <button class="btn outline" @click="save" :disabled="exporting">{{ exporting ? '正在保存' : '保存分享图' }}</button>
        <a class="btn blue-outline" :href="projection" target="_blank" rel="noopener">
          <Icon name="screen" :size="17"/>投屏展示
        </a>
      </template>
    </div>
  </Sheet>
</template>

<style scoped>
.switch { display:flex; margin-top:18px; padding:4px; background:#eef3fa; border-radius:9px }
.switch button { flex:1; font-size:14px; font-weight:600; height:36px; color:var(--soft); border-radius:6px }
.switch button[aria-pressed=true] { background:white; color:var(--blue); box-shadow:0 1px 5px #26447318 }
.code { margin:10px auto 18px; text-align:center }
.code svg { display:block; margin:0 auto 1px; max-width:100%; height:auto }
.code strong { font-size:16px }
.code .muted { margin-top:3px }
.share-link { display:flex; gap:8px }
.share .share-link input { font-size:13px; color:#42536d; background:#f9fbff }
.share-link button { padding:0 13px; min-width:106px }
.share-actions .open { margin-right:auto }
.retry { margin-top:14px }
@media (max-height:720px) {
  .code svg { width:160px }
  .code { margin:4px auto 12px }
}
@media (max-width:410px) {
  .share-actions { font-size:13px; gap:7px }
  .share-actions .btn { padding:0 9px; gap:4px }
  .share-actions .btn svg { display:none }
}
</style>
