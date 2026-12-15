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

function installMock() {
  if (window._AMapSecurityConfig?.serviceHost !== location.origin + '/_AMapService') throw Error('缺少安全代理')
  const point = (x, y) => ({ getLng: () => x, getLat: () => y })
  class Shape {
    constructor(options) { Object.assign(this, options) }
    setRadius(m) { this.radius = m }
    setCenter(coords) { this.center = coords }
    setPosition(coords) { this.position = coords }
    hide() { this.hidden = true }
    show() { this.hidden = false }
  }
  window.AMap = {
    Map: class {
      constructor(el) {
        this.el = el
        if (!el.clientWidth || !el.clientHeight) throw Error('地图容器缺少尺寸')
        el.textContent = '模拟地图'
      }
      on(name, fn) {
        if (name === 'click') this.el.onclick = () => fn({ lnglat: point(108.005, 33.997) })
        if (name === 'complete') queueMicrotask(fn)
      }
      add([circle, marker]) { this.circle = circle; this.marker = marker }
      remove() { delete this.el.dataset.shape }
      setFitView() {
        this.el.dataset.shape = JSON.stringify([this.marker.position, this.circle.center, this.circle.radius])
      }
      destroy() { this.el.onclick = null }
    },
    Circle: Shape, Marker: Shape,
    convertFrom([x, y], type, cb) {
      if (type !== 'gps' || window.failConvert) return cb('error')
      setTimeout(() => cb('complete', { locations: [point(x + .005, y - .003)] }), 15)
    },
    PlaceSearch: class {
      search(keyword, cb) {
        if (keyword === '无结果') return cb('no_data')
        cb('complete', { poiList: { pois: [{ name: '南校区图书馆', cityname: '西安市', location: point(108.015, 34.007) }] } })
      }
    }
  }
  window.readyCheckinMap()
}

