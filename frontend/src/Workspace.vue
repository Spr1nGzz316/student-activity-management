<script setup>
import { computed, nextTick, ref, shallowRef, onMounted, onUnmounted } from 'vue'
import { listActivities, loadTypes, getActivity, states, dateTime, describe } from './activities.js'
import ActivityEditor from './ActivityEditor.vue'
import RegistrationRoster from './RegistrationRoster.vue'
import CheckinManager from './CheckinManager.vue'
import ActivityShare from './ActivityShare.vue'
import ActivityActions from './ActivityActions.vue'
import Icon from './Icon.vue'
import PasswordDialog from './PasswordDialog.vue'
import ActivityDemoCreate from './ActivityDemoCreate.vue'
import ActivityDemoDialog from './ActivityDemoDialog.vue'
import { demoHash, getDemo, isDemoHash, isScenario, parseDemoHash, scenarioNames } from './activityDemos.js'

defineProps({ admin: Object, signOutError: String, busy: Boolean })
defineEmits(['logout', 'password-changed'])
const changingPassword = ref(false)
const menu = ref(null)
const demo = shallowRef(null)
const demoInitial = ref('')
const createdDemo = ref(null)
const highlightedId = ref(null)
let openingDemo
function changeDemoHash(hash = '') {
  if (!hash && !isDemoHash(location.hash)) return
  const next = location.pathname + location.search + hash
  history.replaceState(history.state, '', next)
}
function closeMenuOutside(event) {
  if (menu.value !== null && !event.target.closest?.('.workspace-menu')) menu.value = null
}
function closeMenuEscape(event) {
  if (event.key === 'Escape' && menu.value !== null) menu.value = null
}
function toggleMenu(key) { menu.value = menu.value === key ? null : key }
function startDemoCreate(scenario = '') {
  closeDemo(false)
  menu.value = null
  demoInitial.value = scenario
  panel.value = 'demo-create'
}
function cancelOpeningDemo() {
  if (!openingDemo) return
  const previous = openingDemo
  // Clear ownership before aborting, including when the new target is already open.
  openingDemo = undefined
  opening.value = false
  previous.abort()
}
function closeDemo(refresh = true) {
  cancelOpeningDemo()
  menu.value = null
  demo.value = null
  if (['demo', 'demo-create'].includes(panel.value)) panel.value = ''
  changeDemoHash()
  if (refresh) syncList()
}
function badDemoLink() {
  const id = parseDemoHash(location.hash)?.id
  if (id != null && createdDemo.value?.activityId === id) createdDemo.value = null
  closeDemo()
  notify('演示链接已失效、活动已删除，或当前账号无权查看。')
}
function isDisplayedDemoCurrent() {
  const shown = demo.value
  return shown?.snapshot && location.hash === demoHash(shown.activity.id, shown.scenario)
}
function currentDemoUnavailable() {
  if (!openingDemo && isDisplayedDemoCurrent()) badDemoLink()
}
async function openDemo(id, scenario, restoring = false) {
  menu.value = null
  if (opening.value && !openingDemo) return
  if (panel.value && panel.value !== 'demo') return
  cancelOpeningDemo()
  notice.value = ''
  if (demo.value?.activity.id === id && demo.value.scenario === scenario &&
      (!restoring || demo.value.snapshot)) return
  const controller = new AbortController()
  openingDemo = controller
  opening.value = true
  const { signal } = controller
  const startingHash = location.hash
  // location.hash changes before the hashchange callback runs.
  const latestNavigation = () => controller === openingDemo && startingHash === location.hash
  const ownsNavigation = () => latestNavigation() && !signal.aborted
  const timer = setTimeout(() => controller.abort(), 12000)
  try {
    const { activity } = await getActivity(id, signal)
    if (!ownsNavigation()) return
    if (activity?.id !== id || !isScenario(activity.demoScenario)) { badDemoLink(); return }
    let snapshot = null
    if (activity.demoScenario === scenario) snapshot = await getDemo(id, scenario, signal)
    else if (restoring) { badDemoLink(); return }
    if (!ownsNavigation()) return
    if (snapshot?.phase === 'cleaned') { badDemoLink(); return }
    demo.value = { activity, scenario, snapshot }
    panel.value = 'demo'
    if (snapshot) changeDemoHash(demoHash(id, scenario))
  } catch (e) {
    if (latestNavigation()) {
      if (restoring || [403, 404].includes(e.status)) badDemoLink()
      else notify('暂时无法打开本行演示，请稍后重试。')
    }
  } finally {
    clearTimeout(timer)
    if (controller === openingDemo) {
      openingDemo = undefined
      opening.value = false
    }
  }
}
function restoreDemo() {
  if (!isDemoHash(location.hash)) {
    if (panel.value === 'demo' || openingDemo) closeDemo()
    return
  }
  if (location.hash === '#concurrency-demo') {
    closeDemo()
    notify('演示已移到活动行的「更多」菜单，或从「创建活动」旁创建。')
    return
  }
  const target = parseDemoHash(location.hash)
  if (!target) return badDemoLink()
  if (panel.value && panel.value !== 'demo') {
    changeDemoHash()
    return
  }
  openDemo(target.id, target.scenario, true)
}
function demoUpdated(next, action) {
  if (!demo.value || next.activityId !== demo.value.activity.id) return
  if (next.phase === 'cleaned') {
    if (createdDemo.value?.activityId === next.activityId) createdDemo.value = null
    if (openingDemo || !isDisplayedDemoCurrent()) { syncList(); return }
    closeDemo()
    notify('这条演示活动已清理。')
  } else if (action !== 'state') syncList()
}
async function focusDemo() {
  await nextTick()
  const row = document.querySelector('[data-activity-id="' + highlightedId.value + '"]')
  row?.focus({ preventScroll: true })
  row?.scrollIntoView({ block: 'nearest' })
}
async function demoCreated(next) {
  closeDemo(false)
  highlightedId.value = next.activityId
  createdDemo.value = next
  const rows = await search(1, applied.value)
  if (rows?.items.some(a => a.id === next.activityId)) {
    notify('演示活动已创建。')
    await focusDemo()
  }
}
async function revealDemo() {
  const current = createdDemo.value
  if (!current) return
  draft.value = { ...blank(), keyword: current.title }
  const rows = await search(1, draft.value)
  if (rows?.items.some(a => a.id === current.activityId)) await focusDemo()
  else notify('未能在活动列表定位该行，请检查活动是否还在。')
}
const blank = () => ({ keyword: '', typeId: '', status: '', from: '', to: '' })
const draft = ref(blank())
const applied = ref(blank())
const types = ref([])
const result = ref({ items: [], page: 1, pageSize: 8, total: 0 })
const pageCount = computed(() => Math.max(1, Math.ceil(result.value.total / result.value.pageSize)))
const filtered = computed(() => Object.values(applied.value).some(Boolean))
const createdOutsideList = computed(() => createdDemo.value && !loading.value &&
  !result.value.items.some(a => a.id === createdDemo.value.activityId))
