// 本机 Chrome 回归：慢网用浏览器模拟，另外验证本轮创建的真实本机活动；不访问公网。
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { setTimeout as wait } from 'node:timers/promises'
import { chromium } from 'playwright-core'

const port = process.env.ACTIVITY_TEST_PORT || '5173'
if (!/^\d{1,5}$/.test(port)) throw new Error('请指定本机前端端口')
const mockOnly = process.env.ACTIVITY_REVIEW_MOCK_ONLY === '1'
let base = 'http://127.0.0.1:' + port, vite
const browser = await chromium.launch({ channel: 'chrome' })
const btn = (page, name) => page.getByRole('button', { name, exact: true })
const field = (page, name) => page.locator('[name="' + name + '"]')
const qrSelector = 'svg[aria-label="动态签到二维码"]'
const local = offset => new Date(Date.now() + (480 + offset) * 60000).toISOString().slice(0, 16)
const errors = []

async function write(page, path, method, data, expected = 200) {
  const token = (await (await page.request.get(base + '/api/auth/csrf')).json()).token
  const response = await page.request.fetch(base + path, { method, headers: { 'X-CSRF-TOKEN': token }, data })
  assert.equal(response.status(), expected)
  return response
}

async function verify(label, action) {
  const admin = await browser.newPage({ permissions: ['geolocation'],
    geolocation: { latitude: 34, longitude: 108 } })
  const pages = [admin]
  let item, fixtureName
  try {
    const password = process.env.ADMIN_TEST_PASSWORD ||
      readFileSync('../backend/application-local.properties', 'utf8').match(/^app\.initial-password=(.+)$/m)?.[1]
    if (!password) throw new Error('请设置 ADMIN_TEST_PASSWORD')
    await admin.goto(base)
    await admin.fill('#username', 'admin')
    await admin.fill('#password', password)
    await admin.click('button.primary')
    await btn(admin, '创建活动').waitFor()
    const activityTypes = await (await admin.request.get(base + '/api/activities/types')).json()
    const name = fixtureName = '签到并发回归 ' + randomUUID().slice(0, 8)
    const form = { name, typeId: activityTypes[0].id, description: '隔离测试', location: 'G324',
      startTime: local(-60), endTime: local(120), registrationDeadline: local(-70), capacity: 5 }
    const row = (await (await write(admin, '/api/activities', 'POST', form, 201)).json()).activity
    item = '/api/activities/' + row.id
    const published = (await (await write(admin, item + '/publish', 'POST', { version: row.version })).json()).activity
    const code = published.publicCode
    const manage = item + '/checkin'
    const setting = { opensAt: local(-15), closesAt: local(80), latitude: 34, longitude: 108,
      radiusMeters: 100, refreshIntervalSeconds: 120 }
    const screen = await (await write(admin, manage, 'PUT', { ...setting, version: 0, activityVersion: published.version })).json()
    const openPage = async (signedIn = true) => {
      const page = await browser.newPage(signedIn ? { storageState: await admin.context().storageState() } : {})
      pages.push(page)
      return page
    }
    const editor = await openPage()
    const reschedule = async offset => {
      const latest = await (await editor.request.get(base + item)).json()
      return write(editor, item, 'PUT', { ...form, endTime: local(offset), version: latest.activity.version })
    }
    const dashboard = async () => (await editor.request.get(base + manage)).json()
    await action({ admin, name, screen, setting, manage, dashboard, code, id: row.id, openPage, reschedule })
    console.log('PASS ' + label)
  } catch (e) {
    errors.push(label + ': ' + e.message.replace(/[A-Za-z0-9_-]{32,}/g, '[redacted]'))
  } finally {
    if (item) {
      const existing = await admin.request.get(base + item)
      if (existing.status() !== 404) {
        assert.equal(existing.status(), 200)
        const a = (await existing.json()).activity
        assert.equal(a.name, fixtureName, '仅清理本轮活动')
        await write(admin, item, 'DELETE', { version: a.version }, 204)
      }
    }
    await Promise.all(pages.map(page => page.close()))
  }
}

