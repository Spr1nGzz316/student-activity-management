<script setup>
import { computed, ref } from 'vue'
import { useConcurrencyDemo } from './useConcurrencyDemo.js'

const props = defineProps({ initial: {type: Object, required: true}, blocked: Boolean })
const emit = defineEmits(['updated', 'unavailable'])
const { state, loading, busy, problem, request } = useConcurrencyDemo(props.initial,
  (next, action) => emit('updated', next, action), () => emit('unavailable'))
const confirm = ref('')
const phase = computed(() => state.value?.phase)
const unavailable = computed(() => busy.value || !!problem.value)
const variants = [
  { name: '管理员会话甲', change: '地点 G324 → G328', label: '甲' },
  { name: '管理员会话乙', change: '容量 100 → 200 人', label: '乙' }
]
const desc = value => value ? value.location + ' · ' + value.capacity + ' 人 · 版本 ' + value.version : '尚未回读'
const result = person => state.value?.results.find(r => r.name === person.name)
const status = {
  idle: '等待准备', preparing: '准备中', ready: '等待提交', saving: '提交中',
  conflict: '已验证一次版本冲突', review: '待确认重新应用', applying: '重新应用中',
  passed: '两项修改均保留', failed: '核验未通过', ended: '已结束', cleaning: '正在清理', cleaned: '已清理'
}
const time = new Intl.DateTimeFormat('zh-CN', { timeZone:'Asia/Shanghai', hour12:false,
  hour:'2-digit', minute:'2-digit', second:'2-digit', fractionalSecondDigits:3 })
function formatTime(value) {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '' : time.format(date)
}
async function accept() {
  const action = confirm.value
  confirm.value = ''
  await request(action)
}
</script>

