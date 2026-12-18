<script setup>
import { computed, ref } from 'vue'
import Icon from './Icon.vue'
import { useConcurrencyDemo } from './useConcurrencyDemo.js'

const props = defineProps({ initial: { type: Object, required: true }, blocked: Boolean })
const emit = defineEmits(['updated', 'unavailable'])
const { state, loading, busy, problem, request } = useConcurrencyDemo(props.initial,
  (next, action) => emit('updated', next, action), () => emit('unavailable'))
const confirming = ref('')
const rosterOpen = ref(false)
const selected = ref('')
const phase = computed(() => state.value?.phase)
const ended = computed(() => phase.value === 'ended')
const ready = computed(() => phase.value === 'ready')
const hasRound = computed(() => !!state.value?.roundId)
const number = computed(() => state.value?.roundId?.slice(0, 8))
const before = computed(() => state.value?.baseline)
const responded = computed(() => state.value?.events.some(e => e.step === 'response'))
const list = computed(() => state.value?.roster)
const after = computed(() => responded.value && list.value)
const unavailable = computed(() => busy.value || !!problem.value)
const phases = {
  idle: '尚未开始', preparing: '准备中', ready: '等待提交', racing: '并发提交中',
  verifying: '核对名单中', passed: '核验通过', failed: '核验未通过', ended: '演示已结束', cleaning: '正在清理', cleaned: '已清理'
}
const actions = { race: '正在提交…', end: '正在结束…', cleanup: '正在清理…' }
const clock = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', hour12: false, hour: '2-digit', minute: '2-digit',
  second: '2-digit', fractionalSecondDigits: 3
})
const time = at => clock.format(new Date(at))
const steps = [
  ['prepare', '准备活动'], ['seed', '预先报名'], ['race', '同时提交'],
  ['response', '服务端响应'], ['verify', '核对名单'], ['end', '结束演示'], ['cleanup', '清理活动']
]
const history = computed(() => steps.map(([step, label]) => ({
  step, label, records: state.value.events.filter(e => e.step === step)
})))
const details = computed(() => history.value.find(row => row.step === selected.value && row.records.length) ||
  history.value.find(row => row.step === state.value.events.at(-1)?.step))
const success = racer => racer.code === 201 && racer.empty
const isWinner = name => state.value.racers.some(r => r.name === name && success(r))
function resultClass(racer) {
  if (success(racer)) return 'admitted'
  if (racer.full) return 'full'
  return racer.ms != null || racer.code != null ? 'unexpected' : ''
}

async function run(action) {
  if (action === 'race' && props.blocked) return
  confirming.value = ''
  selected.value = ''
  await request(action)
}
async function showRoster() {
  if (rosterOpen.value) { rosterOpen.value = false; return }
  if (ended.value || await request('roster')) rosterOpen.value = true
}
</script>

