<script setup>
import { computed, defineAsyncComponent, ref, shallowRef, watch } from 'vue'
import { QrcodeSvg } from 'qrcode.vue'
import { dateTime, describe, enableCheckin, stopCheckin, period } from './activities.js'
import { labels, locate, useCheckin } from './checkin.js'
import RegistrationRoster from './RegistrationRoster.vue'
import Sheet from './Sheet.vue'
import Icon from './Icon.vue'
import VersionConflict from './VersionConflict.vue'
import { CHECKIN_CONFLICT, checkinFields, compare, reapply } from './editVersions.js'

// 普通首页和旧管理员书签由同一组件服务；进入可编辑签到表单后才探测账号权限。
const mapContext = ['/', '/admin/map-pilot'].includes(location.pathname)
const CheckinMap = mapContext ? defineAsyncComponent(() => import('./CheckinMap.vue')) : null

const props = defineProps({ event: Object })
const emit = defineEmits(['close'])
const viewingRecords = ref(false)
const { activity: data, loading, failure, retry, seconds, qrUrl, load, change } = useCheckin(props.event.id)
const hasDraft = ref(false)
const confirming = ref(false)
const locating = ref(false)
const choosing = ref(false)
const mapOpen = ref(false)
const source = ref('')
const hasCenter = computed(() => Number.isFinite(draft.value.latitude) && Math.abs(draft.value.latitude) <= 90 &&
  Number.isFinite(draft.value.longitude) && Math.abs(draft.value.longitude) <= 180)
const busy = ref(false)
const error = ref('')
const draft = ref({})
const running = computed(() => ['SCHEDULED', 'OPEN'].includes(data.value?.state))
const canConfigure = computed(() => data.value && data.value.endTime > data.value.serverTime)
const display = '/activities/' + props.event.id + '/checkin/display'
const minute = value => value.slice(0, 16)
const entered = shallowRef(null) // 打开表单时读到的版本，不能跟着轮询替换
const stopSnapshot = shallowRef(null)
const conflict = ref('')
const latest = shallowRef(null)
const latestError = ref('')
const readingLatest = ref(false)
const versionNotice = ref('')
const versions = snapshot => ({ version: snapshot?.settingVersion, activityVersion: snapshot?.activityVersion })
const formFor = snapshot => {
  const saved = snapshot.setting
  return {
    opensAt: minute(saved && saved.opensAt < snapshot.endTime ? saved.opensAt : snapshot.startTime),
    closesAt: minute(saved && saved.closesAt < snapshot.endTime ? saved.closesAt : snapshot.endTime),
    latitude: saved?.latitude ?? '', longitude: saved?.longitude ?? '',
    radiusMeters: saved?.radiusMeters ?? 100, refreshIntervalSeconds: saved?.refreshIntervalSeconds ?? 30
  }
}
const comparison = computed(() => {
  const base = conflict.value === 'stop' ? stopSnapshot.value : entered.value
  if (!base || !latest.value) return []
  // 有已保存设置时，读回其原始时间，而不是把表单用于编辑的默认范围当作后台值。
  const latestForm = latest.value.setting ?? formFor(latest.value)
  const adjustTime = (key, value) => key.endsWith('At') ? dateTime(value) : value
  const baseForm = conflict.value === 'stop' && base.setting ? base.setting : formFor(base)
  return compare(checkinFields, baseForm, conflict.value === 'stop' ? baseForm : draft.value,
    latestForm, adjustTime).filter(r => r.mine || r.theirs)
})
const latestNote = computed(() => latest.value ? '最新状态：' + labels[latest.value.state] +
  '；活动结束于 ' + dateTime(latest.value.endTime) +
  (latest.value.setting ? '；签到截止于 ' + dateTime(latest.value.setting.closesAt) + '。' :
    '；尚未保存签到设置，表中最新值为默认项。') : '')
const stopNotNeeded = computed(() => latest.value && !['OPEN', 'SCHEDULED'].includes(latest.value.state))

