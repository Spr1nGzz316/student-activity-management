<script setup>
import { computed, ref, onMounted, onUnmounted } from 'vue'
import { QrcodeSvg } from 'qrcode.vue'
import { dateTime, period, posterUrl, signupUrl } from './activities.js'
import { usePublicActivity } from './usePublicActivity.js'
import { labels, useCheckin } from './checkin.js'
import Icon from './Icon.vue'

const props = defineProps({ code: String, signup: Boolean, checkinId: String })
const { activity: a, loading, failure, retry, closedReason, stale, load, qrUrl, seconds } =
  props.checkinId ? useCheckin(props.checkinId) : usePublicActivity(props.code, { title: '活动展示 · ', interval: 8000 })
if (props.checkinId) document.title = '现场签到 · 高校学生活动管理系统'
const target = computed(() => props.signup ? signupUrl(a.value) : posterUrl(a.value))
// 标题末尾的短括号说明作为整体换行，避免单独留下一个字。
const heading = computed(() => {
  const value = a.value?.name ?? ''
  const suffix = value.match(/[（(][^（）()]{1,6}[）)]$/u)?.[0] ?? ''
  return { name: value.slice(0, value.length - suffix.length), suffix }
})
const fullscreen = ref(false)
const canExpand = ref(!!document.fullscreenEnabled)
function changed() { fullscreen.value = !!document.fullscreenElement }
async function toggle() {
  try {
    if (fullscreen.value) await document.exitFullscreen()
    else await document.documentElement.requestFullscreen()
  } catch {
    canExpand.value = false
  }
}
onMounted(() => document.addEventListener('fullscreenchange', changed))
onUnmounted(() => document.removeEventListener('fullscreenchange', changed))
</script>

<template>
  <main class="display">
    <header>
      <div><Icon name="logo" :size="33"/>高校学生活动管理系统</div>
      <button v-if="canExpand" @click="toggle"><Icon name="screen" :size="18"/>{{ fullscreen ? '退出全屏' : '全屏展示' }}</button>
    </header>
    <section class="display-state" role="status" v-if="loading || (failure && (!checkinId || !a || !retry))">
      <h1>{{ loading ? '正在获取活动信息…' : failure }}</h1>
      <button v-if="failure && retry" @click="load()">重新加载</button>
    </section>
    <section class="stage" v-else>
      <div class="summary">
        <p class="category">{{ checkinId ? '现场签到' : a.typeName }}</p>
        <h1 :class="{ long: a.name.length > 22 }">{{ heading.name }}<span>{{ heading.suffix }}</span></h1>
        <div class="facts-display">
          <p v-if="!checkinId"><Icon name="calendar" :size="25"/>{{ period(a) }}</p>
          <p v-else-if="a.setting"><Icon name="clock" :size="25"/>{{ dateTime(a.setting.opensAt) }} – {{ dateTime(a.setting.closesAt) }}</p>
          <p><Icon name="pin" :size="25"/>{{ a.location }}</p>
        </div>
        <p v-if="checkinId" class="places" aria-live="polite">
          已签到 <strong>{{ a.checkedInCount }}</strong> / {{ a.registeredCount }} 人
          <span>{{ failure ? '状态待确认' : labels[a.state] }}</span>
        </p>
        <p v-else-if="!stale" class="places" aria-live="polite">
          已报名 <strong>{{ a.registeredCount }}</strong> / {{ a.capacity }} 人
          <span v-if="!closedReason">剩余 {{ a.capacity - a.registeredCount }} 个名额</span>
          <span v-else-if="!signup">{{ closedReason }}</span>
        </p>
      </div>
      <div class="scan">
        <template v-if="checkinId">
          <template v-if="qrUrl">
            <h2>扫码签到</h2>
            <QrcodeSvg :value="qrUrl" :size="620" :margin="4" level="M" aria-label="动态签到二维码"/>
            <p><b class="countdown">{{ seconds }} 秒</b>后刷新 · 请使用报名手机号</p>
          </template>
          <template v-else-if="failure">
            <h2 role="status">{{ failure }}</h2>
            <button v-if="retry" @click="load()">重新加载</button>
          </template>
          <template v-else>
            <h2 aria-live="polite">{{ a.state === 'OPEN' ? '正在刷新二维码…' : a.state === 'SCHEDULED' ? '等待签到开始' : '签到' + labels[a.state] }}</h2>
            <p v-if="a.state === 'SCHEDULED'">开放后将自动展示签到二维码</p>
          </template>
        </template>
        <template v-else-if="stale">
          <h2>活动信息暂时无法更新</h2>
          <button @click="load()">重新加载</button>
        </template>
        <template v-else-if="closedReason && signup">
          <h2 aria-live="polite">{{ closedReason }}</h2>
          <p>本场活动暂不接受报名</p>
        </template>
        <template v-else>
          <h2>{{ signup ? '扫码报名' : '扫码查看活动详情' }}</h2>
          <QrcodeSvg :value="target" :size="620" :margin="4" level="M" :aria-label="signup ? '报名二维码' : '宣传二维码'"/>
          <p>{{ signup ? '报名截止' : '宣传页有效至' }} {{ dateTime(signup ? a.registrationDeadline : a.pageExpiresAt) }}</p>
        </template>
      </div>
    </section>
    <img src="/campus.svg" alt="">
  </main>
