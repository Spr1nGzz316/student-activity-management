<script setup>
import { computed, reactive, ref, shallowRef } from 'vue'
import { saveActivity, getActivity, describe, dateTime } from './activities.js'
import { ACTIVITY_CONFLICT, activityFields, compare, reapply } from './editVersions.js'
import VersionConflict from './VersionConflict.vue'
import Sheet from './Sheet.vue'
import Icon from './Icon.vue'

const props = defineProps({ detail: Object, types: Array })
const emit = defineEmits(['close', 'saved'])
const base = shallowRef(props.detail ?? null)
const original = computed(() => base.value?.activity)
const attachments = computed(() => base.value?.attachments || [])
const formFor = a => ({
  name: a?.name || '', typeId: a?.typeId || '', description: a?.description || '', location: a?.location || '',
  startTime: a?.startTime || '', endTime: a?.endTime || '', registrationDeadline: a?.registrationDeadline || '',
  capacity: a?.capacity ?? '', liveUrl: a?.liveUrl || '', pageExpiresAt: a?.pageExpiresAt || null
})
const form = reactive({ ...formFor(original.value), removeAttachmentIds: [] })
const kept = computed(() => attachments.value.filter(a => !form.removeAttachmentIds.includes(a.id)))
const files = ref([])
const error = ref('')
const busy = ref(false)
const conflicting = ref(false)
const reading = ref(false)
const conflictReadError = ref('')
const latest = shallowRef(null)
const format = (key, value) => key === 'typeId' ? props.types.find(t => t.id === value)?.name || value :
  key.endsWith('Time') || key.endsWith('At') || key === 'registrationDeadline' ? dateTime(value) : value
const comparison = computed(() => {
  if (!latest.value) return []
  const labels = compare(activityFields, formFor(original.value), form, formFor(latest.value.activity), format)
  labels.push({
    label: '附件', draft: [...kept.value, ...files.value].map(f => f.name).join('、') || '无',
    latest: latest.value.attachments.map(f => f.name).join('、') || '无',
    mine: !!(form.removeAttachmentIds.length || files.value.length),
    theirs: JSON.stringify(attachments.value) !== JSON.stringify(latest.value.attachments)
  })
  return labels.filter(r => r.mine || r.theirs)
})
const conflictNote = computed(() => latest.value ? '已读到后台最新值：' +
  (latest.value.activity.publishedAt ? '已发布' : '未发布') + '，已报名 ' + latest.value.activity.registeredCount + ' 人。' :
  '尚未读取后台最新值。')
const notice = ref('')

async function loadLatest() {
  if (reading.value || !original.value) return
  reading.value = true
  latest.value = null
  conflictReadError.value = ''
  try {
    latest.value = await getActivity(original.value.id)
  } catch (e) {
    conflictReadError.value = e.status === 404 ? '该活动已不存在或已删除，当前草稿不能保存。' : describe(e)
  } finally {
    reading.value = false
  }
}

function applyLatest() {
  if (!latest.value || reading.value) return
  const snapshot = latest.value
  const newAttachments = new Set(snapshot.attachments.map(f => f.id))
  // 只重放原草稿用户明确选中的附件删除；保留仍在浏览器内存里的新增文件。
  form.removeAttachmentIds = form.removeAttachmentIds.filter(id => newAttachments.has(id))
  Object.assign(form, reapply(activityFields, formFor(original.value), form, formFor(snapshot.activity)))
  base.value = snapshot
  latest.value = null
  conflicting.value = false
  error.value = ''
  notice.value = '你的改动已应用到最新表单，尚未保存。请核对后点击「保存修改」。'
}

function selectFiles(event) {
  error.value = ''
  const additions = Array.from(event.target.files)
  event.target.value = ''
  if (kept.value.length + files.value.length + additions.length > 4) {
    error.value = '每场活动最多保留 4 个附件'
  } else if (additions.some(f => !f.size || f.size > 5242880 || !/\.(pdf|png|jpe?g)$/i.test(f.name))) {
    error.value = '请选择 5 MB 以内的 PDF、JPG 或 PNG 文件，文件不能为空'
  } else {
    files.value.push(...additions)
  }
}