const loading = ref(true)
const opening = ref(false)
const error = ref('')
const notice = ref('')
const panel = ref('')
const selected = ref(null)
const expanded = ref(false)
let timer, refreshTimer, sequence = 0

async function search(page = 1, filters = applied.value, silent = false) {
  if (filters.from && filters.to && filters.from > filters.to) {
    error.value = '开始日期不能晚于结束日期'
    return
  }
  const request = ++sequence
  if (!silent) {
    loading.value = true
    error.value = ''
  }
  try {
    const query = { ...filters }
    const [rows, options] = await Promise.all([
      listActivities(query, page), types.value.length ? types.value : loadTypes()
    ])
    if (request !== sequence) return
    result.value = rows
    applied.value = query
    types.value = options
    return rows
  } catch (e) {
    if (request === sequence && !silent) error.value = describe(e)
  } finally {
    if (request === sequence) loading.value = false
  }
}
function reset() {
  draft.value = blank()
  search(1, draft.value)
}
function sync() {
  if (!document.hidden && !panel.value && !loading.value && !opening.value) {
    search(result.value.page, applied.value, true)
  }
}
function notify(text) {
  notice.value = text
  clearTimeout(timer)
  timer = setTimeout(() => { notice.value = '' }, 3200)
}
async function open(action, activity) {
  if (opening.value) return
  menu.value = null
  notice.value = ''
  opening.value = true
  error.value = ''
  try {
    if (!types.value.length) types.value = await loadTypes()
    if (action === 'roster') {
      selected.value = { activity }
      panel.value = action
      return
    }
    selected.value = activity ? await getActivity(activity.id) : null
    if (action === 'publish' && selected.value.activity.publishedAt) {
      throw new Error('published')
    }
    panel.value = action
  } catch (e) {
    error.value = e.message === 'published' ? '该活动已经发布' : describe(e)
    syncList()
  } finally {
    opening.value = false
  }
}
function syncList() { return search(result.value.page, applied.value, true) }
function close() {
  const refresh = ['roster', 'checkin', 'share', 'published'].includes(panel.value)
  panel.value = ''
  if (refresh) syncList()
}
function saved() {
  const creating = panel.value === 'create'
  close()
  if (creating) reset()
  else search(result.value.page)
  notify(creating ? '活动已创建，发布后即可分享' : '修改已保存')
}
function published(detail) {
  selected.value = detail
  panel.value = 'published'
  search(result.value.page)
}
function deleted() {
  close()
  notify('活动已删除')
  search(result.value.page)
}
onMounted(() => {
  search()
  restoreDemo()
  window.addEventListener('hashchange', restoreDemo)
  window.addEventListener('focus', sync)
  document.addEventListener('click', closeMenuOutside)
  document.addEventListener('keydown', closeMenuEscape)
  refreshTimer = setInterval(sync, 30000)
})
onUnmounted(() => {
  sequence++
  clearTimeout(timer)
  clearInterval(refreshTimer)
  cancelOpeningDemo()
  document.removeEventListener('click', closeMenuOutside)
  document.removeEventListener('keydown', closeMenuEscape)
  window.removeEventListener('hashchange', restoreDemo)
  window.removeEventListener('focus', sync)
})
</script>