</template>

<style scoped>
.display {
  min-height:100svh; isolation:isolate; overflow:hidden; position:relative;
  background:linear-gradient(118deg,#0b2b74 0%,#1744ab 52%,#4275da);
  color:white; display:flex; flex-direction:column; padding:0 6vw;
  font-family:"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;
}
.display img {
  position:absolute; left:-2vw; bottom:-9vw; width:min(58vw,870px); z-index:-1;
  opacity:.14; mask-image:linear-gradient(0deg,#000 44%,transparent 88%); pointer-events:none;
}
header,header div,button,.facts-display p { display:flex; align-items:center; gap:12px }
header { justify-content:space-between; min-height:clamp(60px,9svh,94px); border-bottom:1px solid #ffffff42 }
header div { font-size:clamp(16px,1.6vw,25px); font-weight:650; letter-spacing:.035em }
button { border:1px solid #ffffff7a; border-radius:8px; padding:8px 14px; font-size:15px }
button:hover { background:#ffffff17 }
button:focus-visible { outline-color:white }
p,h1,h2 { margin:0; overflow-wrap:anywhere }
.stage {
  flex:1; display:grid; align-items:center; gap:5vw;
  grid-template-columns:minmax(0,1fr) min(36vw,62svh,700px);
  padding:clamp(18px,3svh,40px) 0;
}
.category { font-size:clamp(17px,1.8vw,32px); letter-spacing:.12em; color:#cde4ff; font-weight:600 }
h1 { font-size:clamp(34px,4.2vw,84px); line-height:1.22; margin:1.1vw 0 2vw; text-wrap:balance }
h1 span { white-space:nowrap }
h1:has(span:not(:empty)) { text-wrap:pretty }
h1.long { font-size:clamp(25px,3vw,58px) }
.facts-display { font-size:clamp(17px,1.82vw,36px); line-height:1.5; display:grid; gap:.7em }
.facts-display p { align-items:flex-start }
.facts-display svg { flex:none; width:1.14em; height:1.14em; margin-top:.19em }
.places { margin-top:2.4vw; font-size:clamp(17px,1.6vw,30px); color:#e7f1ff }
.places strong { color:white; font-size:1.5em; font-variant-numeric:tabular-nums }
.places span { margin-left:1.2em; padding-left:1.2em; border-left:1px solid #ffffff7a; display:inline-block }
.scan,.display-state { text-align:center; display:flex; flex-direction:column; justify-content:center; align-items:center; gap:10px }
.display-state { flex:1 }
.scan svg { width:100%; height:auto; border-radius:10px; display:block }
.scan h2 { font-size:clamp(23px,2.5vw,50px); line-height:1.3 }
.scan p { font-size:clamp(15px,1.42vw,27px); color:#eef5ff }
.countdown { color:white; font-variant-numeric:tabular-nums; display:inline-block; min-width:4ch; text-align:right; margin-right:.3em }
@media (max-width:760px), (orientation:portrait) {
  .stage { grid-template-columns:1fr; gap:32px; align-content:center; padding:34px 0; text-align:center }
  .summary { min-width:0 }
  header div { gap:6px; font-size:15px }
  header div svg { width:23px }
  header button { border:0; padding:5px 0; font-size:13px }
  header button svg { display:none }
  .facts-display p { justify-content:center; gap:8px; font-size:16px }
  .category { font-size:16px }
  h1 { margin:10px 0 22px; font-size:clamp(28px,6vw,55px) }
  .scan svg { width:min(70vw,36svh,445px) }
  .places { font-size:15px }
  .places span { margin-left:.7em; padding-left:.7em }
  .display img { width:105vw; bottom:-20vw }
}
</style>