async function save() {
  if (busy.value || conflicting.value) return
  error.value = ''
  if (!form.name.trim() || !form.description.trim() || !form.location.trim()) {
    error.value = '请填写完整的活动名称、简介和地点'
  } else if (Date.parse(form.endTime) <= Date.parse(form.startTime)) {
    error.value = '结束时间必须晚于开始时间'
  } else if (Date.parse(form.registrationDeadline) > Date.parse(form.startTime)) {
    error.value = '报名截止时间不能晚于活动开始时间'
  } else if (!Number.isInteger(form.capacity) || form.capacity < 1) {
    error.value = '人数上限必须为正整数'
  } else if (original.value && original.value.registeredCount > form.capacity) {
    error.value = '人数上限不能低于已报名的 ' + original.value.registeredCount + ' 人'
  } else if (kept.value.length + files.value.length > 4) {
    error.value = '后台附件有更新。每场活动最多保留 4 个附件，请移除多余文件后重试。'
  }
  if (error.value) return
  busy.value = true
  try {
    const detail = await saveActivity(original.value?.id, { ...form, version: original.value?.version }, files.value)
    emit('saved', detail)
  } catch (e) {
    if (e.code === ACTIVITY_CONFLICT || (original.value && e.status === 404)) {
      conflicting.value = true
      latest.value = null
      notice.value = ''
      conflictReadError.value = e.status === 404 ? '该活动已不存在或已删除，当前草稿不能保存。' : ''
    } else error.value = describe(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Sheet :title="original ? '编辑活动' : '创建活动'" :busy="busy" wide @close="emit('close')">
    <form class="sheet-form" @submit.prevent="save">
      <div class="sheet-body edit-grid">
        <VersionConflict v-if="conflicting" title="这场活动已被修改，未保存本次草稿"
                         :rows="comparison" :latest="!!latest" :loading="reading" :note="conflictNote"
                         :error="conflictReadError" @load="loadLatest" @reapply="applyLatest"/>
        <p v-if="notice" class="span2 muted" role="status">{{ notice }}</p>
        <label class="span2">活动名称
          <input v-model.trim="form.name" name="name" required autofocus maxlength="100" placeholder="填写对外展示的活动名称">
        </label>
        <label>活动类型
          <select v-model="form.typeId" name="typeId" required>
            <option value="" disabled>请选择类型</option>
            <option v-for="t in types" :key="t.id" :value="t.id">{{ t.name }}</option>
          </select>
        </label>
        <label>人数上限
          <input v-model.number="form.capacity" name="capacity" type="number" min="1" max="2147483647"
                 step="1" required placeholder="可报名人数">
        </label>
        <label class="span2">活动简介
          <textarea v-model="form.description" rows="3" name="description" maxlength="10000" required
                    placeholder="介绍活动内容、面向对象及参与须知"></textarea>
        </label>
        <label class="span2">活动地点
          <input v-model.trim="form.location" name="location" required maxlength="200" placeholder="校区、楼宇和房间号，或线上会议地点">
        </label>
        <label>开始时间
          <input v-model="form.startTime" name="startTime" type="datetime-local" required>
        </label>
        <label>结束时间
          <input v-model="form.endTime" name="endTime" type="datetime-local" required>
        </label>
        <label>报名截止时间
          <input v-model="form.registrationDeadline" name="registrationDeadline" type="datetime-local" required>
        </label>
        <label v-if="original?.publishedAt">宣传页失效时间
          <input v-model="form.pageExpiresAt" name="pageExpiresAt" type="datetime-local" required>
        </label>
        <label :class="{span2: original?.publishedAt}">
          <span>直播链接 <em>选填</em></span>
          <input v-model.trim="form.liveUrl" name="liveUrl" type="url" maxlength="500" placeholder="https://">
        </label>
        <div class="span2 files">
          <div class="file-line">
            <label class="btn outline attach">
              <Icon name="paperclip" :size="16"/>添加附件
              <input type="file" multiple accept=".pdf,.png,.jpg,.jpeg" @change="selectFiles">
            </label>
            <span>选填，最多 4 个 PDF、JPG 或 PNG，单个不超过 5 MB</span>
          </div>
          <div v-for="file in kept" :key="file.id" class="file-line">
            <a :href="'/api/activities/'+original.id+'/attachments/'+file.id">{{ file.name }}</a>
            <button type="button" class="danger-link" @click="form.removeAttachmentIds.push(file.id)">移除</button>
          </div>
          <div v-for="(file, index) in files" :key="index + file.name" class="file-line">
            <span>{{ file.name }}</span>
            <button type="button" class="danger-link" @click="files.splice(index, 1)">移除</button>
          </div>
        </div>
      </div>
      <div class="sheet-foot">
        <div class="note">
          <span v-if="error" role="alert">{{ error }}</span>
          <span v-else>{{ original?.publishedAt ? '保存后会同步更新原宣传页' : '保存后活动为未发布状态' }}</span>
        </div>
        <button type="button" class="btn outline" :disabled="busy" @click="emit('close')">取消</button>
        <button type="submit" class="btn solid" :disabled="busy || conflicting">{{ busy ? '保存中…' : original ? '保存修改' : '保存活动' }}</button>
      </div>
    </form>
  </Sheet>
</template>
