<script setup>
import { ref } from 'vue'
import Sheet from './Sheet.vue'
import { changePassword, UserMessage } from './auth.js'

defineProps({ username: String })
const emit = defineEmits(['close', 'changed'])
const current = ref('')
const next = ref('')
const repeat = ref('')
const busy = ref(false)
const error = ref('')

async function save() {
  if (busy.value) return
  error.value = ''
  if (!next.value.trim() || [...next.value].length < 12 || new TextEncoder().encode(next.value).length > 72)
    return error.value = '新密码至少 12 个字符，最多 72 个字节'
  if (next.value !== repeat.value) return error.value = '两次输入的新密码不一致'
  if (next.value === current.value) return error.value = '新密码不能与当前密码相同'
  busy.value = true
  try {
    await changePassword(current.value, next.value)
    emit('changed')
  } catch (e) {
    error.value = e instanceof UserMessage ? e.message : '未能确认修改结果，请重新登录核对'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Sheet title="修改密码" :busy="busy" @close="emit('close')">
    <form id="change-password" class="sheet-body" @submit.prevent="save">
      <input type="hidden" name="username" :value="username" autocomplete="username">
      <label>当前密码<input v-model="current" type="password" autocomplete="current-password" required autofocus :disabled="busy"></label>
      <label>新密码<input v-model="next" type="password" autocomplete="new-password" placeholder="至少 12 个字符" required :disabled="busy"></label>
      <label>确认新密码<input v-model="repeat" type="password" autocomplete="new-password" required :disabled="busy"></label>
      <p class="muted">修改后，所有设备都需要使用新密码重新登录。</p>
      <p role="alert" v-if="error">{{ error }}</p>
    </form>
    <div class="sheet-foot">
      <button type="button" class="btn outline" :disabled="busy" @click="emit('close')">取消</button>
      <button class="btn solid" form="change-password" :disabled="busy">{{ busy ? '正在保存…' : '确认修改' }}</button>
    </div>
  </Sheet>
</template>

<style scoped>
#change-password label + label { margin-top:16px }
</style>
