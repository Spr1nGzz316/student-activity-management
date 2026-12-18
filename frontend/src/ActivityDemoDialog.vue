<script setup>
import { computed, ref } from 'vue'
import Sheet from './Sheet.vue'
import ConcurrencyDemo from './ConcurrencyDemo.vue'
import EditConcurrencyDemo from './EditConcurrencyDemo.vue'
import { scenarioNames } from './activityDemos.js'

const props = defineProps({
  activity: { type: Object, required: true },
  scenario: { type: String, required: true },
  snapshot: Object
})
const emit = defineEmits(['back', 'create', 'updated', 'unavailable'])
const state = ref(props.snapshot)
const mismatch = computed(() => !props.snapshot)
const invalidStart = computed(() => {
  if (state.value?.phase !== 'ready') return false
  const a = props.activity
  return props.scenario === 'seat' ? a.status !== 'OPEN' || a.capacity !== 2 || a.registeredCount !== 1
    : a.location !== 'G324' || a.capacity !== 100
})
const conditions = computed(() => props.scenario === 'seat'
  ? '报名演示需要专用的报名场景：已发布、报名未截止、总名额 2、已报名 1。'
  : '编辑演示需要专用的编辑场景：地点 G324、容量 100 人。')
function update(next, action) {
  state.value = next
  emit('updated', next, action)
}
</script>

<template>
  <Sheet :title="scenarioNames[scenario]" wide class="activity-demo-sheet" @close="emit('back')">
    <div class="sheet-body">
      <div v-if="mismatch || invalidStart" class="scenario-mismatch">
        <h3>{{ activity.name }}</h3>
        <p role="alert">{{ mismatch ? '这行活动的演示场景不匹配。' : '当前活动已不满足这个场景的初始条件。' }}</p>
        <p>{{ conditions }} 不会重置或替换这条活动。</p>
        <button type="button" class="btn solid" @click="emit('create', scenario)">新建此场景的演示活动</button>
      </div>
      <!-- A verified round remains manageable even if its initial conditions have expired.
           The mismatch branch has no bound snapshot and never mounts either action panel. -->
      <template v-if="!mismatch">
        <ConcurrencyDemo v-if="scenario === 'seat'" :initial="snapshot" :blocked="invalidStart"
                         @updated="update" @unavailable="emit('unavailable')"/>
        <EditConcurrencyDemo v-else :initial="snapshot" :blocked="invalidStart"
                             @updated="update" @unavailable="emit('unavailable')"/>
        <div class="new-scenario" v-if="state.phase === 'failed'">
          <p>如需重新演示，请新建对应场景。本活动和已有记录不会被重置。</p>
          <button type="button" class="btn outline" @click="emit('create', scenario)">新建此场景的演示活动</button>
        </div>
      </template>
    </div>
    <div class="sheet-foot">
      <p v-if="!mismatch" class="note">本轮绑定活动 #{{ activity.id }} · 关闭不影响这条活动</p>
      <button type="button" class="btn outline" @click="emit('back')">返回活动列表</button>
    </div>
  </Sheet>
</template>

<style scoped>
.sheet.activity-demo-sheet { width:min(1120px,96vw); max-height:96svh }
.activity-demo-sheet .sheet-head,.activity-demo-sheet .sheet-foot { padding-block:12px }
.scenario-mismatch { max-width:650px; margin:0 auto 14px }
.scenario-mismatch p,.new-scenario p { margin:8px 0 12px; color:var(--soft) }
.scenario-mismatch .btn,.new-scenario .btn { width:fit-content; max-width:100%; white-space:normal; padding-inline:12px }
.new-scenario { margin-top:12px; padding:12px; border:1px solid var(--border); border-radius:8px }
@media(max-width:780px) { .sheet.activity-demo-sheet { width:calc(100% - 18px) } }
@media(max-width:590px) {
  .activity-demo-sheet .sheet-foot { gap:3px; padding-block:8px }
  .activity-demo-sheet .sheet-foot .note { font-size:11px }
}
</style>