<template>
  <div class="workspace">
    <header class="bar">
      <div class="wrap bar-inner">
        <div class="brand"><Icon name="logo" :size="31"/>高校学生活动管理系统</div>
        <span class="nav-label">管理工作台</span>
        <div class="account" :title="admin.username">{{ admin.displayName }}</div>
        <button type="button" class="password-action" :disabled="busy" @click="changingPassword = true">修改密码</button>
        <button class="exit" @click="$emit('logout')" :disabled="busy" aria-label="退出登录">
          <Icon name="logout"/><span>退出登录</span>
        </button>
      </div>
    </header>
    <main class="wrap">
      <div class="page-head">
        <div class="page-title">
          <h1>活动管理</h1>
          <p>查看活动进度，管理报名与现场签到</p>
        </div>
        <div class="workspace-actions workspace-menu">
          <button type="button" class="btn solid create-main" :disabled="opening" @click="open('create')">
            <Icon name="add" :size="19"/>创建活动
          </button>
          <button type="button" class="btn solid create-choices" aria-label="创建活动选项"
                  :aria-expanded="menu === 'create'" :disabled="opening" @click="toggleMenu('create')">
            <svg viewBox="0 0 16 16" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="m4 6 4 4 4-4"/></svg>
          </button>
          <div v-if="menu === 'create'" class="workspace-popover">
            <button type="button" @click="startDemoCreate()"><Icon name="screen" :size="15"/>创建演示活动</button>
          </div>
        </div>
      </div>
      <div class="list-surface">
        <form class="filters" @submit.prevent="search(1, draft)">
          <div class="search-field">
            <Icon name="search"/>
            <input type="search" v-model.trim="draft.keyword" aria-label="活动名称关键词" placeholder="搜索活动名称" maxlength="100">
          </div>
          <button type="button" class="btn outline mobile-filter" :aria-expanded="expanded" @click="expanded = !expanded">
            <Icon name="filter" :size="16"/>筛选
          </button>
          <div class="more-filters" :class="{ expanded }">
            <select v-model="draft.typeId" aria-label="按活动类型筛选">
              <option value="">全部类型</option>
              <option v-for="t in types" :key="t.id" :value="t.id">{{ t.name }}</option>
            </select>
            <select v-model="draft.status" aria-label="按活动状态筛选">
              <option value="">全部状态</option>
              <option v-for="(label, status) in states" :key="status" :value="status">{{ label }}</option>
            </select>
            <div class="date-range">
              <input aria-label="活动开始日期下限" title="活动开始日期下限" v-model="draft.from" type="date">
              <span>至</span>
              <input aria-label="活动开始日期上限" title="活动开始日期上限" v-model="draft.to" type="date">
            </div>
          </div>
          <button type="submit" class="btn blue-outline" :disabled="loading">查询</button>
          <button type="button" class="reset" @click="reset" :disabled="loading">
            <Icon name="reset" :size="15"/>重置
          </button>
        </form>
        <div class="error-line" v-if="error || signOutError" role="alert">
          {{ error || signOutError }}
          <button v-if="error" @click="search(1, draft)">重新查询</button>
        </div>

        <div v-if="createdOutsideList" class="focus-notice" role="status">
          已创建「{{ createdDemo.title }}」，它不在当前筛选结果或当前页。
          <button type="button" @click="revealDemo">查看新活动</button>
        </div>
        <table class="activities" aria-label="活动列表" :aria-busy="loading">
          <thead><tr>
            <th>活动名称 / 地点</th><th>类型</th><th>活动时间</th><th>状态</th>
            <th>报名人数</th><th>发布时间</th><th>操作</th>
          </tr></thead>
          <tbody>
            <tr v-for="a in result.items" :key="a.id" :class="{highlighted: a.id === highlightedId}"
                :data-activity-id="a.id" tabindex="-1">
              <td class="title-cell">
                <div class="activity-name">
                  <button class="activity-title" @click="open('view', a)">{{ a.name }}</button>
                  <span class="demo-badge" v-if="isScenario(a.demoScenario)">演示</span>
                </div>
                <div class="location" :title="a.location"><Icon name="pin" :size="14"/><span>{{ a.location }}</span></div>
              </td>
              <td class="type-cell">{{ a.typeName }}</td>
              <td class="date-cell">
                <span>{{ a.startTime.slice(0,10) }}</span>
                <span class="sub">{{ a.startTime.slice(11,16) }} – {{
                  a.startTime.slice(0,10) === a.endTime.slice(0,10) ? a.endTime.slice(11,16) : dateTime(a.endTime)
                }}</span>
              </td>
              <td class="status-cell"><span class="status" :class="a.status">{{ states[a.status] }}</span></td>
              <td class="count-cell">
                <span class="mobile-only">报名 </span><b>{{ a.registeredCount }}</b><span class="faded"> / {{ a.capacity }}</span>
                <progress :value="a.registeredCount" :max="a.capacity" aria-label="报名进度"/>
              </td>
              <td class="published-cell">
                <template v-if="a.publishedAt">
                  <span class="mobile-only">发布于 </span>{{ a.publishedAt.slice(0,10) }}
                  <span class="sub">{{ a.publishedAt.slice(11,16) }}</span>
                </template>
                <span v-else class="faded">—</span>
              </td>
              <td class="operations">
                <div class="row-actions">
                  <template v-if="isScenario(a.demoScenario)">
                    <button type="button" @click="open('view', a)">详情</button>
                    <button type="button" v-if="a.publishedAt" @click="open('roster', a)">报名名单</button>
                    <div class="workspace-menu row-menu">
                      <button type="button" :aria-expanded="menu === a.id" :disabled="opening" @click="toggleMenu(a.id)">更多</button>
                      <div v-if="menu === a.id" class="workspace-popover">
                        <button v-for="(label, scenario) in scenarioNames" :key="scenario" type="button"
                                @click="openDemo(a.id, scenario)">{{ label }}</button>
                      </div>
                    </div>
                  </template>
                  <template v-else>
                    <button @click="open('edit', a)">编辑</button>
                    <button v-if="a.publishedAt" @click="open('share', a)">分享</button>
                    <button v-else @click="open('publish', a)">发布</button>
                    <button v-if="a.publishedAt" @click="open('roster', a)">报名名单</button>
                    <button v-if="a.publishedAt" @click="open('checkin', a)">签到管理</button>
                    <button class="danger-link" @click="open('remove', a)">删除</button>
                  </template>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
        <div v-if="!result.items.length" class="empty" role="status">
          <template v-if="loading">正在加载活动…</template>
          <template v-else-if="error"><h2>暂时无法显示活动</h2></template>
          <template v-else>
            <div class="empty-art" aria-hidden="true">
              <svg viewBox="0 0 180 118" fill="none">
                <ellipse cx="90" cy="105" rx="78" ry="6" fill="#ebf1fe"/>
                <path d="M27 102V48l37-20v74Z" fill="#dce8ff"/>
                <path d="m29 51 36-20v70H29z" stroke="#8eacf4" stroke-width="2"/>
                <g fill="#92b2fa"><path d="M36 57h5v8h-5zm10-6h5v8h-5zm10-6h5v8h-5zM36 73h5v8h-5zm10-6h5v8h-5zm10-6h5v8h-5z"/></g>
                <circle cx="132" cy="33" r="16" fill="#ffdb89"/>
                <rect x="58" y="29" width="80" height="75" rx="8" fill="#fff" stroke="#7196ef" stroke-width="2.6"/>
                <path d="M57 36q0-8 8-8h66q8 0 8 8v13H57z" fill="#416fe6"/>
                <path d="M76 21v15m43-15v15" stroke="#173c96" stroke-width="5" stroke-linecap="round"/>
                <path d="M76 66h42M76 80h26" stroke="#c5d7ff" stroke-width="6" stroke-linecap="round"/>
                <circle cx="136" cy="88" r="18" fill="#2d59ce" stroke="#fff" stroke-width="3"/>
                <path :d="filtered ? 'M141 92l5 5m-6-11a6 6 0 1 1-12 0 6 6 0 0 1 12 0' : 'M129 88h14m-7-7v14'" stroke="#fff" stroke-linecap="round" stroke-width="2.5"/>
              </svg>
            </div>
            <h2>{{ filtered ? '暂无符合条件的活动' : '还没有活动' }}</h2>
            <p>{{ filtered ? '试试其他关键词或调整筛选条件' : '创建第一场活动，保存后即可发布和分享。' }}</p>
            <button v-if="filtered" class="btn outline" @click="reset">清空筛选</button>
          </template>
        </div>
        <div v-if="result.total" class="pagination">
          <span>共 {{ result.total }} 场活动</span>
          <button class="square" aria-label="上一页" :disabled="loading || result.page === 1" @click="search(result.page-1)">
            <Icon name="left" :size="16"/>
          </button>
          <span>{{ result.page }} / {{ pageCount }}</span>
          <button class="square" aria-label="下一页" :disabled="loading || result.page >= pageCount" @click="search(result.page+1)">
            <Icon name="right" :size="16"/>
          </button>
        </div>
      </div>
    </main>

    <div v-if="notice" class="toast" role="status"><Icon name="check"/>{{ notice }}</div>
    <PasswordDialog v-if="changingPassword" :username="admin.username" @close="changingPassword = false"
                    @changed="$emit('password-changed')"/>
    <ActivityDemoCreate v-if="panel === 'demo-create'" :initial="demoInitial" @back="closeDemo()" @created="demoCreated"/>
    <ActivityDemoDialog v-else-if="panel === 'demo' && demo" :key="demo.activity.id + ':' + demo.scenario"
                        :activity="demo.activity" :scenario="demo.scenario" :snapshot="demo.snapshot"
                        @back="closeDemo()" @create="startDemoCreate" @updated="demoUpdated" @unavailable="currentDemoUnavailable"/>
    <ActivityEditor v-else-if="['create','edit'].includes(panel)" :detail="selected" :types="types"
                    @close="close" @saved="saved"/>
    <RegistrationRoster v-else-if="panel === 'roster'" :activity="selected.activity" @close="close"/>
    <CheckinManager v-else-if="panel === 'checkin'" :event="selected.activity" @close="close"/>
    <ActivityShare v-else-if="panel === 'share' || panel === 'published'" :activity="selected.activity"
                   :published="panel === 'published'" @close="close" @edit="panel = 'edit'"/>
    <ActivityActions v-else-if="panel" :detail="selected" :action="panel"
                     @close="close" @published="published" @deleted="deleted" @edit="panel='edit'"/>
  </div>
