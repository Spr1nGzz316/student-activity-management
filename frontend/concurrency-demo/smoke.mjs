import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'
import { mkdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const port = Number(process.env.ACTIVITY_DEMO_PORT ?? 5198)
assert.ok(Number.isInteger(port) && port >= 1024 && port <= 65535, '无效演示端口')
const base = 'http://127.0.0.1:' + port
const folder = new URL('../coverage/concurrency-demo/', import.meta.url)
mkdirSync(folder, { recursive: true })
const browser = await chromium.launch({ channel: 'chrome' })
const errors = []
const page = await browser.newPage({ viewport: { width: 1280, height: 720 }, locale: 'zh-CN' })
page.on('pageerror', error => errors.push(error.message))
page.setDefaultTimeout(15000)
const state = async () => (await page.request.get(base + '/state')).json()
const fits = async () => assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
const shot = name => page.screenshot({ path: fileURLToPath(new URL(name + '.png', folder)), fullPage: true })
const wait = label => page.locator('#verdict').getByText(label, { exact: true }).waitFor()
const ready = () => page.getByRole('button', { name: /^(准备演示|重新准备)$/ }).click()
const race = () => page.getByRole('button', { name: '同时提交', exact: true }).click()
try {
  assert.equal((await page.request.post(base + '/race')).status(), 403)
  await page.goto(base)
  await ready()
  for (let run = 1; run <= 2; run++) {
    await wait('等待同时提交')
    const before = await state()
    assert.equal(before.baseline.count, 1)
    assert.equal(before.baseline.capacity, 2)
    assert.equal(before.racers.every(p => p.status === '独立会话已就绪'), true)
    if (run === 1) { await fits(); await shot('01-ready-projector') }
    await race()
    await page.waitForFunction(() => ['passed', 'failed'].includes(document.querySelector('#verdict').dataset.phase))
    const after = await state()
    assert.equal(after.phase, 'passed', JSON.stringify(after))
    assert.deepEqual(after.racers.map(p => p.code).sort(), [201, 409])
    const winner = after.racers.find(p => p.code === 201)
    const loser = after.racers.find(p => p.code === 409)
    assert.ok(winner.empty)
    assert.ok(loser.full)
    assert.equal(loser.reason, '报名人数已满')
    assert.equal(after.roster.count, 2)
    assert.equal(after.roster.total, 2)
    assert.deepEqual(new Set(after.roster.names), new Set(['已报名同学', winner.name]))
    await page.getByText('本轮测试活动已清理', { exact: true }).waitFor()
    assert.doesNotMatch(await page.locator('main').innerText(), /139000|[0-9a-f]{32}|X-CSRF-TOKEN/)
    if (run === 1) {
      await fits(); await shot('02-result-projector')
      await page.setViewportSize({ width: 360, height: 800 })
      await fits(); await shot('03-result-mobile')
      await page.setViewportSize({ width: 1280, height: 720 })
    }
    console.log('PASS 第 ' + run + ' 轮：' + winner.name + ' 201（空响应体） ' + winner.ms + ' 毫秒；' +
      loser.name + ' 409（报名人数已满） ' + loser.ms + ' 毫秒；管理员接口回读 2/2，测试活动已清理')
    if (run < 2) await ready()
  }
  assert.deepEqual(errors, [])
} finally {
  await browser.close()
}
