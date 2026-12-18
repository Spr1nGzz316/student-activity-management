<script setup>
import { computed, ref, shallowRef } from 'vue'
import { dateTime, describe, period, states, getActivity, publishActivity, removeActivity } from './activities.js'
import { ACTIVITY_CONFLICT } from './editVersions.js'
import { isScenario } from './activityDemos.js'
import VersionConflict from './VersionConflict.vue'
import Sheet from './Sheet.vue'

const props = defineProps({ detail: Object, action: String })
const emit = defineEmits(['close', 'edit', 'published', 'deleted'])
const current = shallowRef(props.detail)
const a = computed(() => current.value.activity)
const titles = { publish: '发布活动', remove: '删除活动', view: '活动详情' }
const busy = ref(false)
const expires = ref(a.value.endTime)
const error = ref('')
const conflicting = ref(false)
const reading = ref(false)
const latest = shallowRef(null)
const conflictNote = computed(() => latest.value ? '后台最新活动：' + latest.value.activity.name +
  ' · ' + latest.value.activity.location + ' · ' + period(latest.value.activity) +
  '。已报名 ' + latest.value.activity.registeredCount + ' 人。' : '')
const alreadyPublished = computed(() => props.action === 'publish' && !!latest.value?.activity.publishedAt)
const note = ref('')

async function loadLatest() {
  if (reading.value) return
  reading.value = true
  error.value = ''
  latest.value = null
  try { latest.value = await getActivity(a.value.id) } catch (e) {
    error.value = e.status === 404 ? '该活动已不存在或已删除。' : describe(e)
  } finally { reading.value = false }
}
function useLatest() {
  if (!latest.value || alreadyPublished.value || reading.value) return
  current.value = latest.value
  latest.value = null
  conflicting.value = false
  note.value = '已将确认对象更新为最新版本，尚未执行操作。'
}

async function submit() {
  if (busy.value || conflicting.value) return
  busy.value = true
  error.value = ''
  try {
    if (props.action === 'remove') {
      await removeActivity(a.value.id, a.value.version)
      emit('deleted')
    } else if (props.action === 'publish') {
      emit('published', await publishActivity(a.value.id, expires.value, a.value.version))
    }
  } catch (e) {
    if (e.code === ACTIVITY_CONFLICT || e.status === 404) {
      conflicting.value = true
      if (e.status === 404) error.value = '该活动已不存在或已删除。'
      note.value = ''
    } else error.value = describe(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Sheet :title="titles[action]" :busy="busy" @close="emit('close')">
    <form class="sheet-form" @submit.prevent="submit">
      <div class="sheet-body">
        <h3 class="subject">{{ a.name }}</h3>
        <p class="muted">{{ period(a) }} · {{ a.location }}</p>
        <VersionConflict v-if="conflicting" title="活动内容已变化，本次未执行操作"
                         :latest="!!latest" :loading="reading" :note="conflictNote" :error="error"
                         :decision-note="alreadyPublished ? '该活动已发布，无需重复操作。' : '核对最新活动信息后，再决定是否继续。'"
                         next-label="使用最新活动信息" :can-apply="!alreadyPublished" @load="loadLatest" @reapply="useLatest"/>
        <p v-if="note" class="hint" role="status">{{ note }}</p>
        <template v-if="action === 'remove'">
          <p class="warning">确认删除这场活动吗？</p>
          <p class="muted">删除后活动将从列表移除。{{ a.publishedAt ? '原宣传页、报名和签到入口将关闭，已有记录会保留。' : '' }}</p>
        </template>
        <template v-else-if="action === 'publish'">
          <label class="expires">宣传页失效时间
            <input name="pageExpiresAt" v-model="expires" type="datetime-local" required>
          </label>
          <p class="muted">默认在活动结束时失效。报名截止时间为 {{ dateTime(a.registrationDeadline) }}。</p>
          <p class="hint">发布后任何持有链接的人都能查看活动信息和附件。</p>
        </template>
        <template v-else-if="action === 'view'">
          <p v-if="isScenario(a.demoScenario)" class="hint">演示活动，不会对外开放报名。演示操作位于本行的「更多」菜单。</p>
          <dl class="facts">
            <dt>活动类型</dt><dd>{{ a.typeName }} · {{ states[a.status] }}</dd>
            <dt>报名人数</dt><dd>{{ a.registeredCount }} / {{ a.capacity }} 人</dd>
            <dt>报名截止</dt><dd>{{ dateTime(a.registrationDeadline) }}</dd>
            <dt v-if="a.publishedAt">发布时间</dt><dd v-if="a.publishedAt">{{ dateTime(a.publishedAt) }}</dd>
            <dt v-if="a.pageExpiresAt">宣传页失效</dt><dd v-if="a.pageExpiresAt">{{ dateTime(a.pageExpiresAt) }}</dd>
            <dt>活动简介</dt><dd class="preserve">{{ a.description }}</dd>
            <template v-if="a.liveUrl"><dt>直播链接</dt><dd><a :href="a.liveUrl" target="_blank" rel="noopener noreferrer">打开直播</a></dd></template>
            <template v-if="detail.attachments.length">
              <dt>附件</dt>
              <dd><a v-for="f in detail.attachments" :key="f.id" class="download" :href="'/api/activities/'+a.id+'/attachments/'+f.id">{{ f.name }}</a></dd>
            </template>
          </dl>
        </template>
        <p v-if="error && !conflicting" role="alert">{{ error }}</p>
      </div>
      <div class="sheet-foot">
        <template v-if="action === 'remove' || action === 'publish'">
          <button type="button" class="btn outline" :disabled="busy" @click="emit('close')">取消</button>
          <button type="submit" class="btn" :class="action === 'remove' ? 'danger' : 'solid'" :disabled="busy || conflicting">
            {{ busy ? '处理中…' : action === 'remove' ? '确认删除' : '确认发布' }}
          </button>
        </template>
        <template v-else>
          <button type="button" class="btn outline" @click="emit('close')">关闭</button>
          <button v-if="!isScenario(a.demoScenario)" type="button" class="btn solid" @click="emit('edit')">编辑活动</button>
        </template>
      </div>
    </form>
  </Sheet>
</template>
