// 本机独立验收：只使用模拟活动和地图，不读真实 Key，不访问高德、实际后端或数据库。
import assert from 'node:assert/strict'
import { createServer as httpServer } from 'node:http'
import { randomUUID } from 'node:crypto'
import { chromium } from 'playwright-core'
import { createServer as viteServer } from 'vite'
import { toBrowser, toMap } from './src/checkinMap.js'

const mockPoint = (x, y) => ({ getLng: () => x, getLat: () => y })
const wgs = { latitude: 34, longitude: 108 }
const mockSDK = { convertFrom([x, y], type, cb) {
  assert.equal(type, 'gps')
  cb('complete', { locations: [mockPoint(x + .005 + .001 * (x - 108), y - .003)] })
} }
assert.deepEqual(await toBrowser(mockSDK, await toMap(mockSDK, wgs)), wgs)
const roundingSDK = { convertFrom([x, y], _type, cb) {
  cb('complete', { locations: [mockPoint(x + .0050016 + .00036 * (x - 108), y)] })
} }
// 未舍入的第一轮修正可以达标，但六位小数 107.994998 回投后超出容差。
const rounded = await toBrowser(roundingSDK, mockPoint(108, 34))
assert.ok(Math.abs((await toMap(roundingSDK, rounded)).getLng() - 108) <= .000002, '实际保存的值必须满足回投容差')
assert.deepEqual(rounded, { longitude: 107.995, latitude: 34 })
await assert.rejects(toBrowser({ convertFrom(_pos, _type, cb) { cb('error') } }, mockPoint(108, 34)))
let attempts = 0
await assert.rejects(toBrowser({ convertFrom(_pos, _type, cb) {
  attempts++
  cb('complete', { locations: [mockPoint(109, 35)] })
} }, mockPoint(108, 34)))
assert.equal(attempts, 4)
console.log('PASS 地图坐标往返、六位小数回投容差、转换失败和不收敛拒绝')

function installMock(callback) {
  if (window.top === window) throw Error('模拟 SDK 不得在主页面加载')
  if (window._AMapSecurityConfig?.serviceHost !== location.origin + '/_AMapService') throw Error('缺少安全代理')
  const point = (x, y) => ({ getLng: () => x, getLat: () => y })
  class Shape {
    constructor(options) { Object.assign(this, options); this.initialRadius = options.radius }
    getPosition() { return point(...this.position) }
    hide() { this.hidden = true }
  }
  window.AMap = {
    Map: class {
      constructor(el) {
        this.el = el
        this.layers = []
        if (!el.clientWidth || !el.clientHeight) throw Error('地图容器缺少尺寸')
        el.textContent = '模拟地图'
        this.snapshot()
      }
      on(name, fn) {
        if (name === 'click') this.el.onclick = () => fn({ lnglat: point(108.005, 33.997) })
        if (name === 'complete') queueMicrotask(fn)
      }
      snapshot() {
        this.el.dataset.pairs = this.layers.length
        const [circle, marker] = this.layers.at(-1) || []
        if (circle) this.el.dataset.shape = JSON.stringify([marker.position, circle.center, circle.radius])
        else delete this.el.dataset.shape
      }
      add(pair) { this.layers.push(pair); this.snapshot() }
      remove(layers) {
        this.layers = this.layers.filter(pair => !pair.some(layer => layers.includes(layer)))
        this.snapshot()
      }
      setFitView([circle]) {
        this.snapshot()
        // 正常适配可复用上一帧边界；故障用例让适配先跳到新点，再模拟居中失败。
        const view = window.failNextCenter ? circle.center : (this.lastFitCenter || circle.center)
        this.lastFitCenter = circle.center
        this.el.dataset.viewCenter = JSON.stringify(view)
        this.el.dataset.fittedRadius = circle.initialRadius
      }
      getZoom() { return 17 }
      getCenter() { return JSON.parse(this.el.dataset.viewCenter || '[104,35]') }
      setZoomAndCenter(_zoom, center) { this.setCenter(center) }
      setCenter(coords) {
        if (window.failNextCenter) {
          window.failNextCenter = false
          throw Error('模拟地图居中失败')
        }
        this.el.dataset.viewCenter = JSON.stringify(coords)
      }
      destroy() {
        this.el.onclick = null
        delete this.el.dataset.shape
        delete this.el.dataset.fittedRadius
        delete this.el.dataset.viewCenter
        window.destroyedMaps = (window.destroyedMaps || 0) + 1
      }
    },
    Circle: Shape, Marker: Shape,
    convertFrom([x, y], type, cb) {
      if (type !== 'gps' || window.failConvert) return cb('error')
      const complete = () => cb('complete', { locations: [point(x + .005, y - .003)] })
      if (window.deferConvert) {
        const params = new URLSearchParams({ locations: x + ',' + y, coordsys: 'gps' })
        return fetch('/_AMapService/v3/assistant/coordinate/convert?' + params).then(complete, () => cb('error'))
      }
      setTimeout(complete, 15)
    },
    PlaceSearch: class {
      search(keyword, cb) {
        if (keyword === '迟到切换') {
          const params = new URLSearchParams({ keywords: keyword })
          return fetch('/_AMapService/v3/place/text?' + params).then(() => cb('complete', { poiList: { pois: [
            { name: '不应显示的旧地点', cityname: '西安市', location: point(108.011, 34.013) }
          ] } }), () => cb('error'))
        }
        if (keyword === '无结果') return cb('no_data')
        if (keyword === '教学楼') return cb('complete', { poiList: { pois: [
          { name: '南校区教学楼', cityname: '西安市', location: point(108.02, 34.02) }
        ] } })
        cb('complete', { poiList: { pois: [{ name: '南校区图书馆', cityname: '西安市', location: point(108.015, 34.007) }] } })
      }
    }
  }
  window[callback]?.()
}

