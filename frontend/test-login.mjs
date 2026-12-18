import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'
import { readFileSync, mkdirSync } from 'node:fs'

const password = process.env.ADMIN_TEST_PASSWORD ||
  readFileSync('../backend/application-local.properties', 'utf8').match(/^app.initial-password=(.+)$/m)?.[1]
if (!password) throw new Error('请设置 ADMIN_TEST_PASSWORD')
const browser = await chromium.launch({ channel: 'chrome' })
try {
  const page = await browser.newPage({ viewport: { width: 1366, height: 768 } })
  page.setDefaultTimeout(6000)
  const base = 'http://127.0.0.1:5173'
  const api = page.request
  const me = () => api.get(base + '/api/auth/me')
  assert.equal((await me()).status(), 401)
  assert.equal((await api.post(base + '/api/auth/login')).status(), 403)
  console.log('PASS anonymous 401, missing CSRF 403')
  await page.goto(base)
  await page.locator('#username').waitFor()
  mkdirSync('coverage', { recursive: true })
  await page.screenshot({ path: 'coverage/login.png' })
  await page.setViewportSize({ width: 375, height: 812 })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.screenshot({ path: 'coverage/mobile.png' })
  await page.fill('#username', 'admin')
  await page.fill('#password', 'wrong')
  await page.click('button.primary')
  await page.getByText(/账号或密码错误/).waitFor()
  assert.equal((await me()).status(), 401)
  console.log('PASS mobile, wrong password')
  await page.fill('#password', password)
  await page.click('button.primary')
  await page.getByText('管理工作台').waitFor()
  const result = await (await me()).json()
  assert.deepEqual(result, { username: 'admin', displayName: '活动管理员' })
  const cookies = await page.context().cookies()
  assert.ok(cookies.some(c => c.name === 'ACTIVITY_SESSION' && c.httpOnly))
  await page.reload()
  await page.getByText('管理工作台').waitFor()
  console.log('PASS login, profile, reload')
  await page.getByRole('button', { name: '退出登录', exact: true }).click()
  await page.locator('#username').waitFor()
  assert.equal((await me()).status(), 401)
  await page.context().addCookies(cookies)
  assert.equal((await me()).status(), 401)
  console.log('PASS logout, previous session invalid')
} finally {
  await browser.close()
}
