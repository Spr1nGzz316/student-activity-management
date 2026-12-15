// 本机 Chrome 回归：两个独立窗口操作本轮创建的活动；不访问公网。
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { setTimeout as wait } from 'node:timers/promises'
import { chromium } from 'playwright-core'

const port = process.env.ACTIVITY_TEST_PORT || '5173'
if (!/^\d{1,5}$/.test(port)) throw new Error('请指定本机前端端口')
const base = 'http://127.0.0.1:' + port
const password = process.env.ADMIN_TEST_PASSWORD ||
  readFileSync('../backend/application-local.properties', 'utf8').match(/^app\.initial-password=(.+)$/m)?.[1]
if (!password) throw new Error('请设置 ADMIN_TEST_PASSWORD')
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
  let item
  try {
    await admin.goto(base)
    await admin.fill('#username', 'admin')
    await admin.fill('#password', password)
    await admin.click('button.primary')
    await btn(admin, '创建活动').waitFor()
    const activityTypes = await (await admin.request.get(base + '/api/activities/types')).json()
    const name = '签到并发回归 ' + randomUUID().slice(0, 8)
    const form = { name, typeId: activityTypes[0].id, description: '隔离测试', location: 'G324',
      startTime: local(-60), endTime: local(120), registrationDeadline: local(-70), capacity: 5 }
    const row = (await (await write(admin, '/api/activities', 'POST', form, 201)).json()).activity
    item = '/api/activities/' + row.id
    const code = (await (await write(admin, item + '/publish', 'POST', {})).json()).activity.publicCode
    const manage = item + '/checkin'
    const setting = { opensAt: local(-15), closesAt: local(80), latitude: 34, longitude: 108,
      radiusMeters: 100, refreshIntervalSeconds: 120 }
    const screen = await (await write(admin, manage, 'PUT', setting)).json()
    const openPage = async (signedIn = true) => {
      const page = await browser.newPage(signedIn ? { storageState: await admin.context().storageState() } : {})
      pages.push(page)
      return page
    }
    const editor = await openPage()
    const reschedule = offset => write(editor, item, 'PUT', { ...form, endTime: local(offset) })
    const dashboard = async () => (await editor.request.get(base + manage)).json()
    await action({ admin, name, screen, setting, manage, dashboard, code, id: row.id, openPage, reschedule })
    console.log('PASS ' + label)
  } catch (e) {
    errors.push(label + ': ' + e.message.replace(/[A-Za-z0-9_-]{32,}/g, '[redacted]'))
  } finally {
    if (item) await write(admin, item, 'DELETE', undefined, 204)
    await Promise.all(pages.map(page => page.close()))
  }
}

try {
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
    await field(dialog, 'closesAt').fill(local(35))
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
} finally {
  await browser.close()
}
for (const failure of errors) console.error('FAIL ' + failure)
if (errors.length) process.exitCode = 1