const api = httpServer((req, res) => {
  res.writeHead(req.url === '/api/auth/me' && req.headers.cookie === 'test=admin' ? 200 : 403,
    { 'Content-Type': 'application/json' })
  res.end('{}')
})
await new Promise(resolve => api.listen(0, '127.0.0.1', resolve))
const fakeKey = () => randomUUID().replaceAll('-', '') // Production-formatted, synthetic only.
const webKey = fakeKey(), secret = fakeKey()
process.env.ACTIVITY_AMAP_ENABLED = '1'
process.env.ACTIVITY_AMAP_WEB_KEY = webKey
process.env.ACTIVITY_AMAP_SECURITY_CODE = secret
const vite = await viteServer({
  logLevel: 'error',
  server: { host: '127.0.0.1', port: 5197, strictPort: false, hmr: false,
    proxy: { '/api': 'http://127.0.0.1:' + api.address().port } }
})
let browser
try {
  await vite.listen()
  const base = 'http://127.0.0.1:' + vite.httpServer.address().port
  const events = [1, 2].map(id => ({
    id, version: 2, name: '现场验收 ' + id, location: '南校区', typeName: '讲座', publicCode: 'testing-' + id,
    startTime: '2026-12-19T10:00:00', endTime: '2026-12-19T11:00:00', publishedAt: '2026-12-14T10:00:00',
    registrationDeadline: '2026-12-18T12:00:00', registeredCount: 0, capacity: 20, status: 'OPEN'
  }))
  let saved, saves = 0, loads = 0, failLoad = false
  const errors = []
  browser = await chromium.launch({ channel: 'chrome' })
  async function openPage(allowed = true, pilot = null) {
    const page = await browser.newPage({ viewport: { width: 375, height: 812 }, locale: 'zh-CN',
      permissions: allowed ? ['geolocation'] : [], geolocation: wgs })
    page.setDefaultTimeout(12000)
    page.on('pageerror', e => errors.push(e.message))
    await page.context().addCookies([{ name: 'test', value: 'admin', url: base }])
    await page.route('**/*', async route => {
      const request = route.request()
      const { origin, pathname: path, searchParams } = new URL(request.url())
      if (origin === 'https://webapi.amap.com' && path === '/maps') {
        loads++
        assert.equal(searchParams.get('key'), pilot?.webKey || webKey)
        assert.equal(request.frame().parentFrame() !== null, true, 'SDK 不能在主页面请求')
        if (failLoad) return route.abort()
        const callback = JSON.stringify(searchParams.get('callback'))
        return route.fulfill({ contentType: 'application/javascript', body: '(' + installMock.toString() + ')(' + callback + ')' })
      }
      if (origin !== base) return route.abort()
      if (pilot?.pauseSearch && path === '/_AMapService/v3/place/text' && searchParams.get('keywords') === '迟到切换') {
        const gate = pilot.pauseSearch
        gate.started()
        await gate.promise
        return route.fulfill({ json: { status: '1' } }).catch(() => {}).finally(gate.finished)
      }
      if (pilot?.pauseConvert && path === '/_AMapService/v3/assistant/coordinate/convert') {
        const gate = pilot.pauseConvert
        gate.started()
        await gate.promise
        return route.fulfill({ json: { status: '1' } }).catch(() => {}).finally(gate.finished)
      }
      if (pilot && path === '/__checkin-map/config') {
        const head = request.method() === 'HEAD'
        pilot[head ? 'heads' : 'gets']++
        const status = head ? pilot.status : pilot.getStatus ?? pilot.status
        const headers = status === 200 ? { 'X-Map-Generation': pilot.generation }
          : status === 429 ? { 'Retry-After': pilot.retryAfter || '120' } : {}
        const json = (!head && status === 200) ? { webKey: pilot.webKey || webKey } : undefined
        const gate = head ? pilot.pauseHead : pilot.pauseGet
        if (gate) {
          gate.started()
          await gate.promise
          return route.fulfill({ status, headers, json }).catch(() => {}).finally(gate.finished) // 超时或取消后可忽略旧请求。
        }
        return route.fulfill({ status, headers, json })
      }
      if (!path.startsWith('/api/')) return route.continue()
      const reply = json => route.fulfill({ json })
      if (path === '/api/auth/me') return pilot?.authenticated === false
        ? route.fulfill({ status: 401, json: {} }) : reply({ username: 'admin', displayName: '测试管理员' })
      if (pilot && path === '/api/auth/logout') {
        pilot.authenticated = false
        pilot.status = 401
        return route.fulfill({ status: 204 })
      }
      if (pilot && path === '/api/auth/login') {
        pilot.authenticated = true
        pilot.status = 200
        return route.fulfill({ status: 204 })
      }
      if (path === '/api/auth/csrf') return reply({ token: 'mock' })
      if (path === '/api/activities/types') return reply([{ id: 1, name: '讲座' }])
      if (path === '/api/activities') return reply({ items: events, total: 2, pageSize: 8, page: 1 })
      const event = events.find(item => path.startsWith('/api/activities/' + item.id))
      if (!event) return route.abort()
      if (path.endsWith('/registrations')) return reply({ total: 0, items: [], registeredCount: 0, checkedInCount: 0 })
      if (!path.endsWith('/checkin')) return reply({ activity: event })
      if (request.method() === 'PUT') {
        const { version, activityVersion, ...fields } = request.postDataJSON()
        assert.equal(version, event.id === 1 ? saves : 0)
        assert.equal(activityVersion, event.version)
        saved = fields
        saves++
      }
      const setting = event.id === 1 && saved ? { ...saved, version: saves } : null
      return reply({ ...event, checkedInCount: 0, setting, activityVersion: event.version,
        settingVersion: setting?.version ?? 0, serverTime: '2026-12-15T12:00:00',
        state: setting ? 'SCHEDULED' : 'UNSET' })
    })
    await page.goto(base)
    return page
  }
  const button = (page, name) => page.getByRole('button', { name, exact: true })
  const input = (page, name) => page.locator('[name="' + name + '"]')
  const field = (page, name) => input(page, name).inputValue()
  const open = (page, id = 1) => button(page.locator('tbody tr').filter({ hasText: '现场验收 ' + id }), '签到管理').click()
  async function records(page) {
    await button(page, '查看签到记录').click()
    await button(page, '返回签到管理').click()
  }

  const frameTag = 'iframe[title="签到地点地图"]'
  const frame = page => page.frameLocator(frameTag)
  const mapBox = page => frame(page).locator('#map')
  async function mapFrame(page) {
    await page.locator(frameTag).waitFor({ state: 'attached' })
    const result = await (await page.locator(frameTag).elementHandle()).contentFrame()
    assert.ok(result, '必须存在地图子框架')
    return result
  }
  const showMap = page => mapBox(page).getByText('模拟地图', { exact: true }).waitFor()
  const pickMap = page => mapBox(page).click({ position: { x: 100, y: 90 } })
  async function shape(page, x, y, radius) {
    const child = await mapFrame(page)
    const target = [x, y, radius]
    await child.waitForFunction(([lng,lat,r]) => {
      const [marker, center, meters] = JSON.parse(document.querySelector('#map')?.dataset.shape || '[]')
      return meters === r && [marker,center].every(p => p?.length === 2 &&
        Math.abs(p[0] - lng) < 1e-6 && Math.abs(p[1] - lat) < 1e-6)
    }, target, { timeout: 12000, polling: 50 }).catch(async error => {
      const observed = await child.evaluate(() => ({ shape: document.querySelector('#map')?.dataset.shape, text: document.querySelector('#map')?.textContent })).catch(() => null)
      const notices = await page.locator('.map-picker [role=status]').allTextContents().catch(() => [])
      throw new Error('找不到预期的地图形状 ' + JSON.stringify({ target, observed, notices }), { cause: error })
    })
    const [marker, center, meters] = JSON.parse(await mapBox(page).getAttribute('data-shape'))
    assert.deepEqual(marker, center)
    assert.ok(Math.abs(marker[0] - x) < 1e-6 && Math.abs(marker[1] - y) < 1e-6)
    assert.equal(meters, radius)
  }
  async function center(page, longitude, latitude) {
    const child = await mapFrame(page)
    await child.waitForFunction(([lng, lat]) => {
      const [x,y] = JSON.parse(document.querySelector('#map')?.dataset.viewCenter || '[]')
      return Math.abs(x - lng) < 1e-6 && Math.abs(y - lat) < 1e-6
    }, [longitude, latitude], { timeout: 12000, polling: 50 })
  }
  const page = await openPage()
  await open(page)
  await button(page, '地图选点').waitFor()
  assert.equal(loads, 0)
  assert.equal(await input(page, 'latitude').isVisible(), false)
  const gate = await page.evaluate(async () => {
    const response = await fetch('/__checkin-map/config')
    const head = await fetch('/__checkin-map/config', { method: 'HEAD' })
    const generation = response.headers.get('X-Map-Generation')
    return { keys: Object.keys(await response.json()), denied: (await fetch('/_AMapService/not-allowed')).status,
      anonymous: (await fetch('/__checkin-map/config', { credentials: 'omit' })).status,
      generation: !!generation && generation === head.headers.get('X-Map-Generation') }
  })
  assert.deepEqual(gate, { keys: ['webKey'], denied: 404, anonymous: 403, generation: true })
  // 代理单独验收：浏览器只请求本机 Vite；替换 Node 端上游，绝不访问真实地图服务。
  const nativeFetch = globalThis.fetch
  const forwarded = []
  try {
    globalThis.fetch = async (target, options) => {
      const url = new URL(target)
      if (url.origin === 'http://127.0.0.1:' + api.address().port) return nativeFetch(target, options)
      forwarded.push({
        upstream: url.origin === 'https://restapi.amap.com',
        path: url.pathname,
        authorized: url.searchParams.get('key') === webKey && url.searchParams.get('jscode') === secret,
        isolated: !new Headers(options.headers).has('cookie') && options.redirect === 'error'
      })
      return new Response(url.searchParams.has('reflect') ? secret : '{"status":"1"}')
    }
    const statuses = await page.evaluate(async () => {
      const get = async path => (await fetch('/_AMapService/' + path)).status
      return [await get('v3/place/text?key=ignored&jscode=ignored'), await get('v3/assistant/coordinate/convert?reflect')]
    })
    assert.deepEqual(statuses, [200, 502])
    assert.deepEqual(forwarded, ['/v3/place/text', '/v3/assistant/coordinate/convert'].map(path =>
      ({ path, upstream: true, authorized: true, isolated: true })))
  } finally {
    globalThis.fetch = nativeFetch
  }
  console.log('PASS 地图代理限定上游、覆盖外来参数、隔离业务 Cookie、阻断安全密钥回显')

  assert.equal(await field(page, 'latitude'), '')
  const search = page.getByRole('searchbox', { name: '搜索签到地点' })
  await search.fill('无结果')
  await search.press('Enter')
  await page.getByText(/未找到地点/).waitFor()
  assert.equal(await button(page, '地图选点').getAttribute('aria-expanded'), 'false')
  assert.equal(await input(page, 'latitude').inputValue(), '')
  await search.fill('教学楼')
  await button(page, '搜索地点').click()
  const teaching = page.getByRole('button', { name: /南校区教学楼/ })
  await teaching.waitFor()
  assert.equal(await field(page, 'latitude'), '', '出现搜索结果不自动选中')
  assert.equal(await page.locator('.map-canvas').isVisible(), false)
  await teaching.click()
  await page.getByText('已选：南校区教学楼').waitFor()
  assert.equal(await button(page, '地图选点').getAttribute('aria-expanded'), 'false')
  assert.equal(saves, 0)
  await button(page, '地图选点').click()
  await showMap(page)
  await shape(page, 108.02, 34.02, 100)
  await input(page, 'radiusMeters').fill('')
  await search.fill('图书馆')
  await button(page, '搜索地点').click()
  await page.getByRole('button', { name: /南校区图书馆/ }).click()
  await page.getByText('已选：南校区图书馆').waitFor()
  assert.equal(await field(page, 'latitude'), '34.01')
  assert.equal(await field(page, 'longitude'), '108.01')
  await center(page, 108.015, 34.007)
  await input(page, 'radiusMeters').fill('100')
  await shape(page, 108.015, 34.007, 100)
  assert.equal(await mapBox(page).getAttribute('data-fitted-radius'), '100')
  await center(page, 108.015, 34.007)
  await (await mapFrame(page)).evaluate(() => { window.failNextCenter = true })
  await pickMap(page)
  await page.getByText(/地图暂时无法标出此地点.*坐标已保留/).waitFor()
  // 绘制失败只回滚底图。已经通过坐标校验的用户选点仍留在草稿里。
  assert.equal(await field(page, 'latitude'), '34')
  assert.equal(await field(page, 'longitude'), '108')
  await shape(page, 108.015, 34.007, 100)
  assert.equal(await mapBox(page).getAttribute('data-pairs'), '1')
  await center(page, 108.015, 34.007)
  assert.equal(saves, 0)
  await search.fill('图书馆')
  await button(page, '搜索地点').click()
  await page.getByRole('button', { name: /南校区图书馆/ }).click()
  await page.getByText('已选：南校区图书馆').waitFor()
  await input(page, 'radiusMeters').fill('230')
  await input(page, 'refreshIntervalSeconds').selectOption('60')
  await shape(page, 108.015, 34.007, 230)
  assert.equal(await mapBox(page).getAttribute('data-fitted-radius'), '230')
  await records(page)
  await shape(page, 108.015, 34.007, 230)
  assert.equal(await field(page, 'refreshIntervalSeconds'), '60')
  assert.equal(saves, 0)
  assert.equal(await page.locator('.sheet-body').evaluate(node => node.scrollWidth <= node.clientWidth + 1), true)
  await (await mapFrame(page)).evaluate(() => { window.failConvert = true })
  await pickMap(page)
  await page.getByText(/未能确认该地点/).waitFor()
  assert.equal(await field(page, 'latitude'), '34.01')
  await (await mapFrame(page)).evaluate(() => { window.failConvert = false })
  await pickMap(page)
  await page.getByText('已选：地图选点').waitFor()
  assert.equal(await field(page, 'latitude'), '34')
  assert.equal(await field(page, 'longitude'), '108')
  await shape(page, 108.005, 33.997, 230)
  await button(page, '开启签到').click()
  await button(page, '修改设置').click()
  assert.equal(saves, 1)
  assert.deepEqual(saved, { ...wgs, radiusMeters: 230, refreshIntervalSeconds: 60,
    opensAt: '2026-12-19T10:00', closesAt: '2026-12-19T11:00' })
  await button(page, '地图选点').click()
  await shape(page, 108.005, 33.997, 230)
  await input(page, 'radiusMeters').fill('180')
  await records(page)
  assert.equal(await field(page, 'radiusMeters'), '180')
  await showMap(page)
  await shape(page, 108.005, 33.997, 180)
  assert.equal(saves, 1)
  await button(page, '关闭').click()
  await open(page, 2)
  assert.equal(await field(page, 'latitude'), '')
  assert.equal(await field(page, 'radiusMeters'), '100')
  assert.equal(await field(page, 'refreshIntervalSeconds'), '30')
  assert.equal(await page.locator('.map-canvas').isVisible(), false)
  assert.equal(await page.locator(frameTag).count(), 0)
  console.log('PASS 本机授权、按需加载、模拟选点、半径恢复及视野回滚、两种草稿保留、活动隔离、手机布局')
  const trial = () => ({ status: 200, generation: randomUUID(), heads: 0, gets: 0 })
  const switched = (page, hidden) => page.evaluate(value => {
    Object.defineProperty(document, 'hidden', { configurable: true, value })
    document.dispatchEvent(new Event('visibilitychange'))
  }, hidden)
  const focus = page => page.evaluate(() => window.dispatchEvent(new Event('focus')))
  async function waitForPause(gate, phase = 'captured') {
    let timer
    try {
      await Promise.race([gate[phase], new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error('模拟请求没有进入预期的暂停点')), 12000)
      })])
    } finally { clearTimeout(timer) }
  }
  const pause = () => {
    let release, started, finished
    const promise = new Promise(resolve => { release = resolve })
    const captured = new Promise(resolve => { started = resolve })
    const handled = new Promise(resolve => { finished = resolve })
    return { promise, release, started, captured, handled, finished }
  }
  const revoked = async page => {
    await page.locator(frameTag).waitFor({ state: 'detached' })
    await button(page, '地图选点').waitFor({ state: 'hidden' })
    await page.locator('.map-canvas').waitFor({ state: 'hidden' })
  }
  const statusText = (page, pattern) => page.getByText(pattern).first()
  const headStatus = (page, status) => page.waitForResponse(r => r.url().endsWith('/__checkin-map/config') &&
    r.request().method() === 'HEAD' && r.status() === status)
  const pilot = trial()
  const life = await openPage(true, pilot)
  await life.clock.install()
  await open(life, 2)
  await button(life, '地图选点').waitFor()
  const lazyHeads = pilot.heads
  await life.clock.fastForward(46000)
  assert.equal(pilot.heads, lazyHeads, '从未启动地点服务时不轮询')
  await button(life, '地图选点').click()
  await showMap(life)
  assert.equal(pilot.gets, 1)
  assert.equal(await life.evaluate(async () => {
    const { checkMapAccess, loadMap } = await import('/src/checkinMap.js')
    const holder = document.createElement('div')
    document.body.append(holder)
    let sameProof
    try {
      const proof = await checkMapAccess()
      sameProof = await loadMap(proof, undefined, { holder })
      return await loadMap(proof, undefined, { holder }).then(() => false, e => e.kind === 'canceled')
    } finally {
      sameProof?.destroy()
      holder.remove()
    }
  }), true, 'SDK 已缓存时仍不能重用已消费的探测凭证')

  const currentChild = await mapFrame(life)
  const loadCount = loads
  await button(life, '收起地图').click()
  assert.equal(await life.locator('.map-canvas').isVisible(), false)
  assert.equal(await life.locator(frameTag).count(), 1, '独立搜索仍可使用隔离环境')
  await button(life, '地图选点').click()
  await showMap(life)
  assert.equal(await mapFrame(life), currentChild, '同一代授权可复用 iframe')
  assert.equal(loads, loadCount)
  assert.equal(pilot.gets, 1)
  await button(life, '收起地图').click()
  const initialProbes = pilot.heads
  pilot.status = 204
  await life.clock.fastForward(46000)
  await revoked(life)
  assert.ok(pilot.heads > initialProbes, '折叠时运行中的搜索 iframe 也必须检测撤销')
  assert.equal(pilot.gets, 1)
  assert.equal(currentChild.isDetached(), true)
  assert.equal(loads, loadCount)

  pilot.status = 200
  pilot.generation = randomUUID()
  await focus(life)
  await button(life, '地图选点').click()
  await showMap(life)
  assert.equal(pilot.gets, 2)
  assert.equal(loads, loadCount + 1, '新一代授权在新隔离窗口初始化 SDK')
  const resumedChild = await mapFrame(life)
  await switched(life, true)
  const backgroundProbes = pilot.heads
  await life.clock.fastForward(46000)
  assert.equal(pilot.heads, backgroundProbes)
  await switched(life, false)
  await showMap(life)
  assert.ok(pilot.heads > backgroundProbes)
  assert.equal(pilot.gets, 2)
  assert.equal(await mapFrame(life), resumedChild)
  assert.equal(loads, loadCount + 1)
  console.log('PASS 未启动不轮询、同代复用、折叠仍能撤销搜索授权、前后台复验、新代重新隔离')

  // 延迟真实父页代理响应，撤销后旧回调不能改写表单。
  await life.locator('summary').click()
  const draft = { latitude: '34.125', longitude: '108.25', radiusMeters: '175', refreshIntervalSeconds: '60' }
  for (const [key, value] of Object.entries(draft)) {
    if (key === 'refreshIntervalSeconds') await input(life, key).selectOption(value)
    else await input(life, key).fill(value)
  }
  await shape(life, 108.255, 34.122, 175)
  await resumedChild.evaluate(() => { window.deferConvert = true })
  const staleConversion = pilot.pauseConvert = pause()
  try {
    await pickMap(life)
    await life.getByText('正在确认选点…', { exact: true }).waitFor()
    await waitForPause(staleConversion)
    pilot.status = 204
    await life.clock.fastForward(46000)
    await revoked(life)
    assert.equal(resumedChild.isDetached(), true)
  } finally {
    pilot.pauseConvert = null
    staleConversion.release()
  }
  await waitForPause(staleConversion, 'handled')
  for (const [key, value] of Object.entries(draft)) assert.equal(await field(life, key), value)
  assert.equal(await button(life, '开启签到').isEnabled(), true)
  assert.equal(await button(life, '使用当前位置').isEnabled(), true)
  assert.equal(saves, 1)
  console.log('PASS 展开中定时关停、移除旧 iframe、拒绝迟到转换，保留并可提交草稿')

  pilot.status = 200
  pilot.generation = randomUUID()
  await focus(life)
  await showMap(life)
  let beforeLossLoads = loads
  await switched(life, true)
  pilot.status = 401
  await switched(life, false)
  await revoked(life)
  pilot.status = 403
  const forbidden = life.waitForResponse(r => r.url().endsWith('/__checkin-map/config') &&
    r.request().method() === 'HEAD' && r.status() === 403)
  await focus(life)
  await forbidden
  await revoked(life)
  assert.equal(loads, beforeLossLoads, '401/403 期间不得加载 SDK')
  pilot.status = 200
  await focus(life)
  await showMap(life)
  assert.equal(loads, beforeLossLoads + 1)
  await shape(life, 108.255, 34.122, 175)
  await life.evaluate(() => window.dispatchEvent(new Event('offline')))
  await statusText(life, /暂时无法连接地点服务/).waitFor()
  await life.locator(frameTag).waitFor({ state: 'detached' })
  await life.evaluate(() => window.dispatchEvent(new Event('online')))
  await showMap(life)
  assert.equal(loads, beforeLossLoads + 2)
  console.log('PASS 401/403、返回前台、断线与恢复：撤销后重新建立隔离窗口')

  const oldGenerationChild = await mapFrame(life)
  const beforeRotation = loads
  pilot.generation = randomUUID()
  pilot.webKey = fakeKey()
  await focus(life)
  await showMap(life)
  await shape(life, 108.255, 34.122, 175)
  assert.equal(oldGenerationChild.isDetached(), true)
  assert.notEqual(await mapFrame(life), oldGenerationChild)
  assert.equal(loads, beforeRotation + 1, '新 Key 必须只进入新 iframe')
  for (const [key, value] of Object.entries(draft)) assert.equal(await field(life, key), value)
  assert.equal(await button(life, '开启签到').isEnabled(), true)
  console.log('PASS 换 Key 后仅重建隔离窗口，不刷新主页面或丢失草稿')
  await life.close()

  const capped = { ...trial(), getStatus: 429 }
  const rate = await openPage(true, capped)
  await rate.clock.install()
  await open(rate, 2)
  await button(rate, '地图选点').click()
  await statusText(rate, /地点服务请求已达上限.*2 分钟/).waitFor()
  assert.equal(capped.gets, 1)
  capped.getStatus = 200
  await rate.clock.fastForward(46000)
  await button(rate, '重试地图').click()
  await statusText(rate, /地点服务请求已达上限/).waitFor()
  assert.equal(capped.gets, 1)
  await button(rate, '收起地图').click()
  await rate.clock.fastForward(76000)
  await records(rate)
  await button(rate, '地图选点').waitFor()
  assert.equal(capped.gets, 1, '收起后超过冷却期和切换记录页面均不主动消耗配置')
  await button(rate, '地图选点').click()
  await showMap(rate)
  assert.equal(capped.gets, 2)
  console.log('PASS 429 恢复时间，冷却期间不重发，到时主动操作可恢复')

  const rateLoads = loads
  const signedOutChild = await mapFrame(rate)
  await button(rate, '关闭').click()
  await button(rate, '退出登录').click()
  await rate.locator('#username').fill('mock')
  await rate.locator('#password').fill('mock-password')
  await rate.getByRole('button', { name: /^登录(?:\s*→)?$/ }).click()
  await open(rate, 2)
  await button(rate, '地图选点').click()
  await showMap(rate)
  assert.equal(capped.gets, 3)
  assert.equal(signedOutChild.isDetached(), true)
  assert.equal(loads, rateLoads + 1)
  console.log('PASS 同页签退再登录必须重新授权，旧隔离窗口不可复用')
  await rate.close()

  const hung = trial()
  const slowPage = await openPage(true, hung)
  await open(slowPage, 2)
  await button(slowPage, '地图选点').click()
  await showMap(slowPage)
  const pending = hung.pauseHead = pause()
  await focus(slowPage)
  await waitForPause(pending)
  await statusText(slowPage, /暂时无法连接地点服务/).waitFor({ timeout: 8000 })
  await slowPage.locator(frameTag).waitFor({ state: 'detached' })
  const slowLoads = loads
  hung.pauseHead = null
  hung.status = 204
  const confirmedOff = headStatus(slowPage, 204)
  try {
    await button(slowPage, '重试地点服务').click()
    await confirmedOff
    await revoked(slowPage)
  } finally { pending.release() }
  await waitForPause(pending, 'handled')
  await revoked(slowPage)
  assert.equal(loads, slowLoads, '迟到的旧授权不得恢复地图')
  hung.generation = randomUUID()
  hung.status = 200
  await focus(slowPage)
  await showMap(slowPage)
  assert.equal(loads, slowLoads + 1)
  console.log('PASS 探测长挂起超时，迟到授权不恢复地图，之后可重新授权')
  await slowPage.close()

  const waiting = trial()
  const configPage = await openPage(true, waiting)
  await open(configPage, 2)
  await button(configPage, '地图选点').waitFor()
  const oldConfig = waiting.pauseGet = pause()
  const beforeConfig = loads
  await button(configPage, '地图选点').click()
  await waitForPause(oldConfig)
  waiting.status = 204
  const configOff = headStatus(configPage, 204)
  try {
    await focus(configPage)
    await configOff
    await revoked(configPage)
  } finally { oldConfig.release() }
  await waitForPause(oldConfig, 'handled')
  await revoked(configPage)
  assert.equal(loads, beforeConfig, '迟到的配置不得触发第三方脚本注入')
  waiting.pauseGet = null
  waiting.status = 200
  waiting.generation = randomUUID()
  await focus(configPage)
  await showMap(configPage)
  assert.equal(loads, beforeConfig + 1)
  console.log('PASS 加载配置期间关闭可取消读取，迟到的配置不能加载 SDK，重开能恢复')
  await configPage.close()

  const cross = trial()
  const reentry = await openPage(true, cross)
  await open(reentry, 1)
  await button(reentry, '修改设置').click()
  const crossSearch = reentry.getByRole('searchbox', { name: '搜索签到地点' })
  const oldSearch = cross.pauseSearch = pause()
  try {
    await crossSearch.fill('迟到切换')
    await crossSearch.press('Enter')
    await waitForPause(oldSearch)
    await button(reentry, '关闭').click()
    await open(reentry, 2)
    await crossSearch.waitFor()
  } finally { oldSearch.release() }
  await waitForPause(oldSearch, 'handled')
  assert.equal(await reentry.getByText('不应显示的旧地点').count(), 0)
  assert.equal(await field(reentry, 'latitude'), '')
  assert.equal(await field(reentry, 'radiusMeters'), '100')
  const signedOutSearch = cross.pauseSearch = pause()
  try {
    await crossSearch.fill('迟到切换')
    await crossSearch.press('Enter')
    await waitForPause(signedOutSearch)
    await button(reentry, '关闭').click()
    await button(reentry, '退出登录').click()
    await reentry.locator('#username').waitFor()
  } finally { signedOutSearch.release() }
  await waitForPause(signedOutSearch, 'handled')
  assert.equal(await reentry.getByText('不应显示的旧地点').count(), 0)
  assert.equal(await reentry.locator(frameTag).count(), 0)
  await reentry.close()
  console.log('PASS 活动切换及注销后，已发出的旧搜索不改新草稿或恢复地图')

  const invalid = { ...trial(), webKey: randomUUID() }
  const invalidPage = await openPage(true, invalid)
  await open(invalidPage, 2)
  const beforeInvalid = loads
  await button(invalidPage, '地图选点').click()
  await statusText(invalidPage, /暂时无法连接地点服务/).waitFor()
  assert.equal(invalid.gets, 1)
  assert.equal(await field(invalidPage, 'latitude'), '')
  assert.equal(await invalidPage.locator(frameTag).count(), 0)
  assert.equal(loads, beforeInvalid, '不合规 Key 不得创建 iframe 或请求脚本')
  await invalidPage.close()
  console.log('PASS 模拟 Key 符合正式格式；不合规 Key 仍会被拒绝')
  failLoad = true
  const fallback = await openPage(false)
  await open(fallback, 2)
  await button(fallback, '地图选点').click()
  await fallback.getByText(/地点服务未能加载|地点服务暂不可用/).waitFor()
  await button(fallback, '使用当前位置').click()
  await fallback.getByText(/未获得定位权限/).waitFor()
  await fallback.context().grantPermissions(['geolocation'])
  await button(fallback, '使用当前位置').click()
  await fallback.getByText('已选：当前位置').waitFor()
  assert.equal(await field(fallback, 'latitude'), '34')
  await fallback.locator('summary').click()
  await input(fallback, 'latitude').fill('35')
  assert.equal(await field(fallback, 'latitude'), '35')
  assert.deepEqual(errors, [])
  console.log('PASS 地图脚本失败后原定位保留，拒绝授权后可重试，也可手动填写')
} finally {
  await browser?.close()
  await vite.close()
  api.close()
}