const mockItem = {
  id: 42, name: '慢网模拟活动', typeId: 1, typeName: '讲座', location: '测试地点', publicCode: 'network-test-42',
  startTime: '2026-12-15T10:00:00', endTime: '2026-12-15T14:00:00', publishedAt: '2026-12-14T10:00:00',
  registrationDeadline: '2026-12-14T22:00:00', registeredCount: 0, capacity: 10, status: 'CLOSED'
}
const mockUrl = '/api/activities/42/checkin'
const projectionUrl = '/activities/42/checkin/display'
const mockSetting = { opensAt: mockItem.startTime, closesAt: mockItem.endTime, radiusMeters: 100,
  latitude: 34, longitude: 108, refreshIntervalSeconds: 120 }
const stopped = { ...mockItem, state: 'STOPPED', qr: null, serverTime: '2026-12-15T12:00:00',
  setting: { ...mockSetting, version: 2 }, settingVersion: 2, activityVersion: 3, checkedInCount: 0 }
const opened = { ...stopped, state: 'OPEN', qr: { expiresAt: '2026-12-15T12:02:00', code: 'mock-open-token' } }
const slowHint = /网络较慢/
function signal() {
  let resolve
  const promise = new Promise(done => { resolve = done })
  return { resolve, promise }
}
async function within(promise, ms, reason) {
  let timer
  try {
    return await Promise.race([promise, new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error(reason)), ms)
    })])
  } finally { clearTimeout(timer) }
}
async function verifyMock(label, action) {
  const page = await browser.newPage()
  const pageErrors = []
  page.on('pageerror', e => pageErrors.push(e.message))
  try {
    await page.addInitScript(selector => {
      window.qrAppearance = false
      new MutationObserver(records => {
        // 包括被同一帧快速添加、删除的二维码节点，避免只看最终 DOM。
        if (document.querySelector(selector) || records.some(record => [...record.addedNodes]
          .some(node => node.matches?.(selector) || node.querySelector?.(selector)))) window.qrAppearance = true
      }).observe(document, { childList: true, subtree: true })
    }, qrSelector)
    await page.route('**/*', route => {
      const { origin, pathname } = new URL(route.request().url())
      if (origin !== base) return route.abort()
      const json = pathname === '/api/auth/me' ? { username: 'mock', displayName: '模拟管理员' }
        : pathname === '/api/auth/csrf' ? { token: 'mock-csrf' }
        : pathname === '/api/activities/types' ? [{ id: 1, name: '讲座' }]
        : pathname === '/api/activities' ? { items: [mockItem], page: 1, pageSize: 8, total: 1 }
        : pathname === '/api/activities/42' ? { activity: mockItem }
        : pathname === '/api/activities/42/registrations' ? { total: 0, items: [], registeredCount: 0, checkedInCount: 0 }
        : null
      if (json) return route.fulfill({ json })
      if (pathname.startsWith('/api/')) return route.abort()
      return route.continue()
    })
    await action(page)
    assert.deepEqual(pageErrors, [])
    console.log('PASS ' + label)
  } catch (e) {
    errors.push(label + ': ' + e.message.replace(/[A-Za-z0-9_-]{32,}/g, '[redacted]'))
  } finally {
    await page.close()
  }
}

