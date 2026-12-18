<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { dateTime, getRegistrations, correctAttendance, readAttendance } from './activities.js'
import AttendanceConfirm from './AttendanceConfirm.vue'
import Sheet from './Sheet.vue'
import Icon from './Icon.vue'

const props = defineProps({ activity: Object, attendance: Boolean })
const emit = defineEmits(['close', 'updated'])
const query = ref('')
const applied = ref('')
const filter = ref(null)
const appliedFilter = ref(null)
const filtered = computed(() => applied.value || appliedFilter.value != null)
const data = ref(null)
const loading = ref(true)
const error = ref('')
const message = ref('')
const target = ref(null)
const writing = ref(false)
const controlsLocked = computed(() => loading.value || writing.value || !!target.value)
const canManage = computed(() => props.attendance && !!props.activity.publishedAt &&
  !props.activity.demoScenario && !props.activity.deletedAt)
const pages = computed(() => data.value ? Math.max(1, Math.ceil(data.value.total / data.value.pageSize)) : 1)
const page = computed(() => data.value?.page ?? 1)
let sequence = 0, generation = 0, activeRead = null, timer

function invalidateRead() {
  sequence++
  activeRead?.abort()
  activeRead = null
}
async function load(number = 1, keyword = query.value.trim(), checkedIn = filter.value, silent = false) {
  invalidateRead()
  const request = sequence, controller = new AbortController()
  activeRead = controller
  const timeout = setTimeout(() => controller.abort(), 12000)
  if (!silent) loading.value = true
  try {
    let result = await getRegistrations(props.activity.id, keyword, number, checkedIn, controller.signal)
    // 变更后末页可能空了；后台返回的是实际匹配总数，直接回到最后一个有效页。
    while (request === sequence && number > 1 && !result.items.length) {
      number = Math.max(1, Math.min(number - 1, Math.ceil(result.total / result.pageSize)))
      result = await getRegistrations(props.activity.id, keyword, number, checkedIn, controller.signal)
    }
    if (request !== sequence) return
    data.value = result
    applied.value = keyword
    appliedFilter.value = checkedIn
    error.value = ''
  } catch (e) {
    if (request !== sequence) return
    error.value = e.status === 404 ? '活动不可用，无法读取名单。' : '名单未能刷新，请稍后重试。'
    if (e.status === 404 || !silent) data.value = null
  } finally {
    clearTimeout(timeout)
    if (request === sequence) { loading.value = false; activeRead = null }
  }
}
function reset() {
  query.value = ''
  filter.value = null
  load()
}
function refresh() {
  if (!document.hidden && !activeRead && !controlsLocked.value && data.value) {
    load(page.value, applied.value, appliedFilter.value, true)
  }
}
function selectAction(person, action) {
  if (!canManage.value || controlsLocked.value || error.value ||
      !Number.isSafeInteger(person.checkinVersion)) return
  invalidateRead()
  message.value = ''
  target.value = Object.freeze({ activityId: props.activity.id, activityName: props.activity.name,
    id: person.id, name: person.name, college: person.college, maskedPhone: person.maskedPhone,
    blocked: person.selfCheckinBlocked === true, version: person.checkinVersion, action })
}
async function confirm(action) {
  const selected = target.value, current = generation
  if (!selected || writing.value || !canManage.value || selected.activityId !== props.activity.id) return
  if (action !== selected.action && !(selected.action === 'REVOKE' && action === 'REVOKE_AND_BLOCK')) return
  const view = [page.value, applied.value, appliedFilter.value]
  writing.value = true
  invalidateRead()
  try {
    await correctAttendance(selected.activityId, selected.id, action, selected.version)
    if (current !== generation) return
    message.value = '已更新报名编号 #' + selected.id + ' 的签到记录。'
  } catch (e) {
    if (current !== generation) return
    message.value = e.status === 409 ? '这条签到记录已发生变化。请核对最新状态后重新选择操作。'
      : '未能确认操作结果。请核对最新记录；系统不会自动重试。'
  } finally {
    if (current === generation) {
      target.value = null
      emit('updated')
      const row = readAttendance(selected.activityId, selected.id).catch(() => null)
      await load(...view)
      const state = await row
      if (current === generation) {
        if (state && String(state.registrationId) === String(selected.id)) {
          message.value += state.checkedInAt
            ? ' 当前为' + (state.checkinMethod === 'MANUAL' ? '管理员签到' : '扫码签到') + '。'
            : ' 当前为未签到。'
          if (state.selfCheckinBlocked) message.value += '已禁止本场自主签到。'
        } else {
          message.value += ' 未能读取这条报名的最新状态，请刷新核对。'
        }
        writing.value = false
      }
    }
  }
}
function changedActivity() {
  generation++
  invalidateRead()
  target.value = null; writing.value = false; data.value = null
  error.value = ''; message.value = ''
  reset()
}
watch(() => props.activity.id, changedActivity)
onMounted(() => {
  load()
  timer = setInterval(refresh, 15000)
  document.addEventListener('visibilitychange', refresh)
})
onUnmounted(() => {
  generation++
  invalidateRead()
  clearInterval(timer)
  document.removeEventListener('visibilitychange', refresh)
})
</script>