async function loadLatest() {
  if (readingLatest.value || busy.value) return
  readingLatest.value = true
  latest.value = null
  latestError.value = ''
  try {
    latest.value = await load(true) || null
    if (!latest.value) latestError.value = '未能确认最新签到状态，请重新读取。'
  } catch (e) {
    latestError.value = e.status === 404 ? '活动已不存在或已删除，当前草稿不能保存。' : describe(e)
  } finally {
    readingLatest.value = false
  }
}

function applyLatest() {
  if (!latest.value || readingLatest.value || choosing.value || locating.value) return
  if (conflict.value === 'stop') {
    stopSnapshot.value = latest.value
    confirming.value = !stopNotNeeded.value
    versionNotice.value = confirming.value ? '已读取最新设置，请确认是否结束签到。' : '已读取最新状态，不需要再次结束签到。'
  } else {
    const next = reapply(checkinFields, formFor(entered.value), draft.value, formFor(latest.value))
    if (next.latitude !== draft.value.latitude || next.longitude !== draft.value.longitude)
      source.value = latest.value.setting ? '已保存的现场位置' : ''
    draft.value = next
    entered.value = latest.value
    versionNotice.value = '你的改动已应用到最新表单，尚未保存。请核对后再保存。'
  }
  latest.value = null
  latestError.value = conflict.value = ''
}

