import { createApp } from 'vue'
import App from './App.vue'
import ActivityDisplay from './ActivityDisplay.vue'
import PublicActivity from './PublicActivity.vue'
import PublicCheckin from './PublicCheckin.vue'
import './style.css'
import './activities.css'

const route = location.pathname.match(/^\/events\/([^/]+)(?:\/(register|display|checkin))?\/?$/)
const screen = location.pathname.match(/^\/activities\/(\d+)\/checkin\/display\/?$/)
if (screen) {
  createApp(ActivityDisplay, { checkinId: screen[1] }).mount('#app')
} else if (route?.[2] === 'checkin') {
  createApp(PublicCheckin, { code: route[1] }).mount('#app')
} else if (route) {
  const display = route[2] === 'display'
  const signup = display ? new URLSearchParams(location.search).get('entry') === 'register' : route[2] === 'register'
  createApp(display ? ActivityDisplay : PublicActivity, { code: route[1], signup }).mount('#app')
} else {
  createApp(App).mount('#app')
}
