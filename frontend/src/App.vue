<script setup>
import { ref, onMounted, onUnmounted } from 'vue'
import Workspace from './Workspace.vue'
import { currentAdmin, login, logout, UserMessage } from './auth.js'

const admin = ref(null)
const username = ref('')
const password = ref('')
const visible = ref(false)
const changed = ref(false)
const busy = ref(false)
const loading = ref(true)
const error = ref('')

async function perform(task) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await task()
  } catch (e) {
    error.value = e instanceof UserMessage ? e.message : '暂时无法完成操作，请稍后重试'
  } finally {
    busy.value = false
    loading.value = false
  }
}

function passwordChanged() {
  window.dispatchEvent(new Event('admin-signed-out'))
  username.value = admin.value.username
  admin.value = null
  changed.value = true
  error.value = ''
}

function signIn() {
  changed.value = false
  perform(async () => {
    if (!username.value.trim() || !password.value) throw new UserMessage('请输入账号和密码')
    admin.value = await login(username.value.trim(), password.value)
    password.value = ''
    visible.value = false
  })
}

function signOut() {
  perform(async () => {
    await logout()
    window.dispatchEvent(new Event('admin-signed-out'))
    admin.value = null
    username.value = ''
  })
}

function refresh() {
  if (!loading.value && !admin.value) return
  perform(async () => {
    const account = await currentAdmin()
    if (admin.value && !account) window.dispatchEvent(new Event('admin-signed-out'))
    admin.value = account
  })
}

function expired() {
  admin.value = null
  error.value = '登录已过期，请重新登录'
}

onMounted(() => {
  window.addEventListener('session-expired', expired)
  refresh()
  window.addEventListener('focus', refresh)
})
onUnmounted(() => {
  window.removeEventListener('focus', refresh)
  window.removeEventListener('session-expired', expired)
})
</script>

<template>
  <Workspace v-if="admin" :admin="admin" :sign-out-error="error" :busy="busy" @logout="signOut" @password-changed="passwordChanged" />
  <main v-else class="login">
    <aside>
      <header>
        <svg viewBox="0 0 40 40" width="38" fill="none" stroke="currentColor" stroke-width="2.5" aria-hidden="true">
          <path d="M3 12 20 4l17 8-17 8zM3 20l17 8 17-8M3 28l17 8 17-8"/>
        </svg>
        高校学生活动管理系统
      </header>
      <div class="hero">
        <small>CAMPUS ACTIVITIES</small>
        <h1>让每一次相聚<br>都有序发生。</h1>
      </div>
      <img src="/campus.svg" alt="">
    </aside>
    <section>
      <div v-if="loading" role="status">正在检查登录状态…</div>
      <form v-else class="panel" @submit.prevent="signIn">
        <small>ADMIN LOGIN</small>
        <h2>管理员登录</h2>
        <p v-if="changed" role="status">密码已修改，请使用新密码登录</p>
        <p v-else>使用管理员账号进入活动管理后台</p>
        <label for="username">管理员账号</label>
        <input id="username" v-model="username" autocomplete="username" placeholder="请输入账号" required maxlength="50">
        <label for="password">密码</label>
        <div class="field">
          <input id="password" v-model="password" :type="visible ? 'text' : 'password'" autocomplete="current-password" placeholder="请输入密码" required>
          <button type="button" :aria-label="visible ? '隐藏密码' : '显示密码'" @click="visible = !visible">
            <svg width="21" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">
              <path d="M2 12Q12 -3 22 12Q12 27 2 12Z"/><circle cx="12" cy="12" r="3"/>
              <path v-if="visible" d="M3 3L21 21"/>
            </svg>
          </button>
        </div>
        <p role="alert">{{ error }}</p>
        <button class="primary" :disabled="busy">{{ busy ? '登录中…' : '登录' }} <span>→</span></button>
        <footer>活动参与者无需登录，可通过活动链接或二维码报名。</footer>
      </form>
    </section>
  </main>
</template>
