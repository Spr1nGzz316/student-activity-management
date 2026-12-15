<script setup>
import { computed, ref, watch } from 'vue'
import { QrcodeSvg } from 'qrcode.vue'
import { dateTime, describe, enableCheckin, stopCheckin, period } from './activities.js'
import { labels, locate, useCheckin } from './checkin.js'
import Sheet from './Sheet.vue'
import Icon from './Icon.vue'

const props = defineProps({ event: Object })
const emit = defineEmits(['close', 'records'])
const { activity: data, loading, failure, retry, seconds, qrUrl, load, change } = useCheckin(props.event.id)
const editing = ref(false)
const confirming = ref(false)
const locating = ref(false)
const busy = ref(false)
const error = ref('')
const draft = ref({})
const running = computed(() => ['SCHEDULED', 'OPEN'].includes(data.value?.state))
const ended = computed(() => data.value && data.value.endTime <= data.value.serverTime)
const display = '/activities/' + props.event.id + '/checkin/display'
const minute = value => value.slice(0, 16)

function edit() {
  error.value = ''
  confirming.value = false
  const saved = data.value.setting
  draft.value = {
    opensAt: minute(saved && saved.opensAt < data.value.endTime ? saved.opensAt : data.value.startTime),
    closesAt: minute(saved && saved.closesAt < data.value.endTime ? saved.closesAt : data.value.endTime),
    latitude: saved?.latitude ?? '', longitude: saved?.longitude ?? '',
    radiusMeters: saved?.radiusMeters ?? 100
  }
  editing.value = true
}
function cancel() {
  if (!data.value.setting) return emit('close')
  editing.value = false
  error.value = ''
}
watch(data, (current, previous) => {
  if (ended.value) editing.value = false
  if (!previous && !current.setting && !ended.value) edit()
  if (!running.value) confirming.value = false
})
async function position() {
  locating.value = true
  error.value = ''
  try {
    Object.assign(draft.value, await locate())
  } catch (e) {
    error.value = describe(e) + ' 也可手动填写现场坐标。'
  } finally {
    locating.value = false
  }
}
async function save(stop = false) {
  if (busy.value || locating.value) return
  error.value = ''
  busy.value = true
  try {
    await change(() => stop ? stopCheckin(props.event.id) : enableCheckin(props.event.id, draft.value))
    editing.value = confirming.value = false
  } catch (e) {
    error.value = describe(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Sheet title="签到管理" wide :busy="busy" @close="emit('close')">
    <div class="sheet-body">
      <div class="title-line">
        <h3 class="subject">{{ data?.name || event.name }}</h3>
        <span v-if="data" class="status" :class="data.state === 'SCHEDULED' ? 'UNPUBLISHED' : running ? 'OPEN' : 'ENDED'">{{ labels[data.state] }}</span>
      </div>
      <p class="muted">{{ period(data || event) }} · {{ data?.location || event.location }}</p>
      <p v-if="loading" class="muted" role="status">正在获取签到信息…</p>
      <p v-if="failure" role="alert">{{ failure }} <button class="link" v-if="retry" @click="load">重新加载</button></p>
      <template v-if="data">
        <div class="attendance">
          <span>已签到 <b>{{ data.checkedInCount }}</b> / {{ data.registeredCount }} 人</span>
          <button class="link" @click="emit('records')" :disabled="busy || locating">查看签到记录 <Icon name="right" :size="15"/></button>
        </div>
        <form v-if="editing" id="checkin-form" class="edit-grid" @submit.prevent="save()">
          <div class="start-field">
            <div><label for="opensAt">签到开始时间</label><button class="link" type="button" @click="draft.opensAt = minute(data.serverTime)">现在开始</button></div>
            <input v-model="draft.opensAt" type="datetime-local" name="opensAt" id="opensAt" required>
          </div>
          <label>签到结束时间
            <input v-model="draft.closesAt" type="datetime-local" name="closesAt" required>
          </label>
          <div class="span2 center-line">
            <div><strong>签到地点</strong><p class="muted">在会场获取当前位置，或手动填写中心坐标。</p></div>
            <button type="button" class="btn blue-outline" @click="position" :disabled="locating || busy">
              <Icon name="pin" :size="16"/>{{ locating ? '正在定位…' : '使用当前位置' }}
            </button>
          </div>
          <div class="span2 coordinates">
            <label>纬度<input v-model.number="draft.latitude" type="number" name="latitude" min="-90" max="90" step="any" placeholder="−90 至 90" required></label>
            <label>经度<input v-model.number="draft.longitude" type="number" name="longitude" min="-180" max="180" step="any" placeholder="−180 至 180" required></label>
            <label>签到半径（米）<input v-model.number="draft.radiusMeters" type="number" name="radiusMeters" min="1" max="2147483647" step="1" required></label>
          </div>
          <p class="muted span2">按北京时间开放，最晚在活动结束时关闭。{{ running ? '保存修改后，正在签到的参与者需要重新扫码。' : '' }}</p>
        </form>
        <div class="overview" v-else>
          <div class="code">
            <QrcodeSvg v-if="qrUrl" :value="qrUrl" :size="218" :margin="4" level="M" aria-label="动态签到二维码"/>
            <div v-else class="placeholder">
              <Icon name="clock" :size="34"/>
              <span>{{ failure ? '暂时无法显示' : data.state === 'OPEN' ? '正在刷新…' : data.state === 'SCHEDULED' ? '开放后自动显示' : '当前不可签到' }}</span>
            </div>
          </div>
          <div>
            <h3>{{ data.state === 'OPEN' ? '现场扫码签到' : data.state === 'SCHEDULED' ? '等待签到开始' : '签到已结束' }}</h3>
            <template v-if="data.setting">
              <p class="muted">开始：{{ dateTime(data.setting.opensAt) }}</p>
              <p class="muted">结束：{{ dateTime(data.setting.closesAt) }}</p>
              <p class="muted">范围：现场中心 {{ data.setting.radiusMeters }} 米内</p>
            </template>
            <p class="muted" v-if="qrUrl">二维码将在 {{ seconds }} 秒后刷新，扫码后请在 2 分钟内提交。</p>
            <a v-if="running" :href="display" class="btn solid" target="_blank" rel="noopener noreferrer"><Icon name="screen"/>投屏签到</a>
          </div>
        </div>
        <p v-if="confirming" class="hint" role="status">确认结束本场签到？现场二维码和未使用的凭证将立即失效，已有记录会保留。</p>
      </template>
      <p v-if="error" role="alert">{{ error }}</p>
    </div>
    <div class="sheet-foot" v-if="data && !ended">
      <template v-if="editing">
        <button class="btn outline" :disabled="busy || locating" @click="cancel">取消</button>
        <button type="submit" form="checkin-form" class="btn solid" :disabled="busy || locating">
          {{ busy ? '正在保存…' : running ? '保存修改' : '开启签到' }}
        </button>
      </template>
      <template v-else-if="confirming">
        <button class="btn outline" :disabled="busy" @click="confirming = false">取消</button>
        <button class="btn danger" :disabled="busy" @click="save(true)">确认结束</button>
      </template>
      <template v-else>
        <button class="btn outline" v-if="running" @click="edit">修改设置</button>
        <button class="btn danger" v-if="running" @click="confirming = true">结束签到</button>
        <button class="btn solid" v-else @click="edit">重新设置签到</button>
      </template>
    </div>
  </Sheet>
</template>

<style scoped>
.title-line,.attendance,.center-line { display:flex; justify-content:space-between; gap:12px; align-items:center }
.title-line .subject,.center-line .muted { margin:0 }
.status { flex:none }
.link { color:var(--blue); font-weight:500; white-space:nowrap }
.link:hover { text-decoration:underline }
.attendance { padding:12px 16px; margin:16px 0 20px; background:#f3f7ff; border-radius:9px }
.attendance b { font-size:20px; color:var(--blue) }
.center-line { border-top:1px solid var(--rule); padding-top:16px }
.coordinates { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:16px }
.start-field { min-width:0 }
.start-field div { display:flex; justify-content:space-between; margin-bottom:7px }
.edit-grid .link { font-size:13px }
.overview { display:grid; grid-template-columns:220px 1fr; gap:26px; align-items:center }
.code { border:1px solid var(--rule); border-radius:12px; overflow:hidden; width:220px }
.code svg { display:block }
.placeholder { min-height:218px; color:var(--soft); background:#f8fafc; display:grid; place-content:center; justify-items:center; gap:12px }
.overview .btn { width:fit-content; margin-top:15px }
@media (max-width:590px) {
  .attendance { padding:10px; margin:12px 0; font-size:13px }
  .center-line .btn { padding:0 10px; font-size:13px }
  .coordinates { grid-template-columns:repeat(2,minmax(0,1fr)); gap:12px }
  .coordinates :last-child { grid-column:1/-1 }
  .overview { grid-template-columns:1fr; gap:14px; justify-items:center; text-align:center }
  .overview .btn { margin-inline:auto }
}
</style>
