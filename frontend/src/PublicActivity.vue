<script setup>
import { ref } from 'vue'
import { QrcodeSvg } from 'qrcode.vue'
import Icon from './Icon.vue'
import { usePublicActivity } from './usePublicActivity.js'
import { describe, dateTime, period, publicApi, posterUrl, signupUrl, register } from './activities.js'

const props = defineProps({ code: String, signup: Boolean })
const submitted = ref(false)
const saving = ref(false)
const message = ref('')
const name = ref('')
const phone = ref('')
const college = ref('')
const { activity: a, detail, loading, failure, retry, closedReason, stale, load } =
  usePublicActivity(props.code, {
    title: props.signup ? '活动报名 · ' : '',
    paused: () => submitted.value || saving.value
  })
async function submit() {
  if (saving.value || submitted.value) return
  message.value = ''
  const mobile = phone.value.replace(/[\s-]/g, '')
  if (!name.value.trim() || !college.value.trim()) {
    message.value = '请填写姓名和学院'
    return
  }
  if (!/^1[3-9]\d{9}$/.test(mobile)) {
    message.value = '请输入正确的 11 位手机号'
    return
  }
  saving.value = true
  try {
    await register(props.code, { name: name.value.trim(), phone: mobile, college: college.value.trim() })
    submitted.value = true
    name.value = phone.value = college.value = ''
  } catch (e) {
    message.value = describe(e)
    if ([404, 409, 410].includes(e.status)) await load()
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <main class="event-view">
    <div v-if="loading || failure" class="gate" role="status">
      <Icon name="calendar" :size="42"/>
      <h1>{{ loading ? '正在获取活动信息…' : failure }}</h1>
      <button class="btn outline" v-if="failure && retry" @click="load()">重新加载</button>
    </div>
    <article v-else class="poster" :class="{ compact: signup }">
      <div class="poster-top">
        <img v-if="!signup" src="/campus.svg" alt="">
        <div class="poster-brand"><Icon name="logo" :size="24"/>高校学生活动管理系统</div>
        <div class="poster-tag">{{ a.typeName }}<span v-if="signup"> · 活动报名</span></div>
        <h1>{{ a.name }}</h1>
      </div>
      <div class="poster-body">
        <p v-if="stale && !submitted" class="refresh-warning" role="status">暂时无法更新活动信息，<button @click="load()">重新加载</button></p>
        <div class="poster-info">
          <div><Icon name="calendar"/><span>{{ period(a) }}</span></div>
          <div><Icon name="pin"/><span>{{ a.location }}</span></div>
          <template v-if="!submitted">
            <div><Icon name="clock"/><span>报名截止于 {{ dateTime(a.registrationDeadline) }}</span></div>
            <div><Icon name="people"/><span>已报名 {{ a.registeredCount }} / {{ a.capacity }} 人<template v-if="!closedReason">，剩余 {{ a.capacity - a.registeredCount }} 个名额</template></span></div>
          </template>
        </div>

        <template v-if="!signup">
          <h2>活动简介</h2>
          <p class="preserve">{{ a.description }}</p>
          <div class="resources" v-if="a.liveUrl || detail.attachments.length">
            <a v-if="a.liveUrl" class="download" :href="a.liveUrl" target="_blank" rel="noopener noreferrer"><Icon name="link"/>观看直播</a>
            <a v-for="f in detail.attachments" :key="f.id" class="download" :href="publicApi(code)+'/attachments/'+f.id">
              <Icon name="file"/>{{ f.name }}
            </a>
          </div>
          <div class="enroll">
            <div>
              <h2>{{ closedReason || '参加这场活动' }}</h2>
              <template v-if="!closedReason">
                <p>扫码或点击按钮填写报名信息</p>
                <a class="btn solid" :href="signupUrl(a)">立即报名<Icon name="arrow"/></a>
              </template>
            </div>
            <QrcodeSvg v-if="!closedReason" :value="signupUrl(a)" :margin="4" level="M" :size="148" aria-label="报名二维码"/>
          </div>
        </template>
        <template v-else>
          <div v-if="submitted" class="success" role="status">
            <Icon name="check" :size="30"/><h2>报名成功</h2>
            <p>请记好活动时间和地点，按时参加活动。</p>
          </div>
          <div v-else-if="closedReason" class="success" role="status">
            <h2>{{ closedReason }}</h2>
            <p v-if="message && message !== closedReason">{{ message }}</p>
          </div>
          <form v-else class="signup-form" @submit.prevent="submit">
            <h2>填写报名信息</h2>
            <label>姓名<input name="name" required maxlength="50" autocomplete="name" v-model="name" placeholder="请输入姓名"></label>
            <label>手机号<input name="phone" type="tel" inputmode="tel" required maxlength="20" autocomplete="tel" v-model="phone" placeholder="请输入 11 位手机号"></label>
            <label>学院<input name="college" required maxlength="100" autocomplete="organization" v-model="college" placeholder="请输入所在学院"></label>
            <p class="muted">同一手机号限报一次，用于核对报名信息。</p>
            <p v-if="message" class="form-feedback" role="alert">{{ message }}</p>
            <button class="btn solid" type="submit" :disabled="saving">{{ saving ? '正在提交…' : '提交报名' }}</button>
          </form>
          <a class="return-link" :href="posterUrl(a)">返回活动详情</a>
        </template>
      </div>
    </article>
  </main>
</template>
