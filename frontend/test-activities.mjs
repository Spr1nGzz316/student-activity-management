// 默认使用本机。仅在明确传入 --server 和密码时测试云端。只清理本轮创建的活动。
import { chromium } from 'playwright-core'
import { readFileSync, mkdirSync } from 'node:fs'
import { randomUUID } from 'node:crypto'
import assert from 'node:assert/strict'
import jsQR from 'jsqr'

const remote = process.argv[2] === '--server'
if (process.argv.length !== (remote ? 4 : 2)) throw new Error('用法：node test-activities.mjs [--server https://主机地址]')
const base = remote ? process.argv[3].replace(/\/$/, '') : 'http://127.0.0.1:5173'
if (remote && (new URL(base).protocol !== 'https:' || new URL(base).origin !== base)) {
  throw new Error('请提供完整的 HTTPS 站点地址，不含路径或登录信息')
}
const password = process.env.ADMIN_TEST_PASSWORD || (!remote &&
  readFileSync('../backend/application-local.properties', 'utf8').match(/^app\.initial-password=(.+)$/m)?.[1])
if (!password) throw new Error('请设置 ADMIN_TEST_PASSWORD')
const tag = randomUUID().slice(0, 8)
const title = '校园摄影与光影构图 · ' + tag
const firstPhone = '13900001001'
const samePhone = firstPhone.slice(0, 3) + '-' + firstPhone.slice(3, 7) + '-' + firstPhone.slice(7)
const day = new Date(Date.now() + 7 * 86400000).toISOString().slice(0, 10)
const api = base + '/api/activities'
const browser = await chromium.launch({ channel: 'chrome' })
const admin = await browser.newPage({ viewport: { width: 1366, height: 768 }, locale: 'zh-CN' })
const phone = await browser.newPage({ viewport: { width: 375, height: 812 }, locale: 'zh-CN', isMobile: true })
const other = await browser.newPage()
const errors = []
for (const page of [admin, phone, other]) {
  page.setDefaultTimeout(remote ? 30000 : 8000)
  page.on('pageerror', e => errors.push(e.message))
}
const button = (area, name) => area.getByRole('button', { name, exact: true })
const fill = (page, name, value) => page.locator('[name="' + name + '"]').fill(value)
const dialog = admin.getByRole('dialog')
const row = admin.locator('tbody tr').filter({ hasText: tag })
const shot = async (page, name) => {
  await page.evaluate(() => Promise.all([...document.images].map(img => img.decode().catch(() => {}))))
  await page.screenshot({ path: 'coverage/' + (remote ? 'cloud-' : '') + name + '.png', fullPage: true })
}
const fits = async page => assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
async function token(page) {
  const r = await page.request.get(base + '/api/auth/csrf')
  return { 'X-CSRF-TOKEN': (await r.json()).token }
}
async function qr(page, label = '报名二维码') {
  const pixels = await page.locator('svg[aria-label="' + label + '"]').evaluate(async svg => {
    const img = new Image()
    img.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(new XMLSerializer().serializeToString(svg))
    await img.decode()
    const canvas = document.createElement('canvas')
    canvas.width = canvas.height = 480
    const ctx = canvas.getContext('2d')
    ctx.drawImage(img, 0, 0, 480, 480)
    return Array.from(ctx.getImageData(0, 0, 480, 480).data)
  })
  return jsQR(Uint8ClampedArray.from(pixels), 480, 480)?.data
}