function edit() {
  error.value = versionNotice.value = conflict.value = ''
  confirming.value = false
  const current = data.value
  source.value = current.setting ? '已保存的现场位置' : ''
  mapOpen.value = choosing.value = false
  draft.value = formFor(current)
  entered.value = current
  hasDraft.value = true
}
function confirmStop() {
  stopSnapshot.value = data.value
  confirming.value = true
  error.value = versionNotice.value = ''
}
function cancel() {
  if (!data.value.setting) return emit('close')
  hasDraft.value = false
  error.value = versionNotice.value = conflict.value = ''
  latest.value = null
}
function returnFromRecords() {
  load()
  viewingRecords.value = false
}
watch(data, (current, previous) => {
  // 另一个窗口改期可能暂时禁止保存，不丢弃本窗口尚未保存的内容。
  if (!hasDraft.value && !current.setting && canConfigure.value &&
      (!previous || previous.endTime <= previous.serverTime)) edit()
  if (!running.value) confirming.value = false
})
async function position() {
  locating.value = true
  error.value = ''
  try {
    choose(await locate(), '当前位置')
  } catch (e) {
    error.value = describe(e) + ' 也可手动填写现场坐标。'
  } finally {
    locating.value = false
  }
}
function choose({ latitude, longitude }, label) {
  draft.value.latitude = latitude
  draft.value.longitude = longitude
  error.value = ''
  source.value = label
}
async function save(stop = false) {
  if (busy.value || locating.value || choosing.value || failure.value || conflict.value) return
  error.value = ''
  if (!stop) {
    const { opensAt, closesAt } = draft.value
    if (!canConfigure.value) error.value = '活动已结束，暂不能保存签到设置。'
    else if (closesAt <= opensAt) error.value = '签到结束时间必须晚于开始时间'
    else if (closesAt <= minute(data.value.serverTime)) error.value = '签到结束时间必须晚于当前时间'
    else if (closesAt > minute(data.value.endTime)) error.value = '签到不能晚于活动结束时间'
    else if (!hasCenter.value) error.value = '请先选择签到地点，或手动输入完整、有效的坐标。'
    if (error.value) return
  }
  busy.value = true
  try {
    const initial = versions(stop ? stopSnapshot.value : entered.value)
    await change(() => stop ? stopCheckin(props.event.id, initial) :
      enableCheckin(props.event.id, { ...draft.value, ...initial }))
    hasDraft.value = confirming.value = false
    versionNotice.value = ''
  } catch (e) {
    if (e.code === CHECKIN_CONFLICT || (e.status === 404 && !stop)) {
      conflict.value = stop ? 'stop' : 'draft'
      confirming.value = false
      latest.value = null
      versionNotice.value = ''
      latestError.value = e.status === 404 ? '活动已不存在或已删除，当前草稿不能保存。' : ''
    } else error.value = describe(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <!-- 仅切换弹窗内容，返回时保留本次编辑，关闭管理窗口后丢弃草稿。 -->
  <RegistrationRoster v-if="viewingRecords" :activity="event" attendance @updated="load()" @close="returnFromRecords"/>
  <Sheet v-else title="签到管理" wide :busy="busy" @close="emit('close')">
    <div class="sheet-body">
      <div class="title-line">
        <h3 class="subject">{{ data?.name || event.name }}</h3>
        <span v-if="data" class="status" :class="failure || data.state === 'SCHEDULED' ? 'UNPUBLISHED' : running ? 'OPEN' : 'ENDED'">
          {{ failure ? '状态待确认' : labels[data.state] }}
        </span>
      </div>
      <p class="muted">{{ period(data || event) }} · {{ data?.location || event.location }}</p>
      <p v-if="loading" class="muted" role="status">正在获取签到信息…</p>
      <p v-if="failure" role="alert">{{ failure }} <button class="link" v-if="retry" :disabled="busy" @click="load()">重新加载</button></p>
      <template v-if="data">
        <div class="attendance">
          <span>已签到 <b>{{ data.checkedInCount }}</b> / {{ data.registeredCount }} 人</span>
          <button class="link" @click="viewingRecords = true; confirming = false" :disabled="busy || locating || choosing">查看签到记录 <Icon name="right" :size="15"/></button>
        </div>
        <VersionConflict v-if="conflict" :title="conflict === 'stop' ? '签到设置已变化，本次未结束签到' : '签到设置或活动已被修改，未保存本次草稿'"
                         :rows="comparison" :latest="!!latest" :loading="readingLatest" :note="latestNote"
                         :decision-note="conflict === 'stop' ? '核对最新状态。本步骤不会再次提交结束操作。' : undefined"
                         :next-label="conflict === 'stop' ? (stopNotNeeded ? '使用最新状态' : '按最新设置继续确认') : undefined"
                         :locked="busy || locating || choosing" :error="latestError" @load="loadLatest" @reapply="applyLatest"/>
        <p v-if="versionNotice" class="hint" role="status">{{ versionNotice }}</p>
        <p v-if="hasDraft && !canConfigure" class="hint">活动已结束，草稿仍保留。恢复活动后可继续修改。</p>
        <form v-if="hasDraft && canConfigure" id="checkin-form" class="edit-grid" @submit.prevent="save()">
          <div class="start-field">
            <div><label for="opensAt">签到开始时间</label><button class="link" type="button" @click="draft.opensAt = minute(data.serverTime)">现在开始</button></div>
            <input v-model="draft.opensAt" type="datetime-local" name="opensAt" id="opensAt" required>
          </div>
          <label>签到结束时间
            <input v-model="draft.closesAt" type="datetime-local" name="closesAt" required>
          </label>
          <label>二维码刷新间隔
            <select v-model.number="draft.refreshIntervalSeconds" name="refreshIntervalSeconds" required>
              <option v-for="n in [15, 30, 60, 120]" :key="n" :value="n">{{ n }} 秒</option>
            </select>
          </label>
          <label>签到半径（米）<input v-model.number="draft.radiusMeters" type="number" name="radiusMeters" min="1" max="2147483647" step="1" required></label>
          <p class="muted span2 refresh-note">扫码成功后可在 2 分钟内提交，换码不影响已扫码的人。签到结束后不能再提交。</p>
          <div class="span2 center-line">
            <div><strong>签到地点</strong><p class="muted" role="status">{{ hasCenter ? '已选：' + source : '在会场定位，或手动输入坐标。' }}</p></div>
            <button type="button" class="btn blue-outline" @click="position" :disabled="locating || busy || choosing">
              <Icon name="pin" :size="16"/>{{ locating ? '正在定位…' : '使用当前位置' }}
            </button>
          </div>
          <CheckinMap v-if="CheckinMap" v-model:open="mapOpen" :latitude="draft.latitude" :longitude="draft.longitude"
                      :radius="draft.radiusMeters" :disabled="locating || busy" @choosing="choosing = $event" @choose="choose" />
          <details class="span2 manual" @invalid.capture="$event.currentTarget.open = true">
            <summary>手动输入坐标</summary>
            <p class="muted">请填写 GPS 原始坐标（WGS-84），不要直接粘贴地图上的偏移坐标。</p>
            <div class="coordinates" @input="source = '手动输入'; error = ''">
              <label>纬度<input v-model.number="draft.latitude" type="number" name="latitude" min="-90" max="90" step="any" placeholder="−90 至 90" :disabled="locating || busy || choosing"></label>
              <label>经度<input v-model.number="draft.longitude" type="number" name="longitude" min="-180" max="180" step="any" placeholder="−180 至 180" :disabled="locating || busy || choosing"></label>
            </div>
          </details>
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
            <h3>{{ failure ? '签到状态待确认' : data.state === 'OPEN' ? '现场扫码签到' : data.state === 'SCHEDULED' ? '等待签到开始' : '签到已结束' }}</h3>
            <template v-if="data.setting">
              <p class="muted">开始：{{ dateTime(data.setting.opensAt) }}</p>
              <p class="muted">结束：{{ dateTime(data.setting.closesAt) }}</p>
              <p class="muted">换码：每 {{ data.setting.refreshIntervalSeconds ?? 30 }} 秒</p>
              <p class="muted">范围：现场中心 {{ data.setting.radiusMeters }} 米内</p>
            </template>
            <p class="muted" v-if="qrUrl">二维码将在 {{ seconds }} 秒后刷新，扫码后请在 2 分钟内提交。</p>
            <a v-if="running && !failure" :href="display" class="btn solid" target="_blank" rel="noopener noreferrer"><Icon name="screen"/>投屏签到</a>
          </div>
        </div>
        <p v-if="confirming" class="hint" role="status">确认结束本场签到？现场二维码和未使用的凭证将立即失效，已有记录会保留。</p>
      </template>
      <p v-if="error" role="alert">{{ error }}</p>
    </div>
    <div class="sheet-foot" v-if="canConfigure">
      <template v-if="hasDraft">
        <button class="btn outline" :disabled="busy || locating" @click="cancel">取消</button>
        <button type="submit" form="checkin-form" class="btn solid" :disabled="busy || locating || choosing || !!failure || !!conflict">
          {{ busy ? '正在保存…' : running ? '保存修改' : '开启签到' }}
        </button>
      </template>
      <template v-else-if="confirming">
        <button class="btn outline" :disabled="busy" @click="confirming = false">取消</button>
        <button class="btn danger" :disabled="busy || !!failure" @click="save(true)">确认结束</button>
      </template>
      <template v-else>
        <button class="btn outline" v-if="running" :disabled="!!conflict" @click="edit">修改设置</button>
        <button class="btn danger" v-if="running" :disabled="!!failure || !!conflict" @click="confirmStop">结束签到</button>
        <button class="btn solid" v-else :disabled="!!conflict" @click="edit">重新设置签到</button>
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
.center-line > div { min-width:0 }
.manual { padding:10px 12px; border:1px solid var(--rule); border-radius:9px }
.manual summary { cursor:pointer; font-weight:500; color:var(--blue); width:fit-content }
.coordinates { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:16px; margin-top:10px }
.start-field { min-width:0 }
.refresh-note { align-self:center; margin:0; line-height:1.6 }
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
  .coordinates { gap:12px }
  .overview { grid-template-columns:1fr; gap:14px; justify-items:center; text-align:center }
  .overview .btn { margin-inline:auto }
}
</style>
