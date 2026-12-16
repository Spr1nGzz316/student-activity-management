const generationFormat = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const prefix = '/_AMapService'
const placePaths = new Set([prefix + '/v3/place/text', prefix + '/v5/place/text'])
const conversionPath = prefix + '/v3/assistant/coordinate/convert'
let permit, cached, cooldown, authVersion = 0
const runtimes = new Set()

export class MapProblem extends Error {
  constructor(kind, retryAt = 0) { super('地点服务暂不可用'); this.kind = kind; this.retryAt = retryAt }
}
export function mapProblemKind(error) { return error instanceof MapProblem ? error.kind : 'failed' }
export function mapProblemText(error) {
  switch (mapProblemKind(error)) {
    case 'off': return '地点服务未开启。仍可定位或手动输入。'
    case 'auth': return '此会话没有地点服务权限。请重新登录，或定位、手动输入。'
    case 'network': return '暂时无法连接地点服务，请重试。仍可定位或手动输入。'
    case 'blocked': return '地点服务未能加载，请重试。仍可定位或手动输入。'
    case 'timeout': return '地点服务响应超时，请重试。仍可定位或手动输入。'
    case 'unavailable': return '底图暂不可用，仍可搜索地点、定位或手动输入。'
    case 'limit': {
      const minutes = Math.ceil((error.retryAt - performance.now()) / 60000)
      return '地点服务请求已达上限，请' + (minutes > 0 ? '约 ' + minutes + ' 分钟后' : '稍后') + '重试。仍可定位或手动输入。'
    }
    case 'changed': return '地点服务状态已更新，请重试。'
    default: return '地点服务暂不可用，请重试。仍可定位或手动输入。'
  }
}
function limitFrom(response) {
  const wait = response.headers.get('Retry-After') || ''
  const seconds = /^\d+$/.test(wait) ? Number(wait) : Math.ceil((Date.parse(wait) - Date.now()) / 1000)
  return new MapProblem('limit', seconds > 0 ? performance.now() + Math.min(seconds, 86400) * 1000 : 0)
}
export function revokeMapAccess() {
  authVersion++
  permit = cached = undefined
  for (const runtime of [...runtimes]) runtime.destroy()
}
if (typeof window !== 'undefined') {
  window.addEventListener('admin-signed-out', revokeMapAccess)
  window.addEventListener('session-expired', revokeMapAccess)
}
export function validPoint(p) {
  return Number.isFinite(p?.latitude) && Math.abs(p.latitude) <= 90 &&
    Number.isFinite(p?.longitude) && Math.abs(p.longitude) <= 180
}
async function readConfig(method, signal) {
  const time = AbortSignal.timeout(4000)
  const requestSignal = signal ? AbortSignal.any([signal, time]) : time
  try {
    const res = await fetch('/__checkin-map/config', {
      method, cache: 'no-store', credentials: 'same-origin', redirect: 'error', signal: requestSignal
    })
    if (res.status === 204) throw new MapProblem('off')
    if ([401, 403].includes(res.status)) throw new MapProblem('auth')
    if (res.status === 429) throw limitFrom(res)
    if (res.status !== 200) throw new MapProblem('network')
    const generation = res.headers.get('X-Map-Generation')?.toLowerCase()
    if (!generationFormat.test(generation ?? '')) throw new MapProblem('network')
    if (method === 'HEAD') return { generation }
    const { webKey } = await res.json()
    if (typeof webKey !== 'string' || !/^[a-zA-Z0-9]{16,64}$/.test(webKey)) throw new MapProblem('network')
    return { generation, webKey }
  } catch (e) {
    if (signal?.aborted) throw new MapProblem('canceled')
    throw e instanceof MapProblem ? e : new MapProblem('network')
  }
}
export async function checkMapAccess(signal) {
  const version = authVersion
  permit = undefined
  try {
    const { generation } = await readConfig('HEAD', signal)
    if (signal?.aborted || version !== authVersion) throw new MapProblem('canceled')
    if (cached && cached.generation !== generation) revokeMapAccess()
    return permit = Object.freeze({ generation })
  } catch (e) {
    if (!signal?.aborted && version === authVersion) revokeMapAccess()
    throw e
  }
}
async function authorize(proof, signal) {
  if (!proof || proof !== permit || signal?.aborted) throw new MapProblem('canceled')
  permit = undefined
  if (cached?.generation === proof.generation) return cached
  if (cooldown?.generation === proof.generation && cooldown.retryAt > performance.now())
    throw new MapProblem('limit', cooldown.retryAt)
  const version = authVersion
  try {
    const config = await readConfig('GET', signal)
    if (version !== authVersion || signal?.aborted) throw new MapProblem('canceled')
    if (config.generation !== proof.generation) throw new MapProblem('changed')
    return cached = config
  } catch (e) {
    if (mapProblemKind(e) === 'limit') cooldown = { generation: proof.generation, retryAt: e.retryAt }
    throw e
  }
}

