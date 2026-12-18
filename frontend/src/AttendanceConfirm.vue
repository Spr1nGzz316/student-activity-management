<script setup>
import { computed, onMounted, ref } from 'vue'

const props = defineProps({ target: { type: Object, required: true }, busy: Boolean })
const emit = defineEmits(['cancel', 'confirm'])
const dialog = ref(null)
const choice = ref(props.target.action)
const labels = {
  MANUAL_CHECKIN: '手动签到', REVOKE: '撤销签到',
  REVOKE_AND_BLOCK: '撤销并禁止自主签到', RESTORE_SELF_CHECKIN: '恢复自主签到'
}
const detail = computed(() => {
  if (choice.value === 'MANUAL_CHECKIN') return '将以服务器当前时间记为管理员签到。' +
    (props.target.blocked ? '本场自主签到限制保留。' : '')
  if (choice.value === 'REVOKE_AND_BLOCK') return '将恢复为未签到，并禁止其在本场活动自主扫码。此后只能由管理员为其签到。'
  if (choice.value === 'RESTORE_SELF_CHECKIN') return '仅解除本场自主签到限制，不更改当前签到状态或签到人数。重新扫码仍须满足原时段与位置要求。'
  return props.target.blocked ? '将恢复为未签到，并同时恢复本场自主签到权限。' : '将恢复为未签到，参与者可在正常签到时段内重新扫码。'
})
onMounted(() => dialog.value.showModal())
</script>
<template>
  <dialog ref="dialog" class="attendance-confirm" aria-labelledby="attendance-confirm-title"
          @cancel.prevent="!busy && emit('cancel')">
    <h3 id="attendance-confirm-title">{{ labels[target.action] }}</h3>
    <dl>
      <dt>活动</dt><dd>{{ target.activityName }}</dd>
      <dt>报名人</dt><dd>{{ target.name }}（报名编号 #{{ target.id }}）</dd>
      <dt>学院</dt><dd>{{ target.college }}</dd>
      <dt>手机号</dt><dd>{{ target.maskedPhone }}</dd>
    </dl>
    <fieldset v-if="target.action === 'REVOKE'" :disabled="busy">
      <legend>选择撤销方式</legend>
      <label><input v-model="choice" type="radio" value="REVOKE">普通撤销（允许自主签到）</label>
      <label><input v-model="choice" type="radio" value="REVOKE_AND_BLOCK">撤销并禁止本场自主签到</label>
    </fieldset>
    <p role="status">{{ detail }}</p>
    <div class="confirm-actions">
      <button type="button" class="btn outline" autofocus :disabled="busy" @click="emit('cancel')">取消</button>
      <button type="button" class="btn solid" :disabled="busy" @click="emit('confirm', choice)">
        {{ busy ? '正在提交…' : '确认' + labels[choice] }}
      </button>
    </div>
  </dialog>
</template>
<style scoped>
.attendance-confirm { color:var(--ink); border:1px solid var(--rule); border-radius:15px; padding:22px; width:min(420px,calc(100vw - 32px)); max-height:85dvh; overflow:auto; box-sizing:border-box; box-shadow:0 12px 50px #182f522e }
.attendance-confirm::backdrop { background:#182a454d }
h3 { margin:0 0 16px }
dl { display:grid; grid-template-columns:auto 1fr; gap:6px 14px; font-size:14px }
dt { color:var(--soft) }
dd { margin:0; overflow-wrap:anywhere }
fieldset { margin:14px 0; padding:8px 12px; border:1px solid var(--rule); border-radius:8px }
legend { font-size:13px; padding:0 4px }
 .attendance-confirm label { display:flex; flex-direction:row; font-weight:400; align-items:center; gap:8px; padding:7px 0; cursor:pointer }
input[type=radio] { width:16px; height:16px; flex:none; margin:0 }
p { font-size:14px; line-height:1.6 }
.confirm-actions { display:flex; flex-wrap:wrap; gap:8px; justify-content:flex-end }
</style>