</template>

<style scoped>
.workspace-menu { position:relative }
.workspace-actions { display:flex; gap:1px }
.workspace-actions .create-main { border-radius:7px 0 0 7px }
.workspace-actions .create-choices { padding:0 10px; border-radius:0 7px 7px 0 }
.workspace-popover { position:absolute; top:calc(100% + 5px); right:0; z-index:3; min-width:150px;
  padding:5px; border:1px solid var(--border); border-radius:8px; background:white; box-shadow:0 7px 20px #132c4d22 }
.workspace-popover button { display:flex; align-items:center; gap:6px; text-align:left; padding:7px 9px; width:100%;
  min-height:36px; border-radius:4px; color:var(--ink); white-space:nowrap; justify-content:flex-start }
.workspace-popover button:hover { background:#edf3ff; color:var(--blue) }
.activity-name { display:flex; flex-wrap:wrap; align-items:baseline; gap:4px 7px }
.demo-badge { border-radius:4px; padding:1px 5px; flex:none; color:#536782; background:#eaf0f9; font-size:11px }
.activities tr.highlighted { background:#edf4ff; box-shadow:inset 3px 0 #557de6 }
.activities tr:focus-visible { outline:2px solid #8eacf4; outline-offset:-2px }
.focus-notice { padding:10px 18px; border-bottom:1px solid #dce7fa; color:#335787; background:#f1f6ff }
.focus-notice button { color:var(--blue); font-weight:700; margin-left:5px }
@media(max-width:460px) {
  .workspace-actions .btn { padding:0 9px; gap:4px; font-size:13px }
  .workspace-actions .btn svg { width:15px }
}
.password-action { color:var(--soft); margin-left:18px; white-space:nowrap; padding:8px 0 }
.password-action:hover { color:var(--blue) }
@media(max-width:780px) {
  .password-action { margin-left:auto; font-size:12px }
  .password-action + .exit { margin-left:10px }
}
@media(max-width:440px) {
  .password-action + .exit span { display:none }
  .bar-inner .brand { font-size:14px; gap:4px }
}
</style>