<template>
  <section class="demo seat-demo" :data-phase="phase" :data-activity-id="state.activityId">
    <div class="demo-top">
      <div class="demo-title">
        <strong class="bound-title">{{ state.title }}</strong>
      </div>
      <div class="actions">
        <button class="sync" @click="run('state')" :disabled="!!loading">
          <Icon name="reset" :size="15"/>{{ problem ? '重新同步' : '同步进度' }}
        </button>
        <button v-if="hasRound && !ended" class="btn outline" :disabled="unavailable" @click="confirming = 'end'">
          {{ loading === 'end' ? actions.end : '结束演示' }}
        </button>
        <button v-if="ready && !blocked" class="btn solid" :disabled="unavailable" @click="run('race')">
          <Icon name="send"/>{{ loading === 'race' ? actions.race : '同时提交' }}
        </button>
        <button v-if="ended" type="button" class="btn outline clear-demo" :disabled="unavailable" @click="confirming = 'cleanup'">
          {{ loading === 'cleanup' ? actions.cleanup : '清理演示活动' }}
        </button>
      </div>
    </div>
    <div v-if="confirming" class="demo-confirm">
      <p>{{ confirming === 'end' ? '结束只停止本轮，不删除活动、名单或已记录的结果。' : '仅清理当前行绑定的演示活动。已清理后不能回看本轮。' }}</p>
      <div class="actions">
        <button type="button" class="btn outline" @click="confirming = ''">取消</button>
        <button type="button" class="btn" :class="confirming === 'cleanup' ? 'danger' : 'solid'"
                :disabled="unavailable" @click="run(confirming)">{{ confirming === 'end' ? '确认结束' : '确认清理' }}</button>
      </div>
    </div>
    <p v-if="problem" class="notice" role="alert">{{ problem }} 以下为上次读取的记录。</p>
    <div v-if="state" class="stage">
      <div class="evidence">
        <section class="capacity" aria-label="演示活动">
          <div class="headline">
            <h2>最后一个报名名额</h2>
            <span role="status" class="verdict" :class="phase">
              {{ actions[loading] || (ready && blocked ? '未满足开展条件' : phases[phase]) }}
            </span>
          </div>
          <p class="demo-activity">两位样例参与者同时争取同一条活动记录的最后一个名额。</p>
          <div v-if="before" class="delta">
            <div><span>报名人数</span><strong>{{ before.count }}/{{ before.capacity }}</strong>
              <template v-if="after"><Icon name="arrow" :size="24"/><strong>{{ after.count }}/{{ after.capacity }}</strong></template>
            </div>
            <div><span>剩余名额</span><strong>{{ before.capacity - before.count }}</strong>
              <template v-if="after"><Icon name="arrow" :size="24"/><strong>{{ after.capacity - after.count }}</strong></template>
            </div>
          </div>
          <p v-else class="intro">本行当前没有可用的报名起点，不能自动重置。</p>
          <p v-if="before && responded && !after" class="last-known">以上为提交前人数，尚未取得提交后的名单。</p>
        </section>

        <p class="notice" role="alert" v-if="state.error">{{ state.error }}</p>
        <div class="participants" aria-live="polite">
          <article v-for="(r, i) in state.racers" :key="i" class="participant" :class="resultClass(r)" :aria-label="r.name + '报名端'">
            <header><span class="avatar">{{ i ? '乙' : '甲' }}</span><h3>{{ r.name }}</h3><span class="side">报名端</span></header>
            <div class="feedback">
              <h2>
                <Icon v-if="success(r)" name="check" :size="23"/>
                {{ loading === 'race' ? '正在提交…' : ended && r.ms == null && r.code == null ? '未完成提交' : r.status }}
              </h2>
              <p v-if="success(r)">请记好活动时间和地点，按时参加活动。</p>
              <p v-else-if="r.full">报名人数已满，本次未获得名额。</p>
              <p v-else-if="r.reason">{{ r.reason }}</p>
              <p v-else>{{ ended ? '本轮没有收到报名结果。' : '提交后显示本人的报名反馈。' }}</p>
            </div>
            <div class="metrics">
              <span>业务状态 <b>{{ r.code ?? '—' }}</b></span>
              <span v-if="r.empty">已确认</span>
              <span>耗时 <b>{{ r.ms == null ? '—' : r.ms + ' ms' }}</b></span>
            </div>
          </article>
        </div>

        <section class="roster-box list-surface">
          <div class="roster-line">
            <h3><Icon name="people" :size="20"/>管理端 · {{ ended ? '结束前快照' : '名单回读' }}</h3>
            <button class="btn blue-outline" :disabled="unavailable || (!list && (!before || ended))" @click="showRoster">
              {{ loading === 'roster' ? '正在读取…' : rosterOpen ? '收起名单' : '核对报名名单' }}<Icon name="right" :size="15"/>
            </button>
          </div>
          <div class="roster-line people" v-if="list">
            <span v-for="(name, i) in list.names" :key="i" :class="{ winner: isWinner(name) }">
              {{ name }}<b v-if="isWinner(name)">新增</b>
            </span>
            <span class="summary">共 {{ list.total }} 人</span>
          </div>
          <div v-if="rosterOpen && list" class="roster-expanded">
            <p class="muted">已报名 {{ list.count }}/{{ list.capacity }}，剩余 {{ list.capacity - list.count }} 个名额</p>
            <table class="demo-names" aria-label="本行演示报名名单">
              <thead><tr><th scope="col">报名人</th><th scope="col">报名情况</th></tr></thead>
              <tbody><tr v-for="(name, i) in list.names" :key="i" :class="{ winner: isWinner(name) }">
                <td>{{ name }}</td><td>{{ isWinner(name) ? '新增 · 报名成功' : name === '已报名同学' ? '预先报名' : '请核对本轮记录' }}</td>
              </tr></tbody>
            </table>
            <button v-if="!ended" type="button" class="btn outline" :disabled="unavailable" @click="request('roster')">刷新名单</button>
          </div>
          <p v-if="!list && responded" class="muted">未取得本轮最终名单。{{ ended ? '本轮已结束。' : '可点击「报名名单」重新核对。' }}</p>
          <p v-else-if="!list" class="muted">同时提交后将自动核对本行最终名单。</p>
          <p v-if="state.passed != null" class="audit" :class="{ mismatch: !state.passed }">
            <Icon :name="state.passed ? 'check' : 'search'" :size="17"/>
            {{ state.passed ? '核验通过：一人成功，一人名额已满，报名人数与名单一致。' : '核验未通过，请查看响应和名单记录。' }}
          </p>
          <p v-if="state.cleanup" class="cleanup" :class="{ mismatch: !ended }">{{ state.cleanup }}</p>
        </section>
      </div>

      <section class="list-surface trace" aria-label="过程记录">
        <div class="trace-heading"><h2>过程记录</h2><span v-if="hasRound" class="round">本轮 #{{ number }}</span></div>
        <p class="muted">北京时间 · 选择已记录的步骤回看</p>
        <ol>
          <li v-for="(item, i) in history" :key="item.step">
            <button :disabled="!item.records.length" :aria-pressed="details?.step === item.step"
                    @click="selected = item.step">
              <span class="index">{{ i + 1 }}</span><b>{{ item.label }}</b>
              <time v-if="item.records.length">{{ time(item.records[0].at) }}</time>
              <span v-else>—</span>
            </button>
          </li>
        </ol>
        <div class="snapshot" v-if="details" aria-live="polite">
          <h3>{{ details.label }}</h3>
          <p v-for="(event, i) in details.records" :key="i">
            <time>{{ time(event.at) }}</time>{{ event.message }}
          </p>
        </div>
        <div v-else class="snapshot">
          <h3>如何演示</h3>
          <p>准备活动后，先在报名名单中确认只剩一个名额，再点击「同时提交」。</p>
        </div>
        <p class="caption">耗时为各自提交到服务返回的实际用时，不代表数据库锁等待时间。</p>
      </section>
    </div>

  </section>
