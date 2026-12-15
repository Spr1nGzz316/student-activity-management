<script setup>
import { nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { loadMap, searchPlaces, toBrowser, toMap, validPoint } from './checkinMap.js'
import Icon from './Icon.vue'

const props = defineProps({
  latitude: [Number, String], longitude: [Number, String], radius: [Number, String], disabled: Boolean, open: Boolean
})
const emit = defineEmits(['update:open', 'choose', 'choosing'])
const holder = ref(null)
const available = ref(false)
const ready = ref(false)
const loading = ref(false)
const message = ref('')
const query = ref('')
const results = shallowRef([])
const searching = ref(false)
const selecting = ref(false)
let sdk, map, marker, circle, drawTimer, readyTimer, revision = 0, searchId = 0
const point = () => ({ latitude: props.latitude, longitude: props.longitude })

onMounted(async () => {
  // 只有本地管理员主动展开地图，才加载第三方 SDK。
  try {
    const response = await fetch('/__checkin-map/config', {
      method: 'HEAD', cache: 'no-store', signal: AbortSignal.timeout(4000)
    })
    available.value = response.status === 200
  } catch { /* 未配置地图时照常使用定位和手动输入 */ }
})

// 查看记录会卸载地图；返回后仅根据父组件的草稿重画，不触发表单提交。
watch([available, () => props.open], ([enabled, open]) => {
  if (enabled && open) start()
  else dispose()
})
onBeforeUnmount(dispose)
function dispose() {
  revision++
  resetSearch()
  clearTimeout(drawTimer)
  clearTimeout(readyTimer)
  map?.destroy()
  map = marker = circle = null
  loading.value = ready.value = false
  if (selecting.value) emit('choosing', false)
  selecting.value = false
}
async function start() {
  const id = ++revision
  loading.value = true
  message.value = '正在加载地图…'
  await nextTick()
  if (!holder.value || id !== revision) return
  try {
    sdk = await loadMap()
    if (!holder.value || id !== revision) return
    // 只设置初始视野，不把地图默认中心或 IP 所在城市填入签到地点。
    map = new sdk.Map(holder.value, { zoom: 4, center: [104, 35], viewMode: '2D', resizeEnable: true })
    map.on('click', event => select(event.lnglat, '地图选点'))
    readyTimer = setTimeout(() => {
      if (id === revision) unavailable()
    }, 10000)
    map.on('complete', () => {
      if (id !== revision || ready.value) return
      clearTimeout(readyTimer)
      loading.value = false
      ready.value = true
      message.value = ''
      draw()
    })
  } catch {
    if (id === revision) unavailable()
  }
}
function unavailable() {
  dispose()
  message.value = '地图暂时无法加载，请使用当前位置或手动输入坐标。'
}

function radiusChanged() {
  if (!map || !circle) return
  if (Number.isInteger(props.radius) && props.radius > 0 && props.radius <= 2147483647) {
    circle.setRadius(props.radius)
    circle.show()
    map.setFitView([circle], true, [24, 24, 24, 24], 18)
  } else circle.hide()
}
function render(position) {
  const center = [position.getLng(), position.getLat()]
  if (!marker) {
    marker = new sdk.Marker({ position: center, bubble: true })
    circle = new sdk.Circle({ center, radius: 1, strokeColor: '#2455d5', fillColor: '#4276ff', fillOpacity: .15,
      strokeWeight: 2, bubble: true })
    map.add([circle, marker])
  } else {
    marker.setPosition(center)
    circle.setCenter(center)
    marker.show()
  }
  radiusChanged()
}
watch(() => props.radius, radiusChanged)
watch([() => props.latitude, () => props.longitude], () => {
  if (!ready.value || !map || selecting.value) return
  revision++
  clearTimeout(drawTimer)
  if (marker) map.remove([marker, circle])
  marker = circle = null
  message.value = ''
  drawTimer = setTimeout(draw, 400)
})
async function draw() {
  const id = ++revision
  if (!map || !validPoint(point())) return
  try {
    const position = await toMap(sdk, point())
    if (id === revision && map) render(position)
  } catch {
    if (id === revision) message.value = '地图上暂时无法标出该地点，原坐标已保留。'
  }
}
async function select(position, name) {
  if (props.disabled || selecting.value || !ready.value) return
  clearTimeout(drawTimer)
  const id = ++revision
  selecting.value = true
  emit('choosing', true)
  resetSearch()
  message.value = '正在确认选点…'
  try {
    const center = await toBrowser(sdk, position, () => id !== revision)
    if (id !== revision || !map) return
    render(position)
    emit('choose', center, name)
    message.value = ''
    await nextTick()
  } catch {
    if (id === revision) message.value = '未能确认该地点，原位置未更改。请重新选点或使用当前位置。'
  } finally {
    if (id === revision) {
      selecting.value = false
      emit('choosing', false)
    }
  }
}
function resetSearch() {
  searchId++
  searching.value = false
  results.value = []
}
async function search() {
  if (!query.value.trim() || !ready.value || selecting.value || props.disabled || searching.value) return
  resetSearch()
  const id = searchId
  searching.value = true
  message.value = ''
  try {
    const places = await searchPlaces(sdk, query.value.trim())
    if (id !== searchId) return
    results.value = places
    if (!places.length) message.value = '未找到地点，请补充城市或校区名称。'
  } catch {
    if (id === searchId) message.value = '暂时无法搜索，请直接在地图上选点。'
  } finally {
    if (id === searchId) searching.value = false
  }
}
</script>

<template>
  <div v-if="available" class="span2 map-picker">
    <button type="button" class="toggle-map" :aria-expanded="open" @click="emit('update:open', !open)">
      {{ open ? '收起地图' : '地图选点' }}
    </button>
    <template v-if="open">
      <div v-if="ready" class="search-line">
        <input type="search" v-model="query" aria-label="搜索签到地点" placeholder="输入城市、校区或建筑名"
               maxlength="80" @input="resetSearch" @keydown.enter.prevent="!$event.isComposing && search()" />
        <button type="button" class="btn outline" @click="search" :disabled="searching || selecting || disabled || !query.trim()">
          <Icon name="search" :size="15"/>{{ searching ? '搜索中…' : '搜索' }}
        </button>
      </div>
      <div v-if="results.length" class="places" aria-label="候选地点">
        <button v-for="(poi,i) in results" :key="i" type="button" :disabled="selecting || disabled"
                @click="select(poi.location, poi.name)">
          <strong>{{ poi.name }}</strong> <span>{{ poi.address }}</span>
        </button>
      </div>
      <p v-if="message" role="status" class="muted">{{ message }}</p>
      <div ref="holder" v-show="loading || ready" class="map-canvas" aria-label="签到地点地图"></div>
      <p v-if="ready" class="muted">点击地图设置中心，修改上方签到半径可调整蓝色范围。保存后生效。</p>
    </template>
  </div>
</template>

<style scoped>
.map-picker { min-width:0 }
.toggle-map { color:var(--blue); font-weight:500 }
.search-line { display:flex; gap:8px; margin-top:10px }
.places { max-height:160px; overflow:auto; border:1px solid var(--rule); border-radius:8px; margin-top:5px }
.places button { display:block; width:100%; text-align:left; padding:8px 12px; overflow-wrap:anywhere }
.places button:hover { background:#eff4ff }
.places span { color:var(--soft); font-size:13px }
.map-canvas { height:clamp(220px,36vh,310px); border-radius:9px; margin-top:10px; background:#edf3fa }
</style>