<template>
  <section class="edit-demo" :data-phase="phase" :data-activity-id="state.activityId">
    <p v-if="problem" class="edit-alert" role="alert">{{ problem }}</p>
    <div class="edit-card">
      <div class="edit-groups">
        <div>
          <h2>同一份活动，两份编辑草稿</h2>
          <p>{{ state.title }}</p>
          <p class="muted">同一账号授权的两个独立认证会话，共同编辑本行活动。</p>
        </div>
        <span class="pill" role="status">{{ phase === 'ready' && blocked ? '未满足开展条件' : status[phase] || '正在读取进度' }}</span>
      </div>
      <p v-if="state?.baseline" class="original"><b>双方原值：</b>{{ desc(state.baseline) }}</p>
      <div class="edit-actions">
        <button type="button" class="btn outline" :disabled="!!loading" @click="request()">{{ problem ? '重新同步' : '同步进度' }}</button>
        <template v-if="phase === 'ready' && !blocked">
          <button type="button" class="btn solid" :disabled="unavailable" @click="request('race')">同时提交编辑</button>
          <button type="button" class="btn outline" :disabled="unavailable" @click="request('first-a')">让甲先提交</button>
          <button type="button" class="btn outline" :disabled="unavailable" @click="request('first-b')">让乙先提交</button>
        </template>
        <button v-if="state.roundId && !['ended','cleaned'].includes(phase)" type="button" class="btn outline" :disabled="unavailable" @click="confirm = 'end'">结束演示</button>
        <button v-if="phase === 'ended'" type="button" class="btn outline clear-demo" :disabled="unavailable" @click="confirm = 'cleanup'">清理演示活动</button>
      </div>
    </div>
    <p v-if="state?.error" class="edit-alert" role="alert">{{ state.error }}</p>
    <div class="compare">
      <section v-for="person in variants" :key="person.name" class="edit-card" :class="{ won: result(person)?.status === 200, lost: result(person)?.conflict }" :aria-label="person.name">
        <h3>{{ person.name }}</h3>
        <p v-if="state.baseline" class="muted">最初读到版本 {{ state.baseline.version }}</p>
        <p><b>草稿：</b>{{ person.change }}</p>
        <p class="edit-result" v-if="result(person)">
          {{ result(person).message }}<br>
          {{ result(person).status ? '业务状态 ' + result(person).status : '未取得状态码' }}<template v-if="result(person).ms != null"> · {{ result(person).ms }} ms</template>
        </p>
      </section>
    </div>
    <section v-if="state?.readback || state?.loser || state?.cleanup" class="edit-card">
      <h3>本行最新回读</h3>
      <p aria-label="实际结果">{{ desc(state.readback) }}</p>
      <p v-if="state.loser && ['conflict','review'].includes(phase)">
        <b>冲突方的草稿仍保留：</b>{{ variants.find(p => p.name === state.loser)?.change }}
      </p>
      <p v-if="phase === 'conflict'">旧版本未覆盖成功方。读取最新值不会自动重试。</p>
      <p v-if="phase === 'review'"><b>最新值：</b>{{ desc(state.latest) }}。核对后只应用冲突方这一处修改。</p>
      <div class="edit-actions">
        <button v-if="phase === 'conflict'" type="button" class="btn outline" :disabled="unavailable" @click="request('load')">加载最新值</button>
        <button v-if="phase === 'review'" type="button" class="btn solid" :disabled="unavailable" @click="confirm = 'apply'">应用保留的草稿</button>
      </div>
      <p v-if="state.cleanup">{{ state.cleanup }}</p>
    </section>
    <section v-if="confirm" class="demo-confirm">
      <p v-if="confirm === 'end'">结束后可继续核对本行活动和过程记录，不会删除活动。</p>
      <p v-else-if="confirm === 'cleanup'">只清理当前行绑定的演示活动，清理后不可回看本轮。</p>
      <p v-else>使用刚核对的版本保存冲突方这一处修改，保留已经成功的修改。</p>
      <div class="edit-actions">
        <button type="button" class="btn outline" @click="confirm = ''">取消</button>
        <button type="button" class="btn" :class="confirm === 'cleanup' ? 'danger' : 'solid'" :disabled="unavailable" @click="accept">
          {{ { end:'确认结束', cleanup:'确认清理', apply:'确认应用草稿' }[confirm] }}
        </button>
      </div>
    </section>
    <section v-if="state.events.length" class="edit-card">
      <h3>本轮操作记录 · #{{ state.roundId.slice(0, 8) }}</h3>
      <ol class="trace">
        <li v-for="(ev,i) in state.events" :key="i"><time>{{ formatTime(ev.at) }}</time> {{ ev.message }}</li>
      </ol>
    </section>
  </section>
</template>

<style scoped>
.edit-demo { display:grid; gap:12px; font-variant-numeric:tabular-nums }
.edit-actions,.edit-groups { display:flex; align-items:center; gap:10px; flex-wrap:wrap }
.edit-groups { justify-content:space-between }
.edit-card h2,.edit-card h3 { margin:0; color:#193862 }
.edit-card { background:#fff; border:1px solid var(--border,#d2def0); border-radius:12px; padding:14px 18px; overflow-wrap:anywhere }
.pill { background:#eaf2ff; color:#22558e; font-weight:700; border-radius:6px; padding:5px 9px }
.compare { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:12px }
.edit-card p { margin:.5rem 0 }
.edit-result { font-weight:700 }
.won { border-left:4px solid #14835f }
.lost { border-left:4px solid #b16c14 }
.original { color:#214675 }
.muted { color:#476489 }
.demo-confirm { padding:12px 14px; background:#fff7e8; border:1px solid #eed6b4; border-radius:8px }
.demo-confirm .edit-actions { margin-top:9px; justify-content:flex-end }
.clear-demo { color:#a2293c }
.edit-alert { margin:0; color:#9d3131; padding:8px 12px; background:#fff0f0; border-radius:8px }
.trace { margin:8px 0 0; padding-left:1.6em; line-height:1.55 }
.trace time { color:#476489; margin-right:.5em }
.btn:focus-visible { outline:2px solid #286cba; outline-offset:2px }
@media(max-width:530px) { .edit-card { padding:10px } .compare { gap:8px } .edit-demo .btn { min-height:40px } }
</style>

