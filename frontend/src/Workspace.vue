<script setup>
import { computed, ref, onMounted, onUnmounted } from 'vue'
import { listActivities, loadTypes, getActivity, states, dateTime, describe } from './activities.js'
import ActivityEditor from './ActivityEditor.vue'
import RegistrationRoster from './RegistrationRoster.vue'
import CheckinManager from './CheckinManager.vue'
import ActivityShare from './ActivityShare.vue'
import ActivityActions from './ActivityActions.vue'
import Icon from './Icon.vue'
import PasswordDialog from './PasswordDialog.vue'

defineProps({ admin: Object, signOutError: String, busy: Boolean })
defineEmits(['logout', 'password-changed'])
const changingPassword = ref(false)
const blank = () => ({ keyword: '', typeId: '', status: '', from: '', to: '' })
const draft = ref(blank())
const applied = ref(blank())
const types = ref([])
const result = ref({ items: [], page: 1, pageSize: 8, total: 0 })
const pageCount = computed(() => Math.max(1, Math.ceil(result.value.total / result.value.pageSize)))
const filtered = computed(() => Object.values(applied.value).some(Boolean))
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
  window.addEventListener('focus', sync)
  refreshTimer = setInterval(sync, 30000)
})
onUnmounted(() => {
  sequence++
  clearTimeout(timer)
  clearInterval(refreshTimer)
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
          <button type="button" class="btn solid " :disabled="opening" @click="open('create')">
            <Icon name="add" :size="19"/>创建活动
          </button>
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

        <table class="activities" aria-label="活动列表" :aria-busy="loading">
          <thead><tr>
            <th>活动名称 / 地点</th><th>类型</th><th>活动时间</th><th>状态</th>
            <th>报名人数</th><th>发布时间</th><th>操作</th>
          </tr></thead>
          <tbody>
            <tr v-for="a in result.items" :key="a.id"
                :data-activity-id="a.id" tabindex="-1">
              <td class="title-cell">
                <div class="activity-name">
                  <button class="activity-title" @click="open('view', a)">{{ a.name }}</button>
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
                    <button @click="open('edit', a)">编辑</button>
                    <button v-if="a.publishedAt" @click="open('share', a)">分享</button>
                    <button v-else @click="open('publish', a)">发布</button>
                    <button v-if="a.publishedAt" @click="open('roster', a)">报名名单</button>
                    <button v-if="a.publishedAt" @click="open('checkin', a)">签到管理</button>
                    <button class="danger-link" @click="open('remove', a)">删除</button>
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
    <ActivityEditor v-if="['create','edit'].includes(panel)" :detail="selected" :types="types"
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
