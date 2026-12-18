// Run only with a fresh, disposable database. Never change passwords on an existing installation.
import { chromium } from 'playwright-core'
import { preview } from 'vite'
import { fileURLToPath } from 'node:url'
import { randomUUID } from 'node:crypto'
import assert from 'node:assert/strict'
const api = process.env.ACTIVITY_DEMO_API
const old = process.env.ADMIN_TEST_PASSWORD
if (process.env.ACTIVITY_DEMO_ISOLATED !== '1' || !/^http:\/\/127\.0\.0\.1:\d+$/.test(api) ||
    !/^demo_[a-f0-9]{32}$/.test(old)) throw Error('仅限隔离测试环境')
const next = randomUUID()
const server = await preview({ configFile: false, root:fileURLToPath(new URL('.',import.meta.url)),
  preview: { host:'127.0.0.1', port: 18296, strictPort:true, proxy:{'/api':api} } })
const base = 'http://127.0.0.1:18296'
const browser = await chromium.launch({channel:'chrome'})
try {
  const page = await browser.newPage({viewport:{width:360,height:780}})
  page.setDefaultTimeout(7000)
  const other = await browser.newContext()
  const req = other.request
  const token = async () => ({'X-CSRF-TOKEN': (await (await req.get(base+'/api/auth/csrf')).json()).token})
  const signin = async password => (await req.post(base+'/api/auth/login',{form:{username:'admin',password},headers:await token()})).status()
  const change = async (password,headers) => (await req.post(base+'/api/auth/password',{
    data:{currentPassword:old,newPassword:password},headers})).status()
  assert.equal(await change(next,await token()),401)
  assert.equal(await signin(old),204)
  assert.equal(await change(next,{}),403)
  for (const value of ['short',old,'测'.repeat(25),' '.repeat(20)]) assert.equal(await change(value,await token()),400)
  console.log('PASS anonymous, CSRF, unchanged, short, blank and overlong')
  await page.goto(base)
  await page.locator('#username').fill('admin')
  await page.locator('#password').fill(old)
  await page.locator('form.panel').evaluate(f=>f.requestSubmit())
  await page.getByRole('button',{name:'修改密码'}).click()
  const inputs=page.locator('dialog input[type=password]')
  const submit=()=>page.getByRole('button',{name:'确认修改'}).click()
  await inputs.nth(0).fill('wrong')
  await inputs.nth(1).fill(next)
  await inputs.nth(2).fill('wrong')
  await submit()
  await page.getByText('两次输入的新密码不一致').waitFor()
  await inputs.nth(2).fill(next)
  await submit()
  await page.getByText('当前密码不正确').waitFor()
  await inputs.nth(0).fill(old)
  await submit()
  await page.getByText('密码已修改，请使用新密码登录').waitFor()
  for (const ctx of [page.request,req]) assert.equal((await ctx.get(base+'/api/auth/me')).status(),401)
  assert.equal(await signin(old),401)
  assert.equal(await signin(next),204)
  console.log('PASS mobile form, both sessions invalidated, old rejected and new accepted')
} finally {
  await browser.close()
  server.httpServer.close()
}