// 第三方脚本只在不带 allow-same-origin 的 iframe 中运行。
// 主页面不放宽脚本策略，也不向该页面交付 Cookie 或安全密钥。
export async function loadMap(proof, signal, { holder, onPoint, onRevoked } = {}) {
  const config = await authorize(proof, signal)
  if (!holder || signal?.aborted) throw new MapProblem('canceled')
  const version = authVersion
  const container = document.createElement('iframe')
  container.setAttribute('sandbox', 'allow-scripts')
  container.setAttribute('title', '签到地点地图')
  container.setAttribute('referrerpolicy', 'strict-origin')
  container.className = 'checkin-map-agent'
  let isDestroyed = false, channel, id = 0, listening
  const pending = new Map()
  const proxyRequests = new Map()
  const runtime = { request, destroy, generation: config.generation }
  const active = () => !isDestroyed && version === authVersion
  function finish(record, value, error) {
    pending.delete(record.id)
    if (error && active()) channel?.postMessage({ event: 'cancel', id: record.id })
    clearTimeout(record.timer)
    record.signal?.removeEventListener('abort', record.cancel)
    for (const [proxyId, p] of proxyRequests) {
      if (p.record === record) { p.controller.abort(); proxyRequests.delete(proxyId) }
    }
    error ? record.reject(error) : record.resolve(value)
  }
  function destroy() {
    if (isDestroyed) return
    isDestroyed = true
    runtimes.delete(runtime)
    listening?.()
    for (const p of pending.values()) finish(p, null, new MapProblem('canceled'))
    for (const p of proxyRequests.values()) p.controller.abort()
    proxyRequests.clear()
    channel?.close()
    container.remove()
    onRevoked?.(runtime)
  }
  function request(action, args = {}, requestSignal, timeout = 10000) {
    if (!active() || !channel || requestSignal?.aborted) return Promise.reject(new MapProblem('canceled'))
    return new Promise((resolve, reject) => {
      const operation = { id: ++id, action, args, signal: requestSignal, resolve, reject }
      operation.cancel = () => finish(operation, null, new MapProblem('canceled'))
      operation.timer = setTimeout(() => finish(operation, null, new MapProblem('timeout')), timeout)
      pending.set(operation.id, operation)
      requestSignal?.addEventListener('abort', operation.cancel, { once: true })
      channel.postMessage({ id: operation.id, action, args })
    })
  }
  function inputMatches(record, path, q) {
    if (placePaths.has(path)) return record.action === 'search' &&
      q.getAll('keywords').length === 1 && q.get('keywords') === record.args.text &&
      q.get('keywords').length <= 80
    if (path === conversionPath && record.action === 'project') {
      const items = q.getAll('locations')
      const [x, y] = (items[0] || '').split(',')
      return items.length === 1 && x && y &&
        Math.abs(Number(x) - record.args.point.longitude) <= .00000051 &&
        Math.abs(Number(y) - record.args.point.latitude) <= .00000051
    }
    return false
  }
  async function proxy(message) {
    const tag = message.id
    const reply = (status, body = '') => { if (active()) channel?.postMessage({ event: 'proxy-result', id: tag, status, body }) }
    if (typeof message.path !== 'string' || typeof message.query !== 'string' || message.query.length > 4096 ||
        !['string', 'number'].includes(typeof tag) || proxyRequests.has(tag)) return reply(403)
    const path = message.path
    const q = new URLSearchParams(message.query)
    const record = [...pending.values()].find(item => !item.usedProxy && inputMatches(item, path, q))
    if (!record) return reply(403)
    record.usedProxy = true
    for (const parameter of ['key', 'jscode', 'callback']) q.delete(parameter)
    const controller = new AbortController()
    proxyRequests.set(tag, { controller, record })
    try {
      const res = await fetch(path + '?' + q, {
        method: 'GET', cache: 'no-store', credentials: 'same-origin', redirect: 'error',
        signal: AbortSignal.any([controller.signal, AbortSignal.timeout(7000)])
      })
      if (!active() || !pending.has(record.id)) return
      if (res.status === 429) {
        reply(429)
        finish(record, null, limitFrom(res))
      } else if ([401, 403, 404].includes(res.status)) {
        reply(res.status)
        finish(record, null, new MapProblem(res.status === 404 ? 'off' : 'auth'))
      } else if (res.ok) {
        const body = await res.text()
        const value = JSON.parse(body)
        if (!value || typeof value !== 'object' || Array.isArray(value) || body.length > 262144) return reply(502)
        if (pending.has(record.id)) reply(200, body)
      } else reply(res.status)
    } catch { if (pending.has(record.id)) reply(502) }
    finally { proxyRequests.delete(tag) }
  }
  function receive({ data }) {
    if (!active() || !data || typeof data !== 'object') return
    if (data.event === 'proxy') return void proxy(data)
    if (data.event === 'point') return void (validPoint(data.value) && onPoint?.(data.value))
    const record = pending.get(data.id)
    if (!record) return
    const err = ['blocked', 'timeout', 'limit', 'unavailable', 'failed'].includes(data.error) ?
      new MapProblem(data.error) : data.error ? new MapProblem('failed') : null
    finish(record, data.value, err)
  }

  try {
    runtimes.add(runtime)
    await new Promise((resolve, reject) => {
      const clean = () => {
        clearTimeout(timer)
        window.removeEventListener('message', handshake)
        signal?.removeEventListener('abort', cancel)
      }
      function fail(error) { clean(); reject(error) }
      function cancel() { fail(new MapProblem('canceled')) }
      function handshake(event) {
        if (event.source !== container.contentWindow || event.origin !== 'null' ||
            event.data?.type !== 'checkin-map-frame-ready' || !active()) return
        const pipe = new MessageChannel()
        channel = pipe.port1
        channel.onmessage = receive
        container.contentWindow.postMessage({ type: 'checkin-map-frame-init' }, '*', [pipe.port2])
        clean()
        resolve()
      }
      const timer = setTimeout(() => fail(new MapProblem('blocked')), 5500)
      listening = cancel
      signal?.addEventListener('abort', cancel, { once: true })
      window.addEventListener('message', handshake)
      container.src = '/checkin-map-frame.html'
      holder.replaceChildren(container)
    })
    await request('boot', { webKey: config.webKey }, signal, 12000)
    if (!active() || signal?.aborted) throw new MapProblem('canceled')
    return runtime
  } catch (e) { destroy(); throw e }
}
function readPoint(position) {
  const point = typeof position?.getLng === 'function' ?
    { longitude: position.getLng(), latitude: position.getLat() } : position
  if (!validPoint(point)) throw new MapProblem('failed')
  return point
}
export async function toMap(sdk, point, signal) {
  if (!validPoint(point)) throw new MapProblem('failed')
  if (typeof sdk?.request === 'function') return readPoint(await sdk.request('project', { point }, signal, 7500))
  // The pure coordinate-math tests use a local fake convertFrom with the same SDK signature.
  return new Promise((resolve, reject) => sdk.convertFrom([point.longitude, point.latitude], 'gps', (status, result) => {
    if (status === 'complete' && result?.locations?.[0]) resolve(result.locations[0])
    else reject(new MapProblem('failed'))
  }))
}
export async function toBrowser(sdk, position, cancelled = () => false, signal) {
  const target = readPoint(position)
  let guess = { ...target }
  for (let i = 0; i < 4; i++) {
    if (cancelled() || signal?.aborted) throw new MapProblem('canceled')
    const candidate = { longitude: +guess.longitude.toFixed(6), latitude: +guess.latitude.toFixed(6) }
    const projected = readPoint(await toMap(sdk, candidate, signal))
    const dx = target.longitude - projected.longitude, dy = target.latitude - projected.latitude
    if (Math.max(Math.abs(dx), Math.abs(dy)) <= .000002) return candidate
    guess = { longitude: candidate.longitude + dx, latitude: candidate.latitude + dy }
  }
  throw new MapProblem('failed')
}
export async function searchPlaces(sdk, text, signal) {
  return (await sdk.request('search', { text }, signal, 8500))
    .filter(x => typeof x.name === 'string' && x.name && validPoint(x.location)).slice(0, 5)
    .map(({ name, address, location }) => ({ name: name.slice(0, 140), address: typeof address === 'string' ? address.slice(0, 220) : '', location }))
}