const api = httpServer((req, res) => {
  res.writeHead(req.url === '/api/auth/me' && req.headers.cookie === 'test=admin' ? 200 : 403,
    { 'Content-Type': 'application/json' })
  res.end('{}')
})
await new Promise(resolve => api.listen(0, '127.0.0.1', resolve))
const webKey = randomUUID(), secret = randomUUID()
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
    id, name: '现场验收 ' + id, location: '南校区', typeName: '讲座', publicCode: 'testing-' + id,
    startTime: '2026-12-19T10:00:00', endTime: '2026-12-19T11:00:00', publishedAt: '2026-12-14T10:00:00',
    registrationDeadline: '2026-12-18T12:00:00', registeredCount: 0, capacity: 20, status: 'OPEN'
  }))
  let saved, saves = 0, loads = 0, failLoad = false
  const errors = []
  browser = await chromium.launch({ channel: 'chrome' })
  async function openPage(allowed = true) {
    const page = await browser.newPage({ viewport: { width: 375, height: 812 }, locale: 'zh-CN',
      permissions: allowed ? ['geolocation'] : [], geolocation: wgs })
    page.setDefaultTimeout(6000)
    page.on('pageerror', e => errors.push(e.message))
    await page.context().addCookies([{ name: 'test', value: 'admin', url: base }])
    await page.route('**/*', async route => {
      const request = route.request()
      const { origin, pathname: path } = new URL(request.url())
      if (origin === 'https://webapi.amap.com' && path === '/maps') {
        loads++
        if (failLoad) return route.abort()
        return route.fulfill({ contentType: 'application/javascript', body: '(' + installMock.toString() + ')()' })
      }
      if (origin !== base) return route.abort()
      if (!path.startsWith('/api/')) return route.continue()
      const reply = json => route.fulfill({ json })
      if (path === '/api/auth/me') return reply({ username: 'admin', displayName: '测试管理员' })
      if (path === '/api/auth/csrf') return reply({ token: 'mock' })
      if (path === '/api/activities/types') return reply([{ id: 1, name: '讲座' }])
      if (path === '/api/activities') return reply({ items: events, total: 2, pageSize: 8, page: 1 })
      const event = events.find(item => path.startsWith('/api/activities/' + item.id))
      if (!event) return route.abort()
      if (path.endsWith('/registrations')) return reply({ total: 0, items: [], registeredCount: 0, checkedInCount: 0 })
      if (!path.endsWith('/checkin')) return reply({ activity: event })
      if (request.method() === 'PUT') { saved = request.postDataJSON(); saves++ }
      const setting = event.id === 1 ? saved : null
      return reply({ ...event, checkedInCount: 0, setting, serverTime: '2026-12-15T12:00:00',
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
  async function shape(page, x, y, radius) {
    await page.waitForFunction(r => JSON.parse(document.querySelector('.map-canvas')?.dataset.shape || '[]')[2] === r, radius)
    const [marker, center, meters] = JSON.parse(await page.locator('.map-canvas').getAttribute('data-shape'))
    assert.deepEqual(marker, center)
    assert.ok(Math.abs(marker[0] - x) < 1e-6 && Math.abs(marker[1] - y) < 1e-6)
    assert.equal(meters, radius)
  }
  const page = await openPage()
  await open(page)
  await button(page, '地图选点').waitFor()
  assert.equal(loads, 0)
  assert.equal(await input(page, 'latitude').isVisible(), false)
  const gate = await page.evaluate(async () => {
    const response = await fetch('/__checkin-map/config')
    return { keys: Object.keys(await response.json()), denied: (await fetch('/_AMapService/not-allowed')).status,
      anonymous: (await fetch('/__checkin-map/config', { credentials: 'omit' })).status }
  })
  assert.deepEqual(gate, { keys: ['webKey'], denied: 404, anonymous: 403 })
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
  await button(page, '地图选点').click()
  await page.getByText('模拟地图', { exact: true }).waitFor()
  assert.equal(await field(page, 'latitude'), '')
  const search = page.getByRole('searchbox', { name: '搜索签到地点' })
  await search.fill('无结果')
  await search.press('Enter')
  await page.getByText(/未找到地点/).waitFor()
  await search.fill('图书馆')
  await button(page, '搜索').click()
  await page.getByRole('button', { name: /南校区图书馆/ }).click()
  await page.getByText('已选：南校区图书馆').waitFor()
  assert.equal(await field(page, 'latitude'), '34.01')
  assert.equal(await field(page, 'longitude'), '108.01')
  await input(page, 'radiusMeters').fill('230')
  await input(page, 'refreshIntervalSeconds').selectOption('60')
  await shape(page, 108.015, 34.007, 230)
  await records(page)
  await shape(page, 108.015, 34.007, 230)
  assert.equal(await field(page, 'refreshIntervalSeconds'), '60')
  assert.equal(saves, 0)
  assert.equal(await page.locator('.sheet-body').evaluate(node => node.scrollWidth <= node.clientWidth + 1), true)
  await page.evaluate(() => { window.failConvert = true })
  await page.locator('.map-canvas').click()
  await page.getByText(/未能确认该地点/).waitFor()
  assert.equal(await field(page, 'latitude'), '34.01')
  await page.evaluate(() => { window.failConvert = false })
  await page.locator('.map-canvas').click()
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
  await shape(page, 108.005, 33.997, 180)
  assert.equal(saves, 1)
  await button(page, '关闭').click()
  await open(page, 2)
  assert.equal(await field(page, 'latitude'), '')
  assert.equal(await field(page, 'radiusMeters'), '100')
  assert.equal(await field(page, 'refreshIntervalSeconds'), '30')
  assert.equal(await page.locator('.map-canvas').count(), 0)
  console.log('PASS 本机授权、按需加载、模拟搜索和地图点选、圆与选点回填、两种草稿保留、不同活动隔离、手机布局')
  failLoad = true
  const fallback = await openPage(false)
  await open(fallback, 2)
  await button(fallback, '地图选点').click()
  await fallback.getByText(/地图暂时无法加载/).waitFor()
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