async function slowNetwork() {
  await verifyMock('两个 5200ms HTTP 200 响应都返回后退出首次加载，随后快速响应恢复', async page => {
    const received = signal(), release = signal()
    let requested = 0, returned = 0, active = 0, maxActive = 0
    await page.route(base + mockUrl, async route => {
      const responseIndex = ++requested
      maxActive = Math.max(maxActive, ++active)
      try {
        if (responseIndex <= 2) await wait(5200)
        else await release.promise
        await route.fulfill({ json: stopped })
        if (++returned === 2) received.resolve()
      } finally { active-- }
    })
    await page.goto(base + projectionUrl)
    try {
      await within(received.promise, 16000, '未收到两条各延迟 5200ms 的响应')
      assert.equal(await page.getByText('正在获取活动信息…', { exact: true }).count(), 0,
        '两条 HTTP 200 都已返回，不能仍显示首次加载')
      await page.getByText(slowHint).waitFor({ timeout: 1500 })
      await btn(page, '重新加载').waitFor({ timeout: 1500 })
      assert.equal(maxActive, 1)
      assert.equal(await page.evaluate(() => window.qrAppearance), false)
    } finally { release.resolve() }
    await page.getByRole('heading', { name: '签到已结束', exact: true }).waitFor({ timeout: 8000 })
    assert.equal(await page.getByText(slowHint).count(), 0)
  })

  for (const manual of [true, false]) {
    await verifyMock(manual ? '挂起请求可在硬超时前手动取消和重试' : '无人操作时硬超时也会取消挂起请求并恢复', async page => {
      const release = signal(), canceled = signal()
      let reads = 0
      page.on('requestfailed', req => { if (req.url() === base + mockUrl) canceled.resolve() })
      await page.route(base + mockUrl, async route => {
        if (++reads !== 1) return route.fulfill({ json: stopped })
        await release.promise
        await route.abort().catch(() => {}) // 浏览器可能已主动关闭这次网络请求。
      })
      await page.goto(base + projectionUrl)
      try {
        await page.getByText(slowHint).waitFor({ timeout: 7000 })
        await btn(page, '重新加载').waitFor({ timeout: 1000 })
        if (manual) {
          assert.equal(reads, 1, '用户应能主动替换仍在途的读取')
          await btn(page, '重新加载').click()
        }
        await within(canceled.promise, 7000, '挂起读取没有被取消')
        await page.getByRole('heading', { name: '签到已结束', exact: true }).waitFor({ timeout: 4000 })
        assert.equal(reads, 2)
        assert.equal(await page.getByText(slowHint).count(), 0)
        assert.equal(await page.evaluate(() => window.qrAppearance), false)
      } finally { release.resolve() }
    })
  }

  await verifyMock('新 STOPPED 确认后旧 OPEN 才返回，二维码从未闪现', async page => {
    const release = signal()
    let reads = 0
    // 模拟一次底层无法物理取消的旧网络响应；它确实会在新快照之后送到浏览器。
    await page.addInitScript(path => {
      const realFetch = window.fetch.bind(window)
      let first = true
      window.fetch = (url, options) => {
        if (first && url === path) {
          first = false
          return realFetch(url, { ...options, signal: undefined })
        }
        return realFetch(url, options)
      }
    }, mockUrl)
    await page.route(base + mockUrl, async route => {
      if (++reads === 1) {
        await release.promise
        return route.fulfill({ json: opened })
      }
      return route.fulfill({ json: stopped })
    })
    await page.goto(base + projectionUrl)
    try {
      await page.getByText(slowHint).waitFor({ timeout: 7000 })
      await btn(page, '重新加载').click()
      await page.getByRole('heading', { name: '签到已结束', exact: true }).waitFor({ timeout: 4000 })
      const old = page.waitForResponse(async response => response.url() === base + mockUrl &&
        (await response.json()).state === 'OPEN', { timeout: 3000 })
      release.resolve()
      assert.equal((await old).status(), 200)
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
      assert.equal(await page.getByRole('heading', { name: '签到已结束', exact: true }).count(), 1)
      assert.equal(await page.evaluate(() => window.qrAppearance), false)
    } finally { release.resolve() }
  })

  await verifyMock('管理页返回并手动重试保留全部未保存字段，失败写入不重放', async page => {
    const release = signal()
    let reads = 0, writes = 0
    await page.route(base + mockUrl, async route => {
      if (route.request().method() === 'PUT') {
        writes++
        const { version, activityVersion } = route.request().postDataJSON()
        assert.deepEqual({ version, activityVersion }, { version: 2, activityVersion: 3 })
        return route.fulfill({ status: 503, json: {} })
      }
      if (++reads !== 2) return route.fulfill({ json: opened })
      await release.promise
      await route.abort().catch(() => {})
    })
    await page.goto(base)
    const dialog = page.getByRole('dialog')
    await btn(page, '签到管理').click()
    await btn(dialog, '修改设置').click()
    const draft = { opensAt: '2026-12-15T10:15', closesAt: '2026-12-15T13:45', latitude: '34.125',
      longitude: '108.25', radiusMeters: '230', refreshIntervalSeconds: '60' }
    await dialog.locator('summary').click()
    for (const [name, value] of Object.entries(draft)) {
      if (name === 'refreshIntervalSeconds') await field(dialog, name).selectOption(value)
      else await field(dialog, name).fill(value)
    }
    await btn(dialog, '查看签到记录').click()
    await btn(dialog, '返回签到管理').click()
    try {
      await dialog.getByText(slowHint).waitFor({ timeout: 7000 })
      assert.equal(await btn(dialog, '保存修改').isDisabled(), true)
      await btn(dialog, '重新加载').click()
      await dialog.getByText(slowHint).waitFor({ state: 'detached', timeout: 3000 })
      for (const [name, value] of Object.entries(draft)) assert.equal(await field(dialog, name).inputValue(), value)
      assert.equal(writes, 0)
    } finally { release.resolve() }
    const refreshed = page.waitForResponse(r => r.url() === base + mockUrl && r.request().method() === 'GET',
      { timeout: 4000 })
    await btn(dialog, '保存修改').click()
    await dialog.getByText('暂时无法完成操作，请稍后重试', { exact: true }).waitFor()
    assert.equal((await refreshed).status(), 200)
    assert.equal(writes, 1)
    for (const [name, value] of Object.entries(draft)) assert.equal(await field(dialog, name).inputValue(), value)
  })
}

