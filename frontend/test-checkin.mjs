// 只在本机验收。浏览器使用虚构坐标与手机号，测试结束后软删除本轮活动。
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { mkdirSync, readFileSync } from 'node:fs'
import jsQR from 'jsqr'
import { chromium } from 'playwright-core'

const port = process.env.ACTIVITY_TEST_PORT || '5173'
if (!/^\d{1,5}$/.test(port)) throw new Error('请指定本机前端端口')
const base = 'http://127.0.0.1:' + port
const password = process.env.ADMIN_TEST_PASSWORD ||
  readFileSync('../backend/application-local.properties', 'utf8').match(/^app\.initial-password=(.+)$/m)?.[1]
if (!password) throw new Error('请设置 ADMIN_TEST_PASSWORD')
const title = '校园影像分享会 · ' + randomUUID().slice(0, 6)
const point = { latitude: 34, longitude: 108 }
const local = minutes => new Date(Date.now() + (480 + minutes) * 60000).toISOString().slice(0, 16)
const phones = ['13900001101', '13900001102', '13900001103', '13900001104']
const browser = await chromium.launch({ channel: 'chrome' })
const errors = []
function observe(page) {
  page.setDefaultTimeout(12000)
  page.on('pageerror', e => errors.push(e.message))
  page.on('request', req => {
    if (req.url().includes('139000011') || req.url().includes('token=')) errors.push('敏感信息进入 URL')
  })
  return page
}
const desktop = observe(await browser.newPage({ viewport: { width: 1366, height: 768 },
  locale: 'zh-CN', permissions: ['geolocation'], geolocation: point }))
