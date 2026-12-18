<script setup>
import { onBeforeUnmount, ref } from 'vue'
import { describe } from './activities.js'
import { createDemo, isScenario } from './activityDemos.js'
import Icon from './Icon.vue'
import Sheet from './Sheet.vue'

const props = defineProps({ initial: String })
const emit = defineEmits(['back', 'created'])
const choice = ref(isScenario(props.initial) ? props.initial : 'seat')
const busy = ref(false)
const error = ref('')
let controller
onBeforeUnmount(() => controller?.abort())

async function create() {
  if (busy.value) return
  error.value = ''
  busy.value = true
  controller = new AbortController()
  const { signal } = controller
  const timer = setTimeout(() => controller.abort(), 45000)
  try {
    emit('created', await createDemo(choice.value, signal))
  } catch (e) {
    error.value = signal.aborted ? '未能确认是否创建成功。请先到活动列表查看，不要重复创建。' : describe(e)
  } finally {
    clearTimeout(timer)
    busy.value = false
  }
}
</script>

<template>
  <Sheet title="创建演示活动" :busy="busy" @close="emit('back')">
    <form class="sheet-form" @submit.prevent="create">
      <div class="sheet-body sample">
        <p>选择要演示的场景。活动会出现在普通列表，标为「演示」，不提供对外分享。</p>
        <fieldset>
          <legend>选择初始配置</legend>
          <label class="sample-choice" :class="{chosen: choice === 'seat'}">
            <input v-model="choice" type="radio" value="seat" :disabled="busy">
            <Icon name="people" :size="23"/>
            <span><b>报名：最后一个名额</b><small>活动已发布，容量 2 人。先放入 1 位样例报名人。</small></span>
          </label>
          <label class="sample-choice" :class="{chosen: choice === 'edit'}">
            <input v-model="choice" type="radio" value="edit" :disabled="busy">
            <Icon name="file" :size="23"/>
            <span><b>编辑：两个管理员会话</b><small>地点 G324、容量 100 人，准备两份独立编辑草稿。</small></span>
          </label>
        </fieldset>
        <p v-if="error" role="alert">{{ error }}</p>
      </div>
      <div class="sheet-foot">
        <button type="button" class="btn outline" :disabled="busy" @click="emit('back')">取消</button>
        <button type="submit" class="btn solid" :disabled="busy">{{ busy ? '正在创建…' : '创建演示活动' }}</button>
      </div>
    </form>
  </Sheet>
</template>

<style scoped>
.sample p { color:var(--soft) }
.sample fieldset { display:grid; gap:9px; border:0; padding:0; margin:14px 0 0; min-width:0 }
.sample legend { font-weight:700; margin-bottom:8px }
.sample .sample-choice { display:grid; grid-template-columns:auto auto minmax(0,1fr); align-items:center; gap:10px;
  border:1px solid var(--border); border-radius:9px; padding:12px 10px; cursor:pointer }
.sample .chosen { border-color:#8ca9ef; background:#f2f6ff }
.sample-choice input { width:16px; height:16px; margin:0; accent-color:var(--blue) }
.sample-choice svg { color:var(--blue) }
.sample-choice small { display:block; color:var(--soft); font-size:13px; font-weight:400 }
</style>
