import { createApp } from 'vue'
import App from './App.vue'
import ActivityDisplay from './ActivityDisplay.vue'
import PublicActivity from './PublicActivity.vue'
import './style.css'
import './activities.css'

const route = location.pathname.match(/^\/events\/([^/]+)(?:\/(register|display))?\/?$/)
if (route) {
  const display = route[2] === 'display'
  const signup = display ? new URLSearchParams(location.search).get('entry') === 'register' : route[2] === 'register'
  createApp(display ? ActivityDisplay : PublicActivity, { code: route[1], signup }).mount('#app')
} else {
  createApp(App).mount('#app')
}
