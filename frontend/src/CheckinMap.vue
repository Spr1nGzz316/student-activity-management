<script setup>
import { nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { checkMapAccess, loadMap, MapProblem, mapProblemKind, mapProblemText, revokeMapAccess,
  searchPlaces, toBrowser, toMap, validPoint } from './checkinMap.js'
import Icon from './Icon.vue'

const props = defineProps({
  latitude: [Number, String], longitude: [Number, String], radius: [Number, String],
  disabled: Boolean, open: Boolean
})
const emit = defineEmits(['update:open', 'choose', 'choosing'])
const holder = ref(null)
const mode = ref('checking')
const status = ref('')
const query = ref('')
const results = shallowRef([])
const searching = ref(false)
const selecting = ref(false)
const lookupMessage = ref('')
const mapMessage = ref('')
const mapLoading = ref(false)
const mapReady = ref(false)
let mounted = false, runtime, boot, access, openJob, lookup, pick, drawing, poll, drawTimer
let lastProjection, networkOffline = false
const browserPoint = () => ({ latitude: props.latitude, longitude: props.longitude })
const interactive = () => mounted && !document.hidden && !networkOffline && !props.disabled

function cancelTask(job) { job?.controller.abort() }
function armPoll() {
  clearTimeout(poll)
  if (mounted && !document.hidden && !networkOffline && (runtime || props.open))
    poll = setTimeout(() => { void inspect().catch(() => {}) }, 45000)
}
function clearLookup(clearText = false) {
  cancelTask(lookup)
  lookup = undefined
  searching.value = false
  results.value = []
  if (clearText) lookupMessage.value = ''
}
function cancelSelection() {
  cancelTask(pick)
  pick = undefined
  selecting.value = false
  emit('choosing', false)
}
function clearVisual(close = true) {
  cancelTask(openJob)
  openJob = undefined
  cancelTask(drawing)
  drawing = undefined
  clearTimeout(drawTimer)
  if (close && runtime) void runtime.request('close', {}, undefined, 2000).catch(() => {})
  mapReady.value = mapLoading.value = false
}
function forgetRuntime() {
  clearVisual(false)
  cancelTask(boot)
  boot = undefined
  const old = runtime
  runtime = undefined
  old?.destroy()
  lastProjection = undefined
}
function loseAccess(error) {
  revokeMapAccess()
  forgetRuntime()
  clearLookup(true)
  cancelSelection()
  clearTimeout(poll)
  const kind = mapProblemKind(error)
  mode.value = ['off', 'auth'].includes(kind) ? 'off' : 'error'
  status.value = mapProblemText(error)
}
function inspect() {
  if (!mounted || document.hidden || networkOffline) return Promise.reject(new MapProblem('network'))
  if (access) return access.promise
  clearTimeout(poll)
  const job = { controller: new AbortController() }
  access = job
  job.promise = checkMapAccess(job.controller.signal).then(proof => {
    if (access !== job || job.controller.signal.aborted) throw new MapProblem('canceled')
    if (runtime && runtime.generation !== proof.generation) forgetRuntime()
    mode.value = 'ready'
    status.value = ''
    return proof
  }).catch(error => {
    if (access === job && !job.controller.signal.aborted) loseAccess(error)
    throw error
  }).finally(() => {
    if (access === job) {
      access = undefined
      armPoll()
    }
  })
  return job.promise
}
function loadRuntime() {
  if (boot) return boot.promise
  const job = { controller: new AbortController() }
  boot = job
  job.promise = inspect().then(proof => {
    if (!mounted || boot !== job || job.controller.signal.aborted) throw new MapProblem('canceled')
    if (runtime?.generation === proof.generation) return runtime
    return loadMap(proof, job.controller.signal, {
      holder: holder.value,
      onPoint(p) { if (props.open && mapReady.value && interactive()) void select(p, '地图选点') },
      onRevoked(old) {
        if (runtime !== old) return
        runtime = undefined
        lastProjection = undefined
        clearVisual(false)
      }
    })
  }).then(loaded => {
    if (!mounted || boot !== job || job.controller.signal.aborted) {
      if (loaded !== runtime) loaded.destroy()
      throw new MapProblem('canceled')
    }
    runtime = loaded
    return loaded
  }).finally(() => {
    if (boot === job) boot = undefined
    armPoll()
  })
  return job.promise
}

function reportServiceError(error) {
  if (['off', 'auth', 'changed'].includes(mapProblemKind(error))) loseAccess(error)
  return mapProblemText(error)
}
async function showMap() {
  if (!interactive() || !props.open || openJob || mapReady.value) return
  const job = { controller: new AbortController() }
  openJob = job
  mapLoading.value = true
  mapMessage.value = '正在加载地图…'
  try {
    const sdk = await loadRuntime()
    await nextTick()
    if (openJob !== job || !props.open) return
    await sdk.request('open', {}, job.controller.signal, 11500)
    if (openJob !== job || !props.open) return
    mapReady.value = true
    mapMessage.value = ''
    queueDraw(0)
  } catch (error) {
    if (openJob === job && !job.controller.signal.aborted) {
      mapMessage.value = mapProblemKind(error) === 'timeout' && runtime ?
        '底图加载超时，仍可搜索地点、定位或手动输入。' : reportServiceError(error)
      if (runtime) void runtime.request('close', {}, undefined, 2000).catch(() => {})
    }
  } finally {
    if (openJob === job) {
      openJob = undefined
      mapLoading.value = false
    }
  }
}
watch(() => props.open, open => {
  if (open) void showMap()
  else { clearVisual(); mapMessage.value = '' }
})
function queueDraw(delay = 170) {
  cancelTask(drawing)
  clearTimeout(drawTimer)
  drawing = undefined
  if (props.open && mapReady.value && runtime && !document.hidden) drawTimer = setTimeout(draw, delay)
}
async function draw() {
  if (!props.open || !runtime || !mapReady.value || document.hidden) return
  const job = { controller: new AbortController() }
  drawing = job
  const requested = browserPoint()
  const radius = Number.isInteger(props.radius) && props.radius > 0 && props.radius <= 2147483647 ? props.radius : 0
  const sdk = runtime
  try {
    if (!validPoint(requested)) {
      await sdk.request('reset', {}, job.controller.signal)
      return
    }
    const same = lastProjection && lastProjection.browser.latitude === requested.latitude &&
      lastProjection.browser.longitude === requested.longitude
    const projected = same ? lastProjection.point : await toMap(sdk, requested, job.controller.signal)
    if (drawing !== job || !mapReady.value) return
    lastProjection = { point: projected, browser: requested }
    await sdk.request('draw', { point: projected, radius }, job.controller.signal)
    if (drawing === job) mapMessage.value = ''
  } catch (error) {
    if (drawing === job && !job.controller.signal.aborted) {
      if (['off', 'auth', 'changed'].includes(mapProblemKind(error))) loseAccess(error)
      else mapMessage.value = '地图暂时无法标出此地点，表单中的坐标已保留。'
    }
  } finally {
    if (drawing === job) drawing = undefined
  }
}
watch([() => props.latitude, () => props.longitude, () => props.radius], () => queueDraw())
async function select(p, label) {
  if (!interactive() || selecting.value || !validPoint(p)) return
  const job = { controller: new AbortController() }
  pick = job
  selecting.value = true
  emit('choosing', true)
  lookupMessage.value = '正在确认选点…'
  clearTimeout(drawTimer)
  cancelTask(drawing)
  drawing = undefined
  try {
    const sdk = await loadRuntime()
    if (pick !== job) return
    const point = await toBrowser(sdk, p, () => pick !== job, job.controller.signal)
    if (pick !== job || job.controller.signal.aborted) return
    lastProjection = { point: p, browser: point }
    // 回投确认即可选择。底图失败不影响表单提交或已选坐标。
    emit('choose', point, label)
    clearLookup()
    lookupMessage.value = ''
    await nextTick()
    queueDraw(0)
  } catch (error) {
    if (pick === job && !job.controller.signal.aborted) {
      lookupMessage.value = ['off', 'auth', 'changed', 'limit', 'blocked'].includes(mapProblemKind(error)) ?
        reportServiceError(error) : '未能确认该地点的坐标，原位置未更改。可重试、定位或手动输入。'
    }
  } finally {
    if (pick === job) cancelSelection()
  }
}
async function search() {
  const text = query.value.trim()
  if (!text || !interactive() || selecting.value) return
  clearLookup(true)
  const job = { controller: new AbortController() }
  lookup = job
  searching.value = true
  try {
    const sdk = await loadRuntime()
    if (lookup !== job) return
    const matches = await searchPlaces(sdk, text, job.controller.signal)
    if (lookup !== job) return
    results.value = matches
    if (!matches.length) lookupMessage.value = '未找到地点，请补充城市或校区名称。'
  } catch (error) {
    if (lookup === job && !job.controller.signal.aborted) lookupMessage.value = reportServiceError(error)
  } finally {
    if (lookup === job) { lookup = undefined; searching.value = false }
  }
}
function retry() {
  if (props.open) void showMap()
  else void inspect().catch(() => {})
}
function wake() {
  if (document.hidden) return
  networkOffline = !navigator.onLine
  if (networkOffline) return
  void inspect().then(() => { if (props.open && !mapReady.value) void showMap() }).catch(() => {})
}
function sleepOrWake() {
  if (document.hidden) {
    clearTimeout(poll)
    clearLookup(true)
    cancelSelection()
    clearVisual()
  } else wake()
}
function offline() {
  networkOffline = true
  cancelTask(access)
  access = undefined
  loseAccess(new MapProblem('network'))
}
function signedOut() {
  cancelTask(access)
  access = undefined
  loseAccess(new MapProblem('auth'))
}
onMounted(() => {
  mounted = true
  // 链接恢复或探测失败后都有可见入口，不依赖切到别的窗口。
  window.addEventListener('focus', wake)
  window.addEventListener('pageshow', wake)
  window.addEventListener('online', wake)
  window.addEventListener('offline', offline)
  window.addEventListener('admin-signed-out', signedOut)
  window.addEventListener('session-expired', signedOut)
  document.addEventListener('visibilitychange', sleepOrWake)
  wake()
})
onBeforeUnmount(() => {
  mounted = false
  clearTimeout(poll)
  cancelTask(access)
  forgetRuntime()
  clearLookup(true)
  cancelSelection()
  window.removeEventListener('focus', wake)
  window.removeEventListener('pageshow', wake)
  window.removeEventListener('online', wake)
  window.removeEventListener('offline', offline)
  window.removeEventListener('admin-signed-out', signedOut)
  window.removeEventListener('session-expired', signedOut)
  document.removeEventListener('visibilitychange', sleepOrWake)
})
</script>

<template>
  <div class="span2 map-picker" v-show="mode !== 'off'">
    <div v-if="mode === 'ready'" class="location-tools">
      <div class="search-line">
        <input type="search" v-model="query" aria-label="搜索签到地点" placeholder="输入学校、校区、楼名或地址"
               maxlength="80" :disabled="disabled || selecting" @input="clearLookup(true)"
               @keydown.enter.prevent="!$event.isComposing && search()" />
        <button type="button" class="btn outline" @click="search" :disabled="disabled || selecting || !query.trim()">
          <Icon name="search" :size="15"/>{{ searching ? '搜索中…' : '搜索地点' }}
        </button>
      </div>
      <button type="button" class="btn outline toggle-map" :aria-expanded="open" :disabled="disabled || selecting"
              @click="emit('update:open', !open)">{{ open ? '收起地图' : '地图选点' }}</button>
    </div>
    <p v-if="mode === 'checking'" role="status" class="muted">正在确认地点服务…</p>
    <div v-else-if="mode === 'error'" class="map-notice">
      <p role="status" class="muted">{{ status }}</p>
      <button type="button" class="btn outline" @click="retry">重试地点服务</button>
    </div>
    <div v-if="results.length" class="places" aria-label="候选地点">
      <button v-for="(poi,i) in results" :key="i" type="button" :disabled="selecting || disabled"
              @click="select(poi.location, poi.name)">
        <strong>{{ poi.name }}</strong> <span>{{ poi.address }}</span>
      </button>
    </div>
    <p v-if="lookupMessage" role="status" class="muted">{{ lookupMessage }}</p>
    <p v-if="open && mode === 'ready' && mapMessage" role="status" class="muted">{{ mapMessage }}</p>
    <button v-if="open && mode === 'ready' && !mapLoading && !mapReady"
            type="button" class="btn outline" @click="retry">重试地图</button>
    <div ref="holder" v-show="open && (mapLoading || mapReady)" class="map-canvas" aria-label="签到地点地图"></div>
    <p v-if="open && mapReady" class="muted">在地图上点选或微调位置。修改签到半径可调整范围；保存后生效。</p>
  </div>
</template>

<style scoped>
.map-picker { min-width:0 }
.location-tools { display:flex; align-items:stretch; flex-wrap:wrap; gap:8px }
.search-line { display:flex; gap:8px; flex:1 1 250px; min-width:0 }
.search-line input { min-width:0; flex:1 1 auto }
.toggle-map { color:var(--blue); font-weight:500 }
.map-notice { margin-top:10px }
.places { max-height:160px; overflow:auto; border:1px solid var(--rule); border-radius:8px; margin-top:5px }
.places button { display:block; width:100%; text-align:left; padding:8px 12px; overflow-wrap:anywhere }
.places button:hover { background:#eff4ff }
.places span { color:var(--soft); font-size:13px }
.map-canvas { height:clamp(220px,36vh,310px); overflow:hidden; border-radius:9px; margin-top:10px; background:#edf3fa }
.map-canvas :deep(iframe) { display:block; border:0; width:100%; height:100% }
</style>