</template>

<style scoped>
.bound-title { font-size:16px; overflow-wrap:anywhere }
.demo-confirm { padding:12px 14px; margin-bottom:12px; background:#fff7e8; border:1px solid #eed6b4; border-radius:8px }
.demo-confirm .actions { margin-top:9px; justify-content:flex-end }
.clear-demo { color:#a2293c }
.roster-expanded { margin-top:10px; border-top:1px solid var(--rule); padding-top:6px }
.roster-expanded .demo-names { margin:8px 0 }
.roster-expanded .btn { font-size:13px }
.demo { --teal:#04765c; --amber:#965108; font-variant-numeric:tabular-nums; overflow-wrap:anywhere }
.demo :is(.demo-top,.demo-title,.actions,.back,.sync,.headline,.delta,.delta div,.participant header,.metrics,
    .roster-line,.roster-box h3,.trace-heading,.audit,.trace button,.feedback h2) {
  display:flex; align-items:center; gap:10px
}
.demo :is(.demo-top,.headline,.roster-line,.trace-heading) { justify-content:space-between }
.demo-top { flex-wrap:wrap; padding:0 0 14px }
.demo-title h1 { border-left:1px solid var(--border); padding-left:16px; font-size:24px; line-height:1.15 }
.demo .back,.demo .sync { gap:4px; margin-right:6px; min-height:38px; color:var(--soft) }
.back:hover,.sync:hover { color:var(--blue) }
.isolated,.round,.verdict,.people span:not(.summary) {
  font-weight:600; border-radius:6px; padding:4px 9px; font-size:13px;
}
.isolated,.round { color:#2b53ad; background:#e6edff }
.notice { padding:12px 16px; color:#ab263e; background:#fff0f2; border:1px solid #f4cdd3; border-radius:10px }
.demo-top + .notice { margin-bottom:14px }
.stage { display:grid; grid-template-columns:minmax(0,2fr) minmax(300px,1fr); gap:16px; align-items:start }
.evidence { display:grid; gap:16px; min-width:0 }
.capacity {
  padding:18px 24px 20px; border-radius:14px; color:white; min-width:0;
  background:radial-gradient(ellipse 50% 180% at 110% 160%, #4779df 0 60%, transparent 61%),
             radial-gradient(ellipse 50% 165% at 110% 140%,#3565d5 0 75%,transparent 76%),
             linear-gradient(110deg,#173785,#2856c4)
}
.headline h2 { font-size:clamp(20px,2vw,26px); line-height:1.35 }
.verdict { background:#eaf0ff; color:#244b99; flex:none }
.verdict.passed { color:#075c45; background:#c9f6df }
.verdict.failed { color:#8f0c22; background:#ffeff0 }
.capacity .demo-activity { color:#dce8ff; margin-top:4px }
.capacity .intro { margin-top:16px; font-size:15px }
.capacity .last-known { margin-top:8px }
.demo .delta { gap:5%; margin-top:15px }
.delta div { line-height:1.15 }
.delta strong { font-size:clamp(23px,2.4vw,34px); letter-spacing:.01em; white-space:nowrap }
.delta span { color:#e5ecff; font-size:15px }
.delta svg { color:#b9d1ff }
.delta div + div { padding-left:5%; border-left:1px solid #ffffff54 }
.participants { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:16px }
.participant { --tone:var(--blue); --wash:#eff4ff; background:white; border:1px solid var(--border); border-radius:13px; overflow:hidden }
.participant.admitted { --tone:var(--teal); --wash:#e6f9f1; border-color:#a9dfca }
.participant.full { --tone:var(--amber); --wash:#fff3dd; border-color:#f0d5aa }
.participant.unexpected { --tone:#b32943; --wash:#ffedf0 }
.participant header { padding:15px 19px 0 }
.avatar,.index { width:30px; height:30px; display:grid; place-items:center; border-radius:50%; font-weight:700 }
.avatar { background:var(--wash); color:var(--tone) }
.side { margin-left:auto; color:var(--soft); font-size:13px }
.feedback { padding:12px 19px 16px; min-height:91px }
.feedback h2 { font-size:22px; color:var(--tone); line-height:1.45 }
.feedback p { color:#485d78; margin-top:4px; font-size:14px }
.demo .metrics { padding:11px 19px; gap:8px; background:var(--wash); color:var(--tone); font-size:13px }
.metrics b { font-size:15px; white-space:nowrap }
.metrics span:last-child,.summary { margin-left:auto }
.roster-box { padding:14px 20px 16px }
.demo h3 { font-size:16px }
.roster-box h3 svg { color:var(--blue) }
.roster-box .btn { padding:0 12px; gap:5px; height:35px }
.roster-box .people { margin-top:10px; justify-content:flex-start; flex-wrap:wrap }
.roster-box .muted { margin-top:8px }
.people span:not(.summary) { background:#eef3fc; font-size:14px }
.people span.winner { background:#e3f8f0; color:var(--teal) }
.winner { color:var(--teal); font-weight:bold }
.winner b { font-size:12px; border-left:1px solid #a4d8c8; padding-left:8px; margin-left:8px }
.summary,.cleanup,.caption { color:var(--soft); font-size:13px }
.roster-box .audit { gap:6px; margin-top:13px; padding-top:11px; border-top:1px solid var(--rule); color:var(--teal); font-weight:600 }
.roster-box .cleanup { margin-top:8px }
.roster-box .mismatch { color:#ae253d }
.demo-names { margin:16px 0; width:100%; border-collapse:collapse; text-align:left }
.demo-names :is(th,td) { padding:11px; border-bottom:1px solid var(--rule) }
.demo-names th { color:var(--soft); background:#f6f9ff }
.trace { padding:20px 22px; min-width:0 }
.trace h2 { font-size:19px }
.trace .muted { margin-top:3px }
.trace ol { list-style:none; margin:13px -8px; padding:0 }
.trace button { position:relative; width:100%; text-align:left; border-radius:8px; padding:8px; min-height:44px; gap:12px }
.trace button[aria-pressed=true],.trace button:hover:not(:disabled) { background:#edf3ff; color:var(--blue) }
.index { width:26px; height:26px; color:var(--blue); background:#e6eeff; font-size:13px }
.trace li:not(:last-child) .index::after { content:''; position:absolute; top:calc(50% + 14px); height:16px; width:1px; background:#dbe5f6 }
.trace button[aria-pressed=true] .index { color:white; background:var(--blue) }
.trace button:disabled { color:#66768e; opacity:1; cursor:default }
.trace button:disabled .index { color:#6e7e95; background:#f1f4f8 }
.trace button :last-child { margin-left:auto; color:var(--soft); font-size:13px }
.trace time { font-family:Consolas,monospace; white-space:nowrap }
.snapshot { padding:13px 15px; border-radius:9px; background:#f4f7fc }
.snapshot h3 { font-size:14px; color:#274985 }
.snapshot p { line-height:1.65; margin-top:4px }
.snapshot time { font-size:13px; color:var(--soft); margin-right:8px }
.trace .caption { margin-top:14px; line-height:1.65 }
@media(min-width:901px) and (max-height:760px) {
  .demo .demo-top { padding-block:16px }
  .demo .trace { padding-block:15px }
  .trace ol { margin-block:9px }
  .demo .trace button { min-height:38px; padding-block:6px }
  .trace li:not(:last-child) .index::after { height:10px }
  .trace .caption { margin-top:10px }
}
@media(max-width:1060px) {
  .stage { gap:14px; grid-template-columns:minmax(0,1fr) 302px }
  .participants,.evidence { gap:12px }
  .trace { padding:18px }
  .demo .metrics,.feedback,.participant header { padding-inline:13px }
  .demo .metrics { font-size:12px; gap:6px; flex-wrap:wrap }
  .metrics b { font-size:14px }
  .capacity { padding:18px }
}
@media(max-width:850px) {
  .stage { grid-template-columns:minmax(0,1fr) }
  .demo-top { padding:17px 0 }
  .trace { padding:18px 20px }
}
@media(max-width:640px) {
  .demo-title h1 { font-size:20px }
  .demo .actions { flex:1 1 100%; justify-content:flex-end; gap:7px }
  .demo .sync { margin-right:auto; font-size:13px }
  .demo .actions .btn { padding:0 11px; font-size:13px; gap:5px; height:36px }
  .demo .delta { gap:14px }
  .demo .delta div { flex-wrap:wrap; gap:6px }
  .delta div + div { padding-left:14px }
  .delta span { flex:1 1 100%; font-size:13px }
  .delta svg { width:19px }
  .demo .participants { gap:10px }
  .demo .participant header { gap:6px }
  .demo .participant header h3,.roster-box h3 { font-size:14px }
  .demo .feedback { min-height:101px }
  .feedback h2 { font-size:18px }
  .feedback p { font-size:13px }
  .demo .metrics span:nth-child(2) { display:none }
  .roster-box { padding-inline:13px }
}
@media(max-width:505px) {
  .demo .participants { grid-template-columns:minmax(0,1fr) }
  .demo .participant header { padding-top:10px }
  .demo .metrics,.demo .feedback { padding-block:8px; min-height:0 }
  .demo .metrics span:nth-child(2) { display:inline }
  .demo .actions .btn svg { display:none }
  .demo .capacity { padding:15px }
  .headline h2 { font-size:17px }
  .verdict,.round { font-size:12px; padding:4px 7px }
  .demo .roster-line { gap:6px }
  .demo .roster-line h3 { gap:4px }
  .demo .roster-line .btn { font-size:13px; padding:0 7px }
  .demo .people span { font-size:12px }
  .demo .people span:not(.summary) { padding:4px 6px }
  .demo .delta div { gap:5px }
  .demo .delta { gap:10px }
  .demo .delta strong { font-size:21px }
}
</style>