async function realBackend() {
  await verify('超时返回的旧窗口快照不能恢复已撤销的二维码', async ({ id, manage, openPage, reschedule }) => {
    const projection = await openPage()
    await projection.addInitScript(selector => {
      window.staleQrDisplayed = false
      new MutationObserver(() => {
        if (document.querySelector(selector)) window.staleQrDisplayed = true
      }).observe(document, { childList: true, subtree: true })
    }, qrSelector)
    let caught
    const captured = new Promise(resolve => { caught = resolve })
    let release
    const releaseOld = new Promise(resolve => { release = resolve })
    await projection.route(base + manage, async route => {
      const response = await route.fetch()
      const old = await response.json()
      caught(old)
      await releaseOld
      await route.fulfill({ response, json: old })
    }, { times: 1 })
    await projection.goto(base + '/activities/' + id + '/checkin/display')
    try {
      const previous = await Promise.race([captured, wait(5000).then(() => { throw new Error('没有捕获投屏请求') })])
      assert.equal(previous.state, 'OPEN')
      assert.ok(Date.parse(previous.qr.expiresAt) - Date.parse(previous.serverTime) > 10000)
      await reschedule(-5)
      await wait(5200)
    } finally {
      release()
    }
    await projection.getByRole('heading', { name: '签到已结束' }).waitFor({ timeout: 12000 })
    assert.equal(await projection.evaluate(() => window.staleQrDisplayed), false, '放弃旧快照之前不应闪现旧码')
    assert.equal(await projection.locator(qrSelector).count(), 0)
  })

  await verify('返回签到管理立即重验，不重新挂载上一轮的码或采纳在途旧响应', async ({
    admin, name, manage, reschedule
  }) => {
    await admin.reload()
    await btn(admin.locator('tbody tr').filter({ hasText: name }), '签到管理').click()
    const dialog = admin.getByRole('dialog')
    await dialog.locator(qrSelector).waitFor()
    await btn(dialog, '查看签到记录').click()
    await admin.evaluate(selector => {
      window.qrAfterReturn = false
      new MutationObserver(() => {
        if (document.querySelector(selector)) window.qrAfterReturn = true
      }).observe(document, { childList: true, subtree: true })
    }, qrSelector)
    let captured
    let release
    const waiting = new Promise(resolve => { captured = resolve })
    const gate = new Promise(resolve => { release = resolve })
    await admin.route(base + manage, async route => {
      const response = await route.fetch()
      const old = await response.json()
      captured(old)
      await gate
      await route.fulfill({ response, json: old })
    }, { times: 1 })
    try {
      const old = await Promise.race([waiting, wait(8000).then(() => { throw new Error('未截到在途轮询') })])
      assert.equal(old.state, 'OPEN')
      assert.ok(old.qr.code)
      await reschedule(-5)
      await btn(dialog, '返回签到管理').click()
      // 让首次返回还在原五秒期限内，确保不是上一个超时快照测试的同一情况。
      await wait(300)
    } finally {
      release()
    }
    await dialog.getByRole('heading', { name: '签到已结束', exact: true }).waitFor({ timeout: 12000 })
    assert.equal(await admin.evaluate(() => window.qrAfterReturn), false, '回到管理页期间不应闪现上一轮的二维码')
    assert.equal(await dialog.locator(qrSelector).count(), 0)
  })

  await verify('记录页期间由另窗结束再恢复，草稿保留且按新截止时间校验', async ({
    admin, name, manage, setting, dashboard, reschedule
  }) => {
    await admin.reload()
    await btn(admin.locator('tbody tr').filter({ hasText: name }), '签到管理').click()
    const dialog = admin.getByRole('dialog')
    await btn(dialog, '修改设置').click()
    const savedDraft = { opensAt: local(-3), closesAt: local(95), radiusMeters: '230', refreshIntervalSeconds: '60',
      latitude: '34.125', longitude: '108.25' }
    await dialog.locator('summary').filter({ hasText: '手动输入坐标' }).click()
    for (const [key, value] of Object.entries(savedDraft)) {
      if (key === 'refreshIntervalSeconds') await field(dialog, key).selectOption(value)
      else await field(dialog, key).fill(value)
    }
    await btn(dialog, '查看签到记录').click()
    async function afterReschedule(offset, state) {
      const received = admin.waitForResponse(async response =>
        response.url() === base + manage && response.ok() && (await response.json()).state === state)
      await reschedule(offset)
      await received
    }
    await afterReschedule(-5, 'ENDED')
    await afterReschedule(50, 'STOPPED')
    await btn(dialog, '返回签到管理').click()
    assert.equal(await field(dialog, 'radiusMeters').count(), 1, '恢复后应显示原编辑草稿')
    for (const [key, value] of Object.entries(savedDraft)) assert.equal(await field(dialog, key).inputValue(), value)
    assert.equal((await dashboard()).setting.radiusMeters, setting.radiusMeters)
    await btn(dialog, '开启签到').click()
    await dialog.getByText('签到不能晚于活动结束时间').waitFor()
    assert.equal((await dashboard()).state, 'STOPPED')
    const correctedEnd = local(35)
    await field(dialog, 'closesAt').fill(correctedEnd)
    const rejected = admin.waitForResponse(r => r.url() === base + manage && r.request().method() === 'PUT')
    await btn(dialog, '开启签到').click()
    assert.equal((await rejected).status(), 409)
    await dialog.getByText('签到设置或活动已被修改，未保存本次草稿').waitFor()
    assert.equal(await field(dialog, 'closesAt').inputValue(), correctedEnd)
    await btn(dialog, '查看最新值').click()
    await btn(dialog, '把我的改动应用到最新表单').click()
    assert.equal((await dashboard()).state, 'STOPPED', '应用到表单不会自动保存')
    assert.equal(await field(dialog, 'closesAt').inputValue(), correctedEnd)
    await btn(dialog, '开启签到').click()
    await dialog.locator(qrSelector).waitFor()
    const after = await dashboard()
    assert.equal(after.setting.refreshIntervalSeconds, Number(savedDraft.refreshIntervalSeconds))
    assert.equal(after.setting.radiusMeters, Number(savedDraft.radiusMeters))
    assert.equal(after.setting.latitude, Number(savedDraft.latitude))
  })

  await verify('手机系统时钟回拨不会延长签到凭证倒计时', async ({ code, screen, openPage }) => {
    const phone = await openPage(false)
    await phone.route(base + '/api/public/activities/' + code + '/checkin/scan', async route => {
      const r = await route.fetch()
      const json = await r.json()
      json.expiresAt = '2026-01-01T10:00:02'
      json.serverTime = '2026-01-01T10:00:00'
      await route.fulfill({ response: r, json })
    }, { times: 1 })
    await phone.goto(base + '/events/' + code + '/checkin#' + screen.qr.code)
    await field(phone, 'phone').waitFor()
    await phone.evaluate(() => {
      const now = Date.now.bind(Date)
      Date.now = () => now() - 3600000
    })
    await phone.getByText('临时签到凭证已过期，请重新扫码').waitFor({ timeout: 3000 })
    assert.equal(await field(phone, 'phone').count(), 0)
  })
}

try {
  if (mockOnly) {
    const { createServer } = await import('vite')
    vite = await createServer({ logLevel: 'error', server: { host: '127.0.0.1', port: 5297, strictPort: false, hmr: false } })
    await vite.listen()
    base = 'http://127.0.0.1:' + vite.httpServer.address().port
  }
  await slowNetwork()
  if (!mockOnly) await realBackend()
} finally {
  await browser.close()
  await vite?.close()
}
for (const failure of errors) console.error('FAIL ' + failure)
if (errors.length) process.exitCode = 1