<template>
  <Sheet :title="attendance ? '签到记录' : '报名名单'" wide :busy="writing" @close="emit('close')">
    <div class="sheet-body roster">
      <div class="roster-summary">
        <div>
          <h3 class="subject">{{ activity.name }}</h3>
          <p class="muted" v-if="data">已报名 <strong>{{ data.registeredCount }}</strong> 人，已签到 <strong>{{ data.checkedInCount }}</strong> 人，未签到 {{ data.registeredCount - data.checkedInCount }} 人</p>
        </div>
        <button class="reset" :disabled="controlsLocked" @click="load(page, applied, appliedFilter)"><Icon name="reset" :size="15"/>刷新</button>
      </div>
      <form class="roster-filter" @submit.prevent="!controlsLocked && load()">
        <div class="search-field">
          <Icon name="search"/>
          <input type="search" maxlength="100" v-model="query" autocomplete="off"
                 aria-label="查询报名人" placeholder="姓名、学院、手机号或后四位">
        </div>
        <select aria-label="签到状态" v-model="filter">
          <option :value="null">全部状态</option>
          <option :value="true">已签到</option>
          <option :value="false">未签到</option>
        </select>
        <button class="btn blue-outline" :disabled="controlsLocked">查询</button>
        <button type="button" v-if="filtered" class="reset" @click="reset" :disabled="controlsLocked">清空</button>
      </form>
      <p v-if="error" role="alert">{{ error }}<span v-if="data">，当前显示上次查询的名单</span></p>
      <p v-if="message" role="status" class="roster-notice">{{ message }}</p>
      <table class="names" :class="{ 'attendance-table': attendance }" v-if="data?.items.length" aria-label="已报名人员" :aria-busy="loading">
        <thead>
          <tr><th>姓名</th><th>学院</th><th>手机号</th><th>报名时间</th><th>签到时间</th><th v-if="attendance">签到方式及限制</th><th v-if="canManage">操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="person in data.items" :key="person.id" :data-registration-id="person.id">
            <td>{{ person.name }}<small v-if="attendance">报名编号 #{{ person.id }}</small></td>
            <td>{{ person.college }}</td>
            <td>{{ person.maskedPhone }}</td>
            <td>{{ dateTime(person.registeredAt) }}</td>
            <td :class="{ arrived: person.checkedInAt }">{{ person.checkedInAt ? person.checkedInAt.replace('T', ' ') : '未签到' }}</td>
            <td v-if="attendance"><span>{{ !person.checkedInAt ? '—' : person.checkinMethod === 'MANUAL' ? '管理员签到' : person.checkinMethod === 'SCAN' ? '扫码签到' : '—' }}</span>
              <small class="restricted" v-if="person.selfCheckinBlocked">已禁止自主签到</small></td>
            <td v-if="canManage" class="roster-actions">
              <template v-if="Number.isSafeInteger(person.checkinVersion)">
                <button type="button" class="link" :disabled="controlsLocked || !!error"
                        @click="selectAction(person,person.checkedInAt ? 'REVOKE' : 'MANUAL_CHECKIN')">{{ person.checkedInAt ? '撤销签到' : '手动签到' }}</button>
                <button v-if="person.selfCheckinBlocked" type="button" class="link" :disabled="controlsLocked || !!error"
                        @click="selectAction(person,'RESTORE_SELF_CHECKIN')">恢复自主签到</button>
              </template>
              <span v-else>暂不可操作</span>
            </td>
          </tr>
        </tbody>
      </table>
      <div class="empty-roster" v-else-if="!error" role="status">
        <Icon name="people" :size="32"/>
        <p>{{ loading ? '正在加载名单…' : filtered ? '未找到符合条件的报名人' : '暂时还没有人报名' }}</p>
        <button v-if="filtered && !loading" class="btn outline" @click="reset">查看全部报名</button>
      </div>
    </div>
    <AttendanceConfirm v-if="target" :target="target" :busy="writing" @cancel="target = null" @confirm="confirm"/>
    <div class="pagination roster-footer">
      <span v-if="data">{{ filtered ? '匹配' : '共' }} {{ data.total }} 人</span>
      <span v-else>报名名单</span>
      <template v-if="pages > 1">
        <button class="square" aria-label="上一页" :disabled="controlsLocked || page <= 1" @click="load(page-1, applied, appliedFilter)">
          <Icon name="left" :size="16"/>
        </button>
        <span>{{ page }} / {{ pages }}</span>
        <button class="square" aria-label="下一页" :disabled="controlsLocked || page >= pages" @click="load(page+1, applied, appliedFilter)">
          <Icon name="right" :size="16"/>
        </button>
      </template>
      <button class="btn outline" :disabled="writing" @click="emit('close')">{{ attendance ? '返回签到管理' : '返回列表' }}</button>
    </div>
  </Sheet>
