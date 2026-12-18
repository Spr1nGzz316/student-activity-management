// 真实本机 API、MySQL 与 Chrome。只创建和清理本轮活动，不访问雨云或地图供应商。
import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { mkdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const port = Number(process.env.ACTIVITY_TEST_PORT || 5173)
const password = process.env.ADMIN_TEST_PASSWORD
assert.ok(Number.isInteger(port) && port >= 1024 && port <= 65535 && password, '请使用本机隔离库，设置 ADMIN_TEST_PASSWORD')
const base = 'http://127.0.0.1:' + port
const api = base + '/api/activities'
const title = '乐观锁浏览器验收 ' + randomUUID().slice(0, 8)
const minute = offset => new Date(Date.now() + (480 + offset) * 60_000).toISOString().slice(0, 16)
const output = new URL('./coverage/optimistic-lock/', import.meta.url)
mkdirSync(output, { recursive: true })
const browser = await chromium.launch({ channel: 'chrome' })
const tabs = []
const errors = []
const btn = (area, name) => area.getByRole('button', { name, exact: true })
const field = (area, name) => area.locator('[name="' + name + '"]')
const row = page => page.locator('tbody tr').filter({ hasText: title })
const sheet = page => page.getByRole('dialog')
const file = name => ({ name, mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.7\n%%EOF') })
let url, manage, a
async function login() {
  const p = await browser.newPage({ viewport: { width: 1280, height: 780 }, locale: 'zh-CN' })
  tabs.push(p)
  p.setDefaultTimeout(12000)
  p.on('pageerror', error => errors.push(error.name))
  await p.route('**/*', route => new URL(route.request().url()).origin === base ? route.continue() : route.abort())
  await p.goto(base)
  await p.fill('#username', 'admin')
  await p.fill('#password', password)
  await p.locator('button.primary').click()
  await btn(p, '创建活动').waitFor()
  return p
}
async function write(page, method, address, options) {
  const csrf = await page.request.get(base + '/api/auth/csrf')
  assert.equal(csrf.status(), 200)
  return page.request.fetch(address, { method, headers: { 'X-CSRF-TOKEN': (await csrf.json()).token }, ...options })
}
async function details(page, address = url) {
  const r = await page.request.get(address)
  assert.equal(r.status(), 200, '回读本轮活动或签到设置失败')
  return r.json()
}
async function shot(page, name) {
  await page.screenshot({ path: fileURLToPath(new URL(name + '.png', output)) })
}
async function update(page, button, method, endpoint, status, code) {
  const got = page.waitForResponse(r => r.url() === endpoint && r.request().method() === method)
  await btn(sheet(page), button).click()
  const r = await got.catch(async error => {
    const hints = await sheet(page).evaluate(d => ({
      invalid: [...d.querySelectorAll(':invalid')].map(x => [x.name, x.validationMessage]),
      notices: [...d.querySelectorAll('[role=alert]')].map(x => x.textContent)
    })).catch(() => null)
    throw new Error('No expected ' + method + ' from ' + button + ': ' + JSON.stringify(hints), { cause: error })
  })
  assert.equal(r.status(), status)
  if (code) assert.equal((await r.json()).code, code)
  return r
}
const selectAttachment = (page, name) => sheet(page).locator('input[type=file]').setInputFiles(file(name))
const removeAttachment = async (page, name) => btn(sheet(page).locator('.file-line').filter({ hasText: name }), '移除').click()
async function firstDraft(page, radius, latitude, longitude) {
  const dialog = sheet(page)
  await field(dialog, 'radiusMeters').fill(String(radius))
  await btn(dialog, '现在开始').click()
  await dialog.locator('summary').filter({ hasText: '手动输入坐标' }).click()
  await field(dialog, 'latitude').fill(String(latitude))
  await field(dialog, 'longitude').fill(String(longitude))
  await field(dialog, 'refreshIntervalSeconds').selectOption('120')
}
async function loadAndReapply(page) {
  await btn(sheet(page), '查看最新值').click()
  await btn(sheet(page), '把我的改动应用到最新表单').click()
  await sheet(page).getByText(/已应用到最新表单，尚未保存/).waitFor()
}

try {
  a = await login()
  const b = await login()
  const session = async page => (await page.context().cookies()).find(c => c.name === 'ACTIVITY_SESSION')?.value
  assert.ok(await session(a))
  assert.ok(await session(b))
  assert.notEqual(await session(a), await session(b), '甲乙必须是独立管理员会话')
  const types = await details(a, api + '/types')
  const fields = { name: title, typeId: types[0].id, capacity: 100, description: '隔离库浏览器验收',
    location: 'G324', startTime: minute(-50), endTime: minute(130), registrationDeadline: minute(-60) }
  const init = file('原附件.pdf')
  const jsonPart = data => ({ name:'activity.json', mimeType:'application/json', buffer:Buffer.from(JSON.stringify(data)) })
  const made = await write(a, 'POST', api, { multipart: { activity: jsonPart(fields), attachments: init } })
  assert.equal(made.status(), 201)
  const original = await made.json()
  url = api + '/' + original.activity.id
  manage = url + '/checkin'
  const absent = await write(a, 'PUT', url, { data: fields })
  assert.equal(absent.status(), 400)
  const missingAttach = await write(a, 'PUT', url, { multipart: {
    activity: jsonPart(fields), attachments: file('无版本附件.pdf')
  } })
  assert.equal(missingAttach.status(), 400)
  assert.deepEqual((await details(a)).attachments, original.attachments)

  await b.reload()
  await btn(row(b), '编辑').click()
  await field(sheet(b), 'capacity').fill('200')
  await removeAttachment(b, '原附件.pdf')
  await selectAttachment(b, '乙草稿附件.pdf')
  const changed = await write(a, 'PUT', url, { multipart: {
    activity: jsonPart({ ...fields, version: original.activity.version, location: 'G328' }), attachments: file('甲新增附件.pdf')
  } })
  assert.equal(changed.status(), 200)
  const committed = await changed.json()
  let writes = 0
  b.on('request', r => { if (r.url() === url && r.method() === 'PUT') writes++ })
  await update(b, '保存修改', 'PUT', url, 409, 'ACTIVITY_VERSION_CONFLICT')
  await sheet(b).getByText('这场活动已被修改，未保存本次草稿').waitFor()
  assert.equal(await btn(sheet(b), '保存修改').isDisabled(), true)
  assert.equal(await field(sheet(b), 'capacity').inputValue(), '200')
  assert.equal(await field(sheet(b), 'location').inputValue(), 'G324')
  await sheet(b).getByText('乙草稿附件.pdf').waitFor()
  assert.deepEqual((await details(a)).attachments, committed.attachments)
  await btn(sheet(b), '查看最新值').click()
  await sheet(b).getByRole('table', { name:'草稿与最新值对照' }).getByText('G328', { exact: true }).waitFor()
  await b.setViewportSize({ width: 375, height: 812 })
  assert.ok(await sheet(b).locator('.sheet-body').evaluate(el => el.scrollWidth <= el.clientWidth + 1))
  await shot(b, '01-activity-conflict')
  await btn(sheet(b), '把我的改动应用到最新表单').click()
  assert.equal(writes, 1, '仅把草稿应用到新版表单不会写入')
  assert.equal(await field(sheet(b), 'capacity').inputValue(), '200')
  assert.equal(await field(sheet(b), 'location').inputValue(), 'G328')
  await sheet(b).getByText('乙草稿附件.pdf').waitFor()
  await sheet(b).getByText('甲新增附件.pdf').waitFor()
  const updated = await (await update(b, '保存修改', 'PUT', url, 200)).json()
  assert.equal(updated.activity.version, committed.activity.version + 1)
  assert.equal(updated.activity.capacity, 200)
  assert.equal(updated.activity.location, 'G328')
  assert.deepEqual(updated.attachments.map(x => x.name).sort(), ['乙草稿附件.pdf', '甲新增附件.pdf'].sort())
  await sheet(b).waitFor({ state:'hidden' })
  console.log('PASS 活动编辑：缺版本拒绝（JSON 与附件）；旧窗口 409 保留表单与附件；手动应用再保存保留双方修改')

  assert.equal((await write(a, 'POST', url + '/publish', { data: { version: updated.activity.version } })).status(), 200)
  for (const p of [a, b]) {
    await p.reload()
    await btn(row(p), '签到管理').click()
    await field(sheet(p), 'radiusMeters').waitFor()
  }
  const initial = await details(a, manage)
  assert.equal(initial.settingVersion, 0)
  await firstDraft(a, 135, 34, 108)
  await firstDraft(b, 230, 34.125, 108.25)
  const polled = b.waitForResponse(async r => r.url() === manage && r.request().method() === 'GET' &&
    r.ok() && (await r.json()).settingVersion > 0)
  const first = await (await update(a, '开启签到', 'PUT', manage, 200)).json()
  assert.equal(first.settingVersion, 1)
  await polled
  const staleOpen = await update(b, '保存修改', 'PUT', manage, 409, 'CHECKIN_VERSION_CONFLICT')
  assert.deepEqual([staleOpen.request().postDataJSON().version, staleOpen.request().postDataJSON().activityVersion],
    [0, initial.activityVersion], '轮询不能提升草稿版本')
  assert.equal(await field(sheet(b), 'radiusMeters').inputValue(), '230')
  assert.equal(await field(sheet(b), 'latitude').inputValue(), '34.125')
  assert.equal((await details(a, manage)).setting.radiusMeters, 135)
  await btn(sheet(b), '查看最新值').click()
  await sheet(b).getByRole('table', { name:'草稿与最新值对照' }).getByText('135', { exact: true }).waitFor()
  await shot(b, '02-checkin-first-conflict')
  await btn(sheet(b), '把我的改动应用到最新表单').click()
  assert.equal((await details(a, manage)).settingVersion, first.settingVersion)
  const radius = await (await update(b, '保存修改', 'PUT', manage, 200)).json()
  assert.equal(radius.setting.radiusMeters, 230)
  assert.equal(radius.setting.latitude, 34.125)
  assert.equal(radius.setting.longitude, 108.25)
  console.log('PASS 签到首次创建：两个从空状态打开的表单，轮询不改绑定版本；冲突后确认最新值，坐标及半径保留')

  await btn(sheet(b), '修改设置').click()
  await field(sheet(b), 'radiusMeters').fill('310')
  // 独立窗口停止；本窗口仍持有以前的版本与草稿。
  const stopping = await details(a, manage)
  const stopped = await write(a, 'POST', manage + '/stop', { data: {
    version: stopping.settingVersion, activityVersion: stopping.activityVersion
  } })
  assert.equal(stopped.status(), 200)
  const stoppedState = await stopped.json()
  assert.equal(stoppedState.state, 'STOPPED')
  await btn(sheet(b), '开启签到').waitFor()
  await update(b, '开启签到', 'PUT', manage, 409, 'CHECKIN_VERSION_CONFLICT')
  assert.equal(await field(sheet(b), 'radiusMeters').inputValue(), '310')
  assert.equal((await details(a, manage)).state, 'STOPPED')
  await loadAndReapply(b)
  assert.equal((await details(a, manage)).state, 'STOPPED')
  assert.equal((await details(a, manage)).settingVersion, stoppedState.settingVersion)
  await btn(sheet(b), '现在开始').click()
  const opened = await (await update(b, '开启签到', 'PUT', manage, 200)).json()
  assert.equal(opened.setting.radiusMeters, 310)
  assert.equal(opened.state, 'OPEN')
  console.log('PASS 停止后旧保存不能重开；只读和应用草稿不重开，手动保存才生效')

  await btn(sheet(b), '结束签到').click()
  const current = await details(a, manage)
  const settingChanged = await write(a, 'PUT', manage, { data: {
    ...current.setting, version: current.settingVersion, activityVersion: current.activityVersion, radiusMeters: 320
  } })
  assert.equal(settingChanged.status(), 200)
  await update(b, '确认结束', 'POST', manage + '/stop', 409, 'CHECKIN_VERSION_CONFLICT')
  assert.equal((await details(a, manage)).state, 'OPEN')
  await btn(sheet(b), '查看最新值').click()
  await btn(sheet(b), '按最新设置继续确认').click()
  assert.equal((await details(a, manage)).state, 'OPEN')
  await update(b, '确认结束', 'POST', manage + '/stop', 200)
  assert.equal((await details(a, manage)).state, 'STOPPED')
  assert.deepEqual(errors, [])
  console.log('PASS 旧停止确认不得终止新设置；查看最新设置后仍须二次确认')
} finally {
  try {
    if (url && a) {
      const existing = await a.request.get(url)
      if (existing.status() !== 404) {
        assert.equal(existing.status(), 200)
        const { activity } = await existing.json()
        assert.equal(activity.name, title, '仅清理本轮活动')
        const removed = await write(a, 'DELETE', url, { data: { version: activity.version } })
        assert.equal(removed.status(), 204)
      }
    }
  } finally {
    await browser.close()
  }
}
