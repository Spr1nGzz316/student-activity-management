<script setup>
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { dateTime, describe, getRegistrations } from './activities.js'
import Sheet from './Sheet.vue'
import Icon from './Icon.vue'

const props = defineProps({ activity: Object, attendance: Boolean })
const emit = defineEmits(['close'])
const query = ref('')
const applied = ref('')
const filter = ref(null)
const appliedFilter = ref(null)
const filtered = computed(() => applied.value || appliedFilter.value != null)
const data = ref(null)
const loading = ref(true)
const error = ref('')
const pages = computed(() => data.value ? Math.max(1, Math.ceil(data.value.total / data.value.pageSize)) : 1)
const page = computed(() => data.value?.page ?? 1)
let sequence = 0
let timer

async function load(number = 1, keyword = query.value.trim(), checkedIn = filter.value, silent = false) {
  const request = ++sequence
  if (!silent) loading.value = true
  try {
    const result = await getRegistrations(props.activity.id, keyword, number, checkedIn)
    if (request !== sequence) return
    data.value = result
    applied.value = keyword
    appliedFilter.value = checkedIn
    error.value = ''
  } catch (e) {
    if (request !== sequence) return
    error.value = describe(e)
    if (e.status === 404 || !silent) data.value = null
  } finally {
    if (request === sequence) loading.value = false
  }
}
function reset() {
  query.value = ''
  filter.value = null
  load()
}
function refresh() {
  if (!document.hidden && !loading.value && data.value) load(page.value, applied.value, appliedFilter.value, true)
}
onMounted(() => {
  load()
  timer = setInterval(refresh, 15000)
  document.addEventListener('visibilitychange', refresh)
})
onUnmounted(() => {
  sequence++
  clearInterval(timer)
  document.removeEventListener('visibilitychange', refresh)
})
</script>

<template>
  <Sheet :title="attendance ? '签到记录' : '报名名单'" wide @close="emit('close')">
    <div class="sheet-body roster">
      <div class="roster-summary">
        <div>
          <h3 class="subject">{{ activity.name }}</h3>
          <p class="muted" v-if="data">已报名 <strong>{{ data.registeredCount }}</strong> 人，已签到 <strong>{{ data.checkedInCount }}</strong> 人，未签到 {{ data.registeredCount - data.checkedInCount }} 人</p>
        </div>
        <button class="reset" :disabled="loading" @click="load(page, applied, appliedFilter)"><Icon name="reset" :size="15"/>刷新</button>
      </div>
      <form class="roster-filter" @submit.prevent="load()">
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
        <button class="btn blue-outline" :disabled="loading">查询</button>
        <button type="button" v-if="filtered" class="reset" @click="reset" :disabled="loading">清空</button>
      </form>
      <p v-if="error" role="alert">{{ error }}<span v-if="data">，当前显示上次查询的名单</span></p>
      <table class="names" v-if="data?.items.length" aria-label="已报名人员" :aria-busy="loading">
        <thead>
          <tr><th>姓名</th><th>学院</th><th>手机号</th><th>报名时间</th><th>签到时间</th></tr>
        </thead>
        <tbody>
          <tr v-for="person in data.items" :key="person.id">
            <td>{{ person.name }}</td>
            <td>{{ person.college }}</td>
            <td>{{ person.maskedPhone }}</td>
            <td>{{ dateTime(person.registeredAt) }}</td>
            <td :class="{ arrived: person.checkedInAt }">{{ person.checkedInAt ? dateTime(person.checkedInAt) : '未签到' }}</td>
          </tr>
        </tbody>
      </table>
      <div class="empty-roster" v-else-if="!error" role="status">
        <Icon name="people" :size="32"/>
        <p>{{ loading ? '正在加载名单…' : filtered ? '未找到符合条件的报名人' : '暂时还没有人报名' }}</p>
        <button v-if="filtered && !loading" class="btn outline" @click="reset">查看全部报名</button>
      </div>
    </div>
    <div class="pagination roster-footer">
      <span v-if="data">{{ filtered ? '匹配' : '共' }} {{ data.total }} 人</span>
      <span v-else>报名名单</span>
      <template v-if="pages > 1">
        <button class="square" aria-label="上一页" :disabled="loading || page <= 1" @click="load(page-1, applied, appliedFilter)">
          <Icon name="left" :size="16"/>
        </button>
        <span>{{ page }} / {{ pages }}</span>
        <button class="square" aria-label="下一页" :disabled="loading || page >= pages" @click="load(page+1, applied, appliedFilter)">
          <Icon name="right" :size="16"/>
        </button>
      </template>
      <button class="btn outline" @click="emit('close')">{{ attendance ? '返回签到管理' : '返回列表' }}</button>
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
</style>