</template>

<style scoped>
.roster { min-height:0 }
.roster-summary,.roster-filter { display:flex; align-items:center; justify-content:space-between; gap:12px }
.roster-summary strong { font-size:16px; color:var(--blue) }
.roster-filter { margin:18px 0 }
.roster-filter select { width:auto; min-width:108px }
.names { border-collapse:collapse; width:100%; text-align:left; table-layout:fixed; font-variant-numeric:tabular-nums }
.names td,.names th { padding:12px 9px; border-bottom:1px solid var(--rule); overflow-wrap:anywhere }
.names th { color:var(--soft); background:#f6f9ff; font-size:13px; font-weight:600 }
.names th:first-child { width:14% }
.names th:nth-child(3) { width:19% }
.names th:nth-child(n+4) { width:22% }
.names td:nth-child(n+4) { color:var(--soft); font-size:13px }
.names td.arrived { color:#047354; font-weight:600 }
.names tr:last-child td { border:0 }
.empty-roster { min-height:185px; display:flex; align-items:center; justify-content:center; flex-direction:column; gap:12px; color:var(--soft) }
.roster-footer { border-top:1px solid var(--rule); flex:none; gap:10px }
.roster-footer .btn { margin-left:6px; color:var(--ink) }
@media (max-width:640px) {
  .roster-filter { flex-wrap:wrap; gap:8px }
  .roster-filter .search-field { flex-basis:100% }
  .roster-filter select { flex:1 }
  .roster-filter input { font-size:13px; padding-right:3px; padding-left:29px }
  .roster-filter .search-field svg { left:7px; width:15px }
  .roster-filter .btn,.roster-footer .btn { padding:0 11px }
  .roster-footer { padding:12px; gap:6px }
  .names,.names tbody { display:block }
  .names thead { display:none }
  .names tr { display:grid; grid-template-columns:minmax(0,1fr) auto; gap:5px 10px; padding:13px 0; border-top:1px solid var(--rule) }
  .names td { padding:0; border:none }
  .names td:nth-child(1) { font-weight:600 }
  .names td:nth-child(2) { grid-column:1; grid-row:2; color:var(--soft); font-size:13px }
  .names td:nth-child(n+3) { text-align:right }
  .names td:nth-child(5) { grid-column:1/-1; text-align:left; font-weight:600 }
  .names td:nth-child(5).arrived::before { content:'签到于 ' }
}

.roster-notice { margin:10px 0; line-height:1.5; color:var(--ink) }
.names small { display:block; font-size:12px; color:var(--soft); margin-top:3px; font-weight:normal }
.names small.restricted { color:#854400 }
.names.attendance-table th { width:auto }
.names.attendance-table td { padding:10px 5px }
.roster-actions .link { min-height:36px; display:block; text-align:left; white-space:normal }
@media(max-width:640px) {
  .attendance-table td:nth-child(n) { padding:0 }
  .attendance-table td:nth-child(6),.attendance-table td:nth-child(7) { grid-column:1/-1; text-align:left }
  .attendance-table td:nth-child(6) { display:flex; align-items:center; gap:12px }
  .roster-actions .link { display:inline-block; margin-right:12px; min-height:44px }
}
</style>
