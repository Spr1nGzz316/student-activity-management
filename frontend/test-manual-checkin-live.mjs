import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { mkdirSync } from 'node:fs'
import { chromium } from 'playwright-core'

if (process.env.ACTIVITY_DEMO_ISOLATED !== '1' || !process.env.ADMIN_TEST_PASSWORD)
  throw new Error('Only run with an isolated acceptance database and its synthetic admin password.')
const base = process.env.ACTIVITY_DEMO_ORIGIN ?? 'http://127.0.0.1:5173'
const origin = new URL(base)
assert.ok(origin.origin === base && origin.protocol === 'http:' && origin.hostname === '127.0.0.1')
const api = base + '/api/activities'
const mark = '补签验收-' + randomUUID().slice(0,8)
const local = minutes => new Date(Date.now() + (480 + minutes) * 60000).toISOString().slice(0,16)
const phones = ['13900006206','13900006207']
const browser = await chromium.launch({ channel:'chrome' })
let activityUrl
try {
  const admin = await browser.newPage({viewport:{width:1366,height:768},locale:'zh-CN'})
  const participant = await browser.newContext()
  const errors = []
  admin.on('pageerror', e => errors.push(e.message))
  admin.on('request', r => { if (phones.some(p => r.url().includes(p))) errors.push('Full phone in URL') })
  async function write(client, verb, url, data, status) {
    const csrf = await client.get(base + '/api/auth/csrf')
    assert.equal(csrf.status(),200)
    const res = await client.fetch(url,{method:verb,headers:{'X-CSRF-TOKEN':(await csrf.json()).token},data})
    assert.equal(res.status(), status, verb + ' ' + new URL(url).pathname)
    return res
  }
  const btn = (loc, text) => loc.getByRole('button',{name:text,exact:typeof text === 'string'})
  const dialog = admin.getByRole('dialog')
  async function loadRoster() {
    const r = await admin.request.get(activityUrl + '/registrations')
    assert.equal(r.status(),200)
    return r.json()
  }
  async function eventually(fn) {
    for (let i=0;i<35;i++) {
      if (await fn()) return;
      await new Promise(r => setTimeout(r,150))
    }
    throw new Error('Expected attendance state did not commit')
  }
  await admin.goto(base)
  await admin.fill('#username','admin')
  await admin.fill('#password',process.env.ADMIN_TEST_PASSWORD)
  await admin.click('button.primary')
  await btn(admin,'创建活动').waitFor()
  const types = await (await admin.request.get(api + '/types')).json()
  const activity = (await (await write(admin.request,'POST',api,{
    name:mark,typeId:types[0].id,description:'本地合成验收',location:'验收教室',capacity:5,
    startTime:local(60),endTime:local(100),registrationDeadline:local(40)
  },201)).json()).activity
  activityUrl = api + '/' + activity.id
  try {
    const code = (await (await write(admin.request,'POST',activityUrl+'/publish',{version:activity.version},200)).json()).activity.publicCode
    for (const [i,phone] of phones.entries()) {
      await write(participant.request,'POST',base+'/api/public/activities/'+code+'/registrations',
        {name:'同名样例',college:'本地测试学院'+(i+1),phone},201)
    }
    const before = await loadRoster()
    assert.equal(before.registeredCount,2)
    assert.equal(before.checkedInCount,0)
    const first = before.items.find(p => p.college === '本地测试学院1')
    const second = before.items.find(p => p.college === '本地测试学院2')
    assert.ok(first?.id && second?.id && first.id !== second.id)
    await admin.reload()
    const eventRow = admin.locator('tbody tr').filter({hasText:mark})
    await btn(eventRow,'签到管理').click()
    await btn(dialog,'查看签到记录').click()
    const row = admin.locator('tr').filter({hasText:'本地测试学院1'})
    await row.waitFor()
    const shots = 'coverage/manual-checkin-live'
    mkdirSync(shots,{recursive:true})
    await admin.setViewportSize({width:390,height:844})
    await btn(row,'手动签到').click()
    const verify = admin.locator('dialog.attendance-confirm')
    await verify.getByText('本地测试学院1',{exact:false}).last().waitFor()
    assert.ok(!(await verify.innerText()).includes(phones[0]))
    await btn(verify,'取消').click()
    assert.equal((await loadRoster()).checkedInCount,0)
    await btn(row,'手动签到').click()
    await btn(verify,/^确认/).last().click()
    await eventually(async () => {
      const data = await loadRoster()
      return data.checkedInCount===1 && data.items.find(p=>p.id===first.id)?.checkinMethod==='MANUAL' &&
        !!data.items.find(p=>p.id===first.id)?.checkedInAt && !data.items.find(p=>p.id===second.id)?.checkedInAt
    })
    await row.getByText('管理员签到',{exact:true}).waitFor()
    assert.ok(await admin.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
    await admin.screenshot({path:shots+'/signed-mobile.png'})
    await admin.setViewportSize({width:1366,height:768})
    await btn(row,'撤销签到').click()
    await verify.getByText(/撤销并禁止本场自主签到/).last().waitFor()
    const block = verify.getByRole('radio',{name:/禁止本场自主签到/})
    await block.check()
    await btn(verify,/^确认/).last().click()
    await eventually(async () => {
      const data = await loadRoster()
      return data.checkedInCount===0 && data.items.find(p=>p.id===first.id)?.selfCheckinBlocked===true
    })
    await row.getByText('已禁止自主签到',{exact:true}).waitFor()
    await admin.screenshot({path:shots+'/restricted-desktop.png'})
    await btn(row,'恢复自主签到').click()
    await btn(verify,/^确认/).last().click()
    await eventually(async () => {
      const data = await loadRoster()
      return data.checkedInCount===0 && data.registeredCount===2 &&
        data.items.find(p=>p.id===first.id)?.selfCheckinBlocked===false
    })
    assert.deepEqual(errors,[])
    console.log('PASS 实际浏览器与隔离库：同名精确定位、取消、手机补签、撤销并禁止、恢复均回读；另一人未受影响')
  } finally {
    const current=await admin.request.get(activityUrl)
    if(current.status()===200){
      const {activity:owned}=await current.json()
      assert.equal(owned.name,mark,'Only remove the exact synthetic activity')
      await write(admin.request,'DELETE',activityUrl,{version:owned.version},204)
    }
  }
} finally { await browser.close() }