const mobile = { viewport: { width: 375, height: 812 }, isMobile: true, locale: 'zh-CN' }
const phone = observe(await browser.newPage({ ...mobile, permissions: [] }))
const other = observe(await browser.newPage({ ...mobile, permissions: ['geolocation'], geolocation: point }))
const btn = (page, name) => page.getByRole('button', { name, exact: true })
const field = (page, name) => page.locator('[name="' + name + '"]')
const dialog = desktop.getByRole('dialog')
const row = desktop.locator('tbody tr').filter({ hasText: title })
const svg = page => page.locator('svg[aria-label="动态签到二维码"]')
const api = base + '/api/activities'
const shots = 'coverage/checkin'
mkdirSync(shots, { recursive: true })
async function snap(page, name) {
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth &&
    [...document.querySelectorAll('dialog[open],.sheet-body')].every(x => x.scrollWidth <= x.clientWidth + 1)))
  await page.screenshot({ path: shots + '/' + name + '.png', fullPage: true })
}
async function write(page, method, url, data, status) {
  const csrf = (await (await page.request.get(base + '/api/auth/csrf')).json()).token
  const response = await page.request.fetch(url, { method, headers: { 'X-CSRF-TOKEN': csrf }, data })
  if (status) assert.equal(response.status(), status, url + ' 应返回 ' + status)
  return response
}
async function decode(page) {
  const bitmap = await svg(page).evaluate(async source => {
    const image = new Image()
    image.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(new XMLSerializer().serializeToString(source))
    await image.decode()
    const canvas = document.createElement('canvas')
    canvas.width = canvas.height = 480
    const ctx = canvas.getContext('2d')
    ctx.drawImage(image, 0, 0, 480, 480)
    const bytes = ctx.getImageData(0, 0, 480, 480).data
    let value = ''
    for (let i = 0; i < bytes.length; i += 16384) value += String.fromCharCode(...bytes.subarray(i, i + 16384))
    return btoa(value)
  })
  const parsed = jsQR(new Uint8ClampedArray(Buffer.from(bitmap, 'base64')), 480, 480)
  assert.ok(parsed, '无法识别二维码')
  return new URL(parsed.data)
}
let url, display
async function cleanup() {
  const existing = await desktop.request.get(url)
  if (existing.status() === 404) return
  assert.equal(existing.status(), 200)
  const activity = (await existing.json()).activity
  assert.equal(activity.name, title, '仅清理本轮活动')
  await write(desktop, 'DELETE', url, { version: activity.version }, 204)
}
try {
  await desktop.goto(base)
  await desktop.fill('#username', 'admin')
  await desktop.fill('#password', password)
  await desktop.click('button.primary')
  await btn(desktop, '创建活动').waitFor()
  const types = await (await desktop.request.get(api + '/types')).json()
  const create = await write(desktop, 'POST', api, {
    name: title, typeId: types[0].id, description: '扫码签到验收', location: '南校区 · G324 教室',
    startTime: local(60), endTime: local(150), registrationDeadline: local(40), capacity: 20
  }, 201)
  const created = (await create.json()).activity
  const { id } = created
  url = api + '/' + id
  const manager = url + '/checkin'
  assert.equal((await desktop.request.get(manager)).status(), 409)
  const published = await write(desktop, 'POST', url + '/publish', { version: created.version }, 200)
  const code = (await published.json()).activity.publicCode
  const event = base + '/api/public/activities/' + code
  const submit = event + '/checkin'
  const scan = submit + '/scan'
  assert.equal((await phone.request.get(manager)).status(), 401)
  assert.equal((await desktop.request.put(manager, { data: {} })).status(), 403)
  assert.equal((await phone.request.post(scan, { data: {} })).status(), 403)
  await write(phone, 'PUT', manager, {}, 401)
  await write(phone, 'POST', manager + '/stop', {}, 401)
  for (const [i, number] of phones.entries()) {
    await write(phone, 'POST', event + '/registrations', { name: '验收同学' + i, phone: number, college: '软件学院' }, 201)
  }
  await desktop.reload()
  await btn(row, '签到管理').click()
  const interval = field(dialog, 'refreshIntervalSeconds')
  const dashboard = async () => (await desktop.request.get(manager)).json()
  assert.equal(await interval.inputValue(), '30')
  assert.deepEqual(await interval.locator('option').allTextContents(), ['15 秒', '30 秒', '60 秒', '120 秒'])
  assert.equal(await field(dialog, 'latitude').isVisible(), false)
  await btn(dialog, '使用当前位置').click()
  await desktop.waitForFunction(() => document.querySelector('input[name="latitude"]')?.value === '34')
  assert.equal(await field(dialog, 'longitude').inputValue(), '108')
  const draftStart = local(10)
  await field(dialog, 'opensAt').fill(draftStart)
  await field(dialog, 'radiusMeters').fill('230')
  await interval.selectOption('60')
  await btn(dialog, '查看签到记录').click()
  await btn(dialog, '返回签到管理').click()
  assert.equal(await field(dialog, 'radiusMeters').inputValue(), '230')
  assert.equal(await field(dialog, 'opensAt').inputValue(), draftStart)
  assert.equal(await field(dialog, 'latitude').inputValue(), '34')
  assert.equal(await field(dialog, 'longitude').inputValue(), '108')
  assert.equal(await interval.inputValue(), '60')
  assert.equal((await dashboard()).state, 'UNSET')
  await btn(dialog, '关闭').click()
  await btn(row, '签到管理').click()
  assert.equal(await interval.inputValue(), '30')
  assert.equal(await field(dialog, 'radiusMeters').inputValue(), '100')
  assert.equal(await field(dialog, 'latitude').inputValue(), '')
  await dialog.locator('summary').filter({ hasText: '手动输入坐标' }).click()
  await field(dialog, 'latitude').fill('34')
  await field(dialog, 'longitude').fill('108')
  await field(dialog, 'opensAt').fill(draftStart)
  await interval.selectOption('60')
  await field(dialog, 'radiusMeters').fill('100')
  await field(dialog, 'closesAt').fill(local(5))
  await btn(dialog, '开启签到').click()
  await dialog.getByText('签到结束时间必须晚于开始时间').waitFor()
  await field(dialog, 'closesAt').fill(local(90))
  await btn(dialog, '开启签到').click()
  await dialog.getByText('待开始', { exact: true }).waitFor()
  assert.equal(await svg(dialog).count(), 0)
  await write(phone, 'POST', scan, { code: '无效' }, 409)
  await btn(dialog, '修改设置').click()
  assert.equal(await interval.inputValue(), '60')
  await interval.selectOption('120')
  await field(dialog, 'radiusMeters').fill('180')
  await btn(dialog, '查看签到记录').click()
  await btn(dialog, '返回签到管理').click()
  assert.equal(await field(dialog, 'radiusMeters').inputValue(), '180')
  assert.equal(await interval.inputValue(), '120')
  assert.equal(await field(dialog, 'opensAt').inputValue(), draftStart)
  assert.equal(await field(dialog, 'latitude').inputValue(), '34')
  const saved = (await dashboard()).setting
  assert.equal(saved.refreshIntervalSeconds, 60)
  assert.equal(saved.radiusMeters, 100)
  await interval.selectOption('30')
  await field(dialog, 'radiusMeters').fill('100')
  await btn(dialog, '现在开始').click()
  console.log('PASS 新建和修改签到设置时查看记录均保留草稿')
  await snap(desktop, 'settings')
  await desktop.setViewportSize(mobile.viewport)
  await snap(desktop, 'settings-mobile')
  await desktop.setViewportSize({ width: 1366, height: 768 })
  await btn(dialog, '保存修改').click()
  await svg(dialog).waitFor()
  assert.equal((await dashboard()).setting.refreshIntervalSeconds, 30)
  const first = await decode(dialog)
  assert.equal(first.origin + first.pathname, base + '/events/' + code + '/checkin')
  assert.match(first.hash, /^#[A-Za-z0-9_-]{43}$/)
  assert.equal(first.search, '')
  await snap(desktop, 'manager')
  const opened = desktop.context().waitForEvent('page')
  await dialog.getByRole('link', { name: '投屏签到' }).click()
  display = observe(await opened)
  await svg(display).waitFor()
  assert.equal((await decode(display)).href, first.href)
  assert.doesNotMatch(await display.locator('main').innerText(), /验收同学|1390000|139\*{4}|纬度|经度/)
  await snap(display, 'projection')
  console.log('PASS 权限、时段校验、管理员定位、设置、投屏及真实二维码解码')

  const scanned = phone.waitForResponse(r => r.url() === scan)
  await phone.goto(first.href)
  const pass = await (await scanned).json()
  await field(phone, 'phone').waitFor()
  assert.ok(await phone.evaluate(() => window.isSecureContext))
  assert.equal(phone.url(), first.origin + first.pathname)
  assert.equal(pass.token.length, 43)
  assert.doesNotMatch(JSON.stringify(pass), /latitude|longitude|1390000|验收同学/)
  await write(other, 'POST', submit, { token: pass.token, phone: phones[0], ...point }, 410)
  const go = btn(phone, '定位并签到')
  await field(phone, 'phone').fill('123')
  await go.click()
  await phone.getByText('请输入正确的 11 位手机号').waitFor()
  await field(phone, 'phone').fill(phones[0])
  await go.click()
  await phone.getByText(/未获得定位权限/).waitFor()
  await snap(phone, 'permission')
  await phone.context().grantPermissions(['geolocation'])
  await phone.context().setGeolocation(null)
  await go.click()
  await phone.getByText(/未能获取当前位置/).waitFor()
  await phone.context().setGeolocation({ latitude: 34.002, longitude: 108 })
  await go.click()
  await phone.getByText(/超出签到范围/).waitFor()
  await snap(phone, 'outside')
  await phone.context().setGeolocation(point)
  await field(phone, 'phone').fill('13900001999')
  await go.click()
  await phone.getByText(/未报名本场活动/).waitFor()
  await field(phone, 'phone').fill(phones[0])
  console.log('PASS 手机号校验、跨会话拒绝、定位拒绝、无可用定位、超范围、未报名后可重试')

  // 真实等到屏幕刷新，不修改浏览器时间或伪造服务端响应。
  const current = await svg(display).evaluate(el => el.innerHTML)
  await display.waitForFunction(old => {
    const qr = document.querySelector('svg[aria-label="动态签到二维码"]')
    return qr && qr.innerHTML !== old
  }, current, { timeout: 40000 })
  const second = await decode(display)
  assert.notEqual(second.hash, first.hash)
  await other.goto(first.href)
  await other.getByText(/二维码无效或已过期/).waitFor()
  await snap(other, 'expired-qr')
  await go.click()
  await phone.getByRole('heading', { name: '签到成功' }).waitFor()
  await snap(phone, 'success')
  await write(phone, 'POST', submit, { token: pass.token, phone: phones[1], ...point }, 410)
  // 同一浏览器标签从失效的旧码再扫描本场新码，也必须重新验码。
  await other.goto(second.href)
  await field(other, 'phone').fill(phones[0])
  await btn(other, '定位并签到').click()
  await other.getByText(/已完成签到/).waitFor()
  console.log('PASS 30 秒自动换码、旧码拒绝、原凭证继续签到、同凭证重放与重复签到拒绝')

  async function issue() {
    const screen = await (await desktop.request.get(manager)).json()
    return (await (await write(other, 'POST', scan, { code: screen.qr.code }, 201)).json()).token
  }
  async function use(token, number) {
    return (await write(other, 'POST', submit, { token, phone: number, ...point })).status()
  }
  const token1 = await issue(), token2 = await issue(), token3 = await issue()
  assert.deepEqual((await Promise.all([use(token1, phones[1]), use(token2, phones[1])])).sort(), [201, 409])
  assert.deepEqual((await Promise.all([use(token3, phones[2]), use(token3, phones[3])])).sort(), [201, 410])
  await display.getByText(/已签到\s*3\s*\/\s*4/).waitFor()
  await btn(dialog, '查看签到记录').click()
  await dialog.getByText('139****1101').waitFor()
  await dialog.getByLabel('签到状态').selectOption({ label: '未签到' })
  await btn(dialog, '查询').click()
  await dialog.getByText('匹配 1 人').waitFor()
  assert.equal(await dialog.locator('tbody tr').count(), 1)
  await dialog.getByLabel('签到状态').selectOption({ label: '已签到' })
  await btn(dialog, '查询').click()
  await dialog.getByText('匹配 3 人').waitFor()
  assert.equal(await dialog.locator('tbody tr').count(), 3)
  assert.doesNotMatch(await dialog.innerText(), /1390000/)
  await snap(desktop, 'records')
  await desktop.setViewportSize(mobile.viewport)
  await snap(desktop, 'records-mobile')
  await btn(dialog, '返回签到管理').click()
  await svg(dialog).waitFor()
  await snap(desktop, 'manager-mobile')
  await desktop.setViewportSize({ width: 1366, height: 768 })
  const latest = await decode(dialog)
  const outstanding = await issue()
  await btn(dialog, '结束签到').click()
  await btn(dialog, '确认结束').click()
  await svg(dialog).waitFor({ state: 'detached' })
  await display.getByRole('heading', { name: '签到已结束' }).waitFor()
  assert.equal(await use(outstanding, phones[3]), 409)
  await write(other, 'POST', scan, { code: latest.hash.slice(1) }, 409)
  assert.equal((await (await desktop.request.get(manager)).json()).checkedInCount, 3)
  await btn(dialog, '重新设置签到').click()
  await btn(dialog, '开启签到').click()
  await svg(dialog).waitFor()
  assert.equal(await use(outstanding, phones[3]), 410)
  await write(other, 'POST', scan, { code: latest.hash.slice(1) }, 410)
  // 首次响应抵达前模拟剩余的 1 秒耗尽。下一次轮询走真实接口。
  const slow = observe(await browser.newPage({ storageState: await desktop.context().storageState() }))
  async function delayed(route) {
    const response = await route.fetch()
    const payload = await response.json()
    payload.serverTime = '2026-01-01T10:00:00'
    ;(payload.qr || payload).expiresAt = '2026-01-01T10:00:01'
    await new Promise(resolve => setTimeout(resolve, 1600))
    await route.fulfill({ response, json: payload })
  }
  await slow.route(manager, delayed, { times: 1 })
  await slow.goto(base + '/activities/' + id + '/checkin/display')
  await slow.locator('.stage').waitFor()
  assert.equal(await slow.locator('.scan h2').innerText(), '正在刷新二维码…')
  assert.equal(await svg(slow).count(), 0)
  await svg(slow).waitFor()
  await slow.goto(base)
  await slow.route(manager, delayed, { times: 1 })
  await btn(slow.locator('tbody tr').filter({ hasText: title }), '签到管理').click()
  await slow.getByText('正在刷新…', { exact: true }).waitFor()
  assert.equal(await svg(slow).count(), 0)
  await svg(slow).waitFor()
  const currentLink = await decode(slow)
  await other.route(scan, delayed, { times: 1 })
  await other.goto(currentLink.href)
  await other.getByText('临时签到凭证已过期，请重新扫码').waitFor()
  assert.equal(await field(other, 'phone').count(), 0)
  await slow.close()
  console.log('PASS 迟到的过期二维码在投屏、管理页都不展示，手机也不接受迟到的过期凭证')

  for (const seconds of [15, 60, 120]) {
    await btn(dialog, '修改设置').click()
    await interval.selectOption(String(seconds))
    const reply = desktop.waitForResponse(r => r.url() === manager && r.request().method() === 'PUT')
    await btn(dialog, '保存修改').click()
    const screen = await (await reply).json()
    assert.equal(screen.setting.refreshIntervalSeconds, seconds)
    assert.equal(Date.parse(screen.qr.expiresAt + '+08:00') - Date.parse(screen.serverTime + '+08:00'), seconds * 1000)
    await svg(dialog).waitFor()
    assert.ok((await decode(dialog)).hash.slice(1) === screen.qr.code)
  }
  console.log('PASS 四档间隔经管理页保存，二维码与服务端实际到期一致')

  const old = (await dashboard()).qr.code
  const pending = await issue()
  const remaining = (await (await desktop.request.get(url + '/registrations?checkedIn=false')).json()).items
  assert.equal(remaining.length, 1)
  const lastPhone = phones.find(number => number.endsWith(remaining[0].maskedPhone.slice(-4)))
  assert.ok(lastPhone)
  const reschedule = async minutes => write(desktop, 'PUT', url, {
    version: (await (await desktop.request.get(url)).json()).activity.version,
    name: title, typeId: types[0].id, description: '改期验收', location: '南校区 · G324 教室',
    startTime: local(-60), endTime: local(minutes), registrationDeadline: local(-70), capacity: 20
  }, 200)
  await reschedule(-5)
  assert.equal((await dashboard()).state, 'ENDED')
  await reschedule(150)
  const closed = await dashboard()
  assert.equal(closed.state, 'STOPPED')
  assert.equal(closed.qr, null)
  await write(other, 'POST', scan, { code: old }, 409)
  assert.equal(await use(pending, lastPhone), 409)
  const openedAgain = await (await write(desktop, 'PUT', manager, { ...closed.setting,
    version: closed.settingVersion, activityVersion: closed.activityVersion }, 200)).json()
  assert.equal(openedAgain.checkedInCount, 3)
  await write(other, 'POST', scan, { code: old }, 410)
  assert.equal(await use(pending, lastPhone), 410)
  assert.equal(await use(await issue(), lastPhone), 201)
  assert.equal((await dashboard()).checkedInCount, 4)
  console.log('PASS 活动改期不会自动重开；手动重开拒绝旧码、旧凭证，保留记录且新码可签')
  await cleanup()
  url = null
  await write(other, 'POST', scan, { code: latest.hash.slice(1) }, 404)
  assert.deepEqual(errors, [])
  console.log('PASS 并发唯一性、名单筛选与脱敏、结束后失效、重开不复活旧码、删除关闭签到')
} catch (e) {
  for (const [name, page] of Object.entries({ desktop, phone, other, display })) {
    if (page) await page.screenshot({ path: shots + '/failed-' + name + '.png', fullPage: true }).catch(() => {})
  }
  console.error('页面错误：', errors)
  throw e
} finally {
  try {
    if (url) await cleanup()
  } finally {
    await browser.close()
  }
}