// 验证导出的成品文件，避免只验证屏幕上显示的二维码。
async function saveAndScan(page, target, filename) {
  const downloaded = page.waitForEvent('download')
  await button(page, '保存分享图').click()
  const image = await downloaded
  const path = 'coverage/' + (remote ? 'cloud-' : '') + filename + '.png'
  await image.saveAs(path)
  const pixels = await page.evaluate(async data => {
    const img = new Image()
    img.src = 'data:image/png;base64,' + data
    await img.decode()
    if (img.width !== 1080 || img.height !== 1440) throw new Error('Unexpected invitation size')
    const canvas = document.createElement('canvas')
    canvas.width = 540
    canvas.height = 720
    const ctx = canvas.getContext('2d')
    ctx.drawImage(img, 0, 0, 540, 720)
    const bytes = ctx.getImageData(0, 0, 540, 720).data
    let str = ''
    for (let i = 0; i < bytes.length; i += 16384) str += String.fromCharCode(...bytes.subarray(i, i + 16384))
    return btoa(str)
  }, readFileSync(path).toString('base64'))
  assert.equal(jsQR(new Uint8ClampedArray(Buffer.from(pixels, 'base64')), 540, 720)?.data, target)
}

mkdirSync('coverage', { recursive: true })
let url
try {
  await admin.goto(base)
  assert.equal(new URL(admin.url()).origin, base)
  await admin.fill('#username', 'admin')
  await admin.fill('#password', password)
  await admin.click('button.primary')
  await button(admin, '创建活动').click()
  await fill(dialog, 'name', title)
  await dialog.locator('select').selectOption({ label: '讲座' })
  await fill(dialog, 'capacity', '2')
  await fill(dialog, 'description', '用日常镜头记录校园生活。\n请带上手机或相机，现场一起练习构图。')
  await fill(dialog, 'location', '南校区 · G 楼 324 教室')
  await fill(dialog, 'startTime', day + 'T15:00')
  await fill(dialog, 'endTime', day + 'T14:00')
  await fill(dialog, 'registrationDeadline', day + 'T12:00')
  await button(dialog, '保存活动').click()
  await dialog.getByText('结束时间必须晚于开始时间').waitFor()
  await fill(dialog, 'endTime', day + 'T17:00')
  const file = { name: '活动指南.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.7\n%%EOF') }
  await dialog.locator('input[type=file]').setInputFiles(file)
  const created = admin.waitForResponse(r => r.url() === api && r.request().method() === 'POST')
  await button(dialog, '保存活动').click()
  const creation = await created
  assert.equal(creation.status(), 201, await creation.text())
  const draft = await creation.json()
  url = api + '/' + draft.activity.id
  console.log('Created test activity', draft.activity.id, tag)
  assert.equal(draft.activity.status, 'UNPUBLISHED')
  assert.equal(draft.activity.publicCode, null)
  assert.equal((await phone.request.get(url)).status(), 401)
  assert.equal((await phone.request.get(url + '/attachments/' + draft.attachments[0].id)).status(), 401)
  assert.equal((await admin.request.post(url + '/publish')).status(), 403)
  // 已移除旧附件后发现新增文件无效，整次编辑也必须回滚。
  const badEdit = { ...draft.activity, name: '无效修改', removeAttachmentIds: [draft.attachments[0].id] }
  const rejected = await admin.request.put(url, {
    headers: await token(admin),
    multipart: {
      activity: { name: 'form.json', mimeType: 'application/json', buffer: Buffer.from(JSON.stringify(badEdit)) },
      attachments: { ...file, buffer: Buffer.from('not a valid attachment') }
    }
  })
  assert.equal(rejected.status(), 400)
  assert.match((await rejected.json()).message, /文件格式/)
  const preserved = await (await admin.request.get(url)).json()
  assert.equal(preserved.activity.name, title)
  assert.deepEqual(preserved.attachments, draft.attachments)
  await row.getByText('未发布').waitFor()
  assert.equal(await button(row, '报名名单').count(), 0)
  assert.equal((await admin.request.get(url + '/registrations')).status(), 409)
  assert.equal((await phone.request.get(url + '/registrations')).status(), 401)
  await button(row, '发布').click()
  await fill(dialog, 'pageExpiresAt', '2020-01-01T12:00')
  await button(dialog, '确认发布').click()
  await dialog.getByText('宣传页失效时间必须晚于当前时间').waitFor()
  await fill(dialog, 'pageExpiresAt', day + 'T17:00')
  await button(dialog, '确认发布').click()
  await dialog.getByText('发布成功').waitFor()
  const link = await dialog.locator('input[readonly]').inputValue()
  assert.equal(new URL(link).origin, base)
  assert.match(new URL(link).pathname, /^\/events\/[0-9a-f]{32}$/)
  const publicApi = base + '/api/public/activities/' + link.split('/').pop()
  const signupUrl = link + '/register'
  assert.equal(await qr(admin, '宣传二维码'), link)
  await saveAndScan(admin, link, 'invite-poster')
  await shot(admin, 'publish')
  await button(dialog, '直接报名').click()
  assert.equal(await dialog.getByLabel('报名页链接').inputValue(), signupUrl)
  assert.equal(await qr(admin), signupUrl)
  await saveAndScan(admin, signupUrl, 'invite-register')
  await admin.setViewportSize({ width: 375, height: 812 })
  await fits(admin)
  await shot(admin, 'share-mobile')
  await admin.setViewportSize({ width: 1366, height: 768 })
  const nextPage = admin.context().waitForEvent('page')
  await dialog.getByRole('link', { name: '投屏展示' }).click()
  const display = await nextPage
  display.on('pageerror', e => errors.push(e.message))
  display.setDefaultTimeout(30000)
  await display.getByRole('heading', { name: '扫码报名' }).waitFor()
  assert.equal(display.url(), link + '/display?entry=register')
  assert.equal(await qr(display), signupUrl)
  await fits(display)
  await shot(display, 'projector')
  await display.close()
  const live = await browser.newPage({ viewport: { width: 1280, height: 720 }, locale: 'zh-CN' })
  live.setDefaultTimeout(30000)
  await live.goto(link + '/display')
  await live.getByRole('heading', { name: '扫码查看活动详情' }).waitFor()
  assert.equal(await qr(live, '宣传二维码'), link)
  await live.goto(link + '/display?entry=register')
  await live.getByRole('heading', { name: '扫码报名' }).waitFor()
  console.log('PASS two share modes, downloaded PNG scans, mobile dialog, projector and public access')
  const latestVersion = async () => (await (await admin.request.get(url)).json()).activity.version
  assert.equal((await admin.request.post(url + '/publish', { headers: await token(admin), data: { version: await latestVersion() } })).status(), 409)
  await button(dialog, '关闭').click()
  console.log('PASS create, file, publish, duplicate publish, CSRF and anonymous access')

  await admin.getByRole('searchbox').fill(tag)
  await admin.getByLabel('按活动类型筛选').selectOption({ label: '讲座' })
  await admin.getByLabel('按活动状态筛选').selectOption('OPEN')
  await admin.getByLabel('活动开始日期下限').fill(day)
  await admin.getByLabel('活动开始日期上限').fill(day)
  await button(admin, '查询').click()
  await admin.getByText('共 1 场活动').waitFor()
  await row.getByText('报名中').waitFor()
  await fits(admin)
  await shot(admin, 'activity-filtered')
  await admin.getByLabel('按活动状态筛选').selectOption('CLOSED')
  await button(admin, '查询').click()
  await admin.getByText('暂无符合条件的活动').waitFor()
  await button(admin, '清空筛选').click()
  await row.waitFor()
  await button(row, '报名名单').click()
  await dialog.getByText('暂时还没有人报名').waitFor()
  await button(dialog, '返回列表').click()
  await phone.goto(link)
  await phone.getByRole('heading', { name: title }).waitFor()
  await fits(phone)
  assert.equal(await qr(phone), signupUrl)
  const download = await phone.request.get(publicApi + '/attachments/' + draft.attachments[0].id)
  assert.equal(download.status(), 200)
  assert.deepEqual(await download.body(), file.buffer)
  await shot(phone, 'event-poster')
  await phone.getByRole('link', { name: '立即报名' }).click()
  await phone.waitForURL(signupUrl)
  await phone.getByText('填写报名信息').waitFor()
  await fits(phone)
  await shot(phone, 'signup')
  await fill(phone, 'name', '测试同学')
  await fill(phone, 'phone', '1234')
  await fill(phone, 'college', '软件学院')
  await button(phone, '提交报名').click()
  await phone.getByText('请输入正确的 11 位手机号').waitFor()
  await fill(phone, 'phone', firstPhone)
  await button(phone, '提交报名').click()
  await phone.getByText('报名成功').waitFor()
  await shot(phone, 'signup-success')
  console.log('PASS filters, both QR codes, public file, phone validation and signup')

  const signup = async (page, mobile) => page.request.post(publicApi + '/registrations', {
    headers: await token(page), data: { name: '验收同学', phone: mobile, college: '软件学院' }
  })
  const duplicate = await signup(other, samePhone)
  assert.equal(duplicate.status(), 409)
  assert.match((await duplicate.json()).message, /已报名/)
  const last = await Promise.all([signup(phone, '13900001002'), signup(other, '13900001003')])
  assert.deepEqual(last.map(r => r.status()).sort(), [201, 409])
  assert.match((await last.find(r => r.status() === 409).json()).message, /已满/)
  const edited = { ...draft.activity, version: await latestVersion(), name: title + '（时间调整）', capacity: 1 }
  const before = await admin.request.put(url, { data: edited, headers: await token(admin) })
  assert.equal(before.status(), 409)
  assert.match((await before.json()).message, /人数上限不能低于/)
  await live.getByRole('heading', { name: '报名人数已满' }).waitFor()
  assert.equal(await live.locator('svg[aria-label="报名二维码"]').count(), 0)
  assert.doesNotMatch(await live.locator('main').innerText(), /测试同学|验收同学|1390000|139\*{4}/)
  await admin.reload()
  await row.locator('.count-cell b').getByText('2').waitFor()
  // 名单只允许管理员访问，完整手机号不出现在查询 URL 和名单响应中。
  const roster = url + '/registrations'
  assert.equal((await other.request.get(roster)).status(), 401)
  assert.equal((await other.request.post(roster + '/search', {headers: await token(other), data: {keyword: '1001'}})).status(), 401)
  const all = await (await admin.request.get(roster)).json()
  assert.equal(all.total, 2)
  assert.equal(all.registeredCount, 2)
  assert.equal(all.items.every(person => /^139\*{4}100[1-3]$/.test(person.maskedPhone)), true)
  assert.doesNotMatch(JSON.stringify(all), /1390000/)
  const publicView = await (await phone.request.get(publicApi)).json()
  assert.doesNotMatch(JSON.stringify(publicView), /测试同学|验收同学|1390000|139\*{4}/)
  await button(row, '报名名单').click()
  await dialog.getByText('139****1001', { exact: true }).waitFor()
  await shot(admin, 'roster')
  const participantSearch = dialog.getByRole('searchbox', { name:'查询报名人' })
  await participantSearch.fill(samePhone)
  const searched = admin.waitForResponse(r => r.url() === roster + '/search')
  await button(dialog, '查询').click()
  assert.equal((await searched).status(), 200)
  await dialog.getByText('匹配 1 人').waitFor()
  await dialog.getByText('测试同学').waitFor()
  await participantSearch.fill('无报名记录的学院')
  await button(dialog, '查询').click()
  await dialog.getByText('未找到符合条件的报名人').waitFor()
  await button(dialog, '查看全部报名').click()
  await dialog.getByText('共 2 人').waitFor()
  await admin.setViewportSize({ width: 375, height: 812 })
  await fits(admin)
  await shot(admin, 'roster-phone')
  await button(dialog, '返回列表').click()
  await admin.setViewportSize({ width: 1366, height: 768 })
  console.log('PASS roster privacy, search by phone, empty list, reset, mobile layout')
  await button(row, '分享').click()
  await dialog.getByText('报名人数已满，仍可分享宣传页。').waitFor()
  assert.equal(await dialog.locator('svg[aria-label="报名二维码"]').count(), 0)
  await button(dialog, '关闭').click()
  await phone.goto(link)
  await phone.getByText('报名人数已满', { exact: true }).waitFor()
  assert.equal(await phone.getByRole('link', { name: '立即报名' }).count(), 0)
  await button(row, '编辑').click()
  await fill(dialog, 'capacity', '1')
  await button(dialog, '保存修改').click()
  await dialog.getByText('人数上限不能低于已报名的 2 人').waitFor()
  await fill(dialog, 'name', edited.name)
  await fill(dialog, 'capacity', '35')
  await fill(dialog, 'endTime', day + 'T16:30')
  await button(dialog, '移除').click()
  await dialog.locator('input[type=file]').setInputFiles({ ...file, name: '新指南.pdf' })
  await button(dialog, '保存修改').click()
  await dialog.waitFor({ state: 'hidden' })
  await live.getByRole('heading', { name: '扫码报名' }).waitFor()
  await live.getByText(edited.name, { exact: true }).waitFor()
  assert.equal(await qr(live), signupUrl)
  console.log('PASS live last-place cutoff and reopening after increasing capacity')
  await phone.goto(link)
  await phone.getByText(edited.name, { exact: true }).waitFor()
  await phone.getByText('新指南.pdf').waitFor()
  const refreshed = await (await phone.request.get(publicApi)).json()
  assert.equal(refreshed.activity.registeredCount, 2)
  assert.equal(refreshed.activity.capacity, 35)
  assert.equal(refreshed.attachments.length, 1)
  assert.equal((await phone.request.get(publicApi + '/attachments/' + draft.attachments[0].id)).status(), 404)
  console.log('PASS duplicate, concurrent last place, capacity, preserved link and registrations, file replacement')

  await admin.setViewportSize({ width: 375, height: 812 })
  await fits(admin)
  await shot(admin, 'activity-mobile')
  await button(row, '删除').click()
  await button(dialog, '取消').click()
  await row.waitFor()
  await button(row, '删除').click()
  await button(dialog, '确认删除').click()
  await row.waitFor({ state: 'detached' })
  assert.equal((await admin.request.get(url)).status(), 404)
  assert.equal((await admin.request.get(roster)).status(), 404)
  url = null
  assert.equal((await phone.request.get(publicApi)).status(), 404)
  assert.equal((await phone.request.get(publicApi + '/attachments/' + refreshed.attachments[0].id)).status(), 404)
  assert.equal((await signup(phone, '13900001004')).status(), 404)
  await phone.reload()
  await phone.getByText('活动不存在或已删除').waitFor()
  await live.getByText('活动不存在或已删除').waitFor()
  assert.equal(await live.locator('svg[aria-label="报名二维码"]').count(), 0)
  await live.close()
  assert.deepEqual(errors, [])
  console.log('PASS cancel and confirm delete, all public entry points invalidated')
} catch (e) {
  await shot(admin, 'failed-admin')
  await shot(phone, 'failed-phone')
  throw e
} finally {
  try {
    if (url) {
      const existing = await admin.request.get(url)
      if (existing.status() !== 404) {
        assert.equal(existing.status(), 200)
        const activity = (await existing.json()).activity
        assert.ok(activity.name.includes(tag), '仅清理本轮活动')
        const cleanup = await admin.request.delete(url, { headers: await token(admin), data: { version: activity.version } })
        assert.equal(cleanup.status(), 204, '请检查本轮测试活动的清理结果')
      }
    }
  } finally {
    await browser.close()
  }
}
