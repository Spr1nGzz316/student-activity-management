<script setup>
import { computed, reactive, ref } from 'vue'
import { saveActivity, describe } from './activities.js'
import Sheet from './Sheet.vue'
import Icon from './Icon.vue'

const props = defineProps({ detail: Object, types: Array })
const emit = defineEmits(['close', 'saved'])
const original = props.detail?.activity
const attachments = props.detail?.attachments || []
const form = reactive({
  name: original?.name || '',
  typeId: original?.typeId || '',
  description: original?.description || '',
  location: original?.location || '',
  startTime: original?.startTime || '',
  endTime: original?.endTime || '',
  registrationDeadline: original?.registrationDeadline || '',
  capacity: original?.capacity ?? '',
  liveUrl: original?.liveUrl || '',
  pageExpiresAt: original?.pageExpiresAt || null,
  removeAttachmentIds: []
})
const kept = computed(() => attachments.filter(a => !form.removeAttachmentIds.includes(a.id)))
const files = ref([])
const error = ref('')
const busy = ref(false)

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
  if (busy.value) return
  error.value = ''
  if (!form.name.trim() || !form.description.trim() || !form.location.trim()) {
    error.value = '请填写完整的活动名称、简介和地点'
  } else if (Date.parse(form.endTime) <= Date.parse(form.startTime)) {
    error.value = '结束时间必须晚于开始时间'
  } else if (Date.parse(form.registrationDeadline) > Date.parse(form.startTime)) {
    error.value = '报名截止时间不能晚于活动开始时间'
  } else if (!Number.isInteger(form.capacity) || form.capacity < 1) {
    error.value = '人数上限必须为正整数'
  } else if (original && original.registeredCount > form.capacity) {
    error.value = '人数上限不能低于已报名的 ' + original.registeredCount + ' 人'
  }
  if (error.value) return
  busy.value = true
  try {
    const detail = await saveActivity(original?.id, form, files.value)
    emit('saved', detail)
  } catch (e) {
    error.value = describe(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Sheet :title="original ? '编辑活动' : '创建活动'" :busy="busy" wide @close="emit('close')">
    <form class="sheet-form" @submit.prevent="save">
      <div class="sheet-body edit-grid">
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
        <button type="submit" class="btn solid" :disabled="busy">{{ busy ? '保存中…' : original ? '保存修改' : '保存活动' }}</button>
      </div>
    </form>
  </Sheet>
</template>
