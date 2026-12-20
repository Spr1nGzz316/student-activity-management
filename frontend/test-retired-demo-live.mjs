import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'

const base = 'http://127.0.0.1:5173'
assert.equal(process.env.ACTIVITY_DEMO_ISOLATED, '1')
assert.equal(process.env.ACTIVITY_DEMO_ORIGIN, base)
const password = process.env.ADMIN_TEST_PASSWORD
assert.ok(password, '需要隔离验收的临时密码')
const legacy = Number(process.env.ACTIVITY_RETIRED_FIXTURE_ID)
assert.ok(Number.isSafeInteger(legacy) && legacy > 0, '仅验证本轮预置的虚构历史记录')
const browser = await chromium.launch({ channel: 'chrome' })
try {
  const page = await browser.newPage({ viewport: { width: 1366, height: 768 }, locale: 'zh-CN' })
  await page.goto(base)
  await page.fill('#username', 'admin')
  await page.fill('#password', password)
  await page.click('button.primary')
  const create = page.getByRole('button', { name: '创建活动', exact: true })
  await create.waitFor()
  assert.equal(await create.count(), 1)

  const path = '/api/activities?keyword=RetirementFixture'
  const list = async s => {
    const res = await page.request.get(base + path + s)
    assert.equal(res.status(), 200)
    return res.json()
  }
  const one = await list('&page=1'), two = await list('&page=2'), clamped = await list('&page=99')
  assert.deepEqual([one.total, one.page, one.pageSize, one.items.length], [10, 1, 8, 8])
  assert.deepEqual([two.total, two.page, two.items.length, clamped.page], [10, 2, 2, 2])
  const both = [...one.items, ...two.items]
  assert.equal(new Set(both.map(r => r.id)).size, 10)
  assert.ok(both.every(r => r.name.startsWith('RetirementFixture Normal ') && r.demoScenario == null))

  for (const route of ['/api/activity-demos', '/api/activity-demos/' + legacy, '/api/concurrency-demo', '/api/concurrency-demo/edit']) {
    assert.equal((await page.request.get(base + route)).status(), 404)
  }
  for (const route of ['/api/activities/' + legacy, '/api/activities/' + legacy + '/registrations']) {
    assert.equal((await page.request.get(base + route)).status(), 404)
  }
  assert.equal((await (await list('%20Legacy')).total), 0)
  console.log('PASS 隔离真实浏览器/API：普通列表 8+2，搜索及末页计数不含历史演示，旧管理入口 404。')
} finally {
  await browser.close()
}
