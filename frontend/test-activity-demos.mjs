// Chrome + 真实服务 + MySQL。默认只连本机；明确授权的雨云环境也只操作本轮新建演示活动。
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
import { mkdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'

const port = process.env.ACTIVITY_TEST_PORT || '5173'
const base = process.env.ACTIVITY_DEMO_ORIGIN || 'http://127.0.0.1:' + port
const live = base === 'https://103.207.68.206'
const password = process.env.ADMIN_TEST_PASSWORD
const local = /^http:\/\/127\.0\.0\.1:[1-9][0-9]{3,4}$/.test(base)
if (!password || !(live ? process.env.ACTIVITY_DEMO_LIVE === '1' : local && process.env.ACTIVITY_DEMO_ISOLATED === '1'))
  throw Error('需要管理员测试密码和本机 ACTIVITY_DEMO_ISOLATED=1，或已授权雨云 ACTIVITY_DEMO_LIVE=1。')
const scope = process.env.ACTIVITY_DEMO_SCENARIO
assert.ok(!scope || ['seat','edit'].includes(scope))
const keep = live && process.env.ACTIVITY_DEMO_KEEP === '1'
const api = base + '/api/activities'
const demos = base + '/api/activity-demos'
const out = new URL('./coverage/activity-demos/' + (live ? 'live/' : 'local/'), import.meta.url)
mkdirSync(out, { recursive:true })
const demoNames = { seat:'模拟并发报名', edit:'模拟多人编辑' }
const rules = { seat:/报名：最后一个名额/, edit:/编辑：两个管理员会话/ }
const browser = await chromium.launch({ channel:'chrome' })
const errors = []
const created = new Map()
const retained = new Set()
const writes = []
let page, ordinary, ordinaryTitle

const btn = (area, name) => area.getByRole('button', {name, exact:true})
const dialog = p => p.getByRole('dialog')
const row = (p,id) => p.locator('tbody [data-activity-id="' + id + '"]')
const seat = p => p.locator('dialog .seat-demo')
const edit = p => p.locator('dialog .edit-demo')
const stateUrl = id => demos + '/' + id
const link = (id,scenario) => base + '/#activity-demo=' + id + '&scenario=' + scenario
const box = (p, scenario) => scenario === 'seat' ? seat(p) : edit(p)
const phase = (p,s,name) => box(p,s).and(p.locator('[data-phase="' + name + '"]'))
const assertBody = async (response, code) => {
  assert.equal(response.status(), code, '接口 HTTP 状态与预期不符：' + new URL(response.url()).pathname)
  return response.json()
}
const getDemo = (p,id) => p.request.get(stateUrl(id)).then(r => assertBody(r,200))
const getActivity = (p,id) => p.request.get(api+'/'+id).then(r => assertBody(r,200)).then(r => r.activity)
const getRoster = (p,id) => p.request.get(api+'/'+id+'/registrations').then(r => assertBody(r,200))
async function signed(username='admin', pw=password, storageState) {
  const context = await browser.newContext({viewport:{width:1280,height:720},locale:'zh-CN',storageState})
  const p = await context.newPage()
  p.setDefaultTimeout(20000)
  p.on('pageerror', error => errors.push(error.name))
  await p.route('**/*', r => new URL(r.request().url()).origin === base ? r.continue() : r.abort())
  await p.goto(base)
  assert.equal(new URL(p.url()).origin,base)
  if (!storageState) {
    await p.locator('#username').fill(username)
    await p.locator('#password').fill(pw)
    await p.locator('button.primary').click()
  }
  await btn(p,'创建活动').waitFor()
  return p
}
async function signedWrite(p, method, url, data) {
  const csrf = await assertBody(await p.request.get(base+'/api/auth/csrf'),200)
  return p.request.fetch(url,{method,data,headers:{'X-CSRF-TOKEN':csrf.token}})
}
function action(p, state, name, roundId = state.roundId) {
  return signedWrite(p,'POST',stateUrl(state.activityId)+'/'+name,{roundId})
}
async function respond(p, locator, url, expected=200) {
  const pending = p.waitForResponse(r=>r.url()===url && r.request().method()==='POST')
  await locator.click()
  return assertBody(await pending,expected)
}
async function shot(p, name) {
  const target = dialog(p)
  await target.waitFor()
  assert.doesNotMatch(await target.innerText(), /139[0-9]{8}|[a-f0-9]{32}|JSESSIONID|ACTIVITY_SESSION|X-CSRF/)
  assert.ok(await target.locator('.sheet-body').evaluate(el => el.scrollWidth <= el.clientWidth+1), '弹窗不应出现横向溢出')
  await target.screenshot({path:fileURLToPath(new URL(name+'.png',out))})
}
async function create(p, scenario, expectFiltered = false) {
  await btn(p,'创建活动选项').click()
  await btn(p,'创建演示活动').click()
  await dialog(p).getByRole('radio',{name:rules[scenario]}).check()
  const response = p.waitForResponse(r=>r.url()===demos && r.request().method()==='POST')
  await btn(dialog(p),'创建演示活动').click()
  const res = await response
  assert.ok([200,201].includes(res.status()), '创建场景活动失败')
  const state = await res.json()
  assert.equal(state.scenario,scenario)
  assert.equal(state.phase,'ready')
  assert.ok(Number.isSafeInteger(state.activityId) && state.activityId > 0 && state.roundId)
  assert.ok(!created.has(state.activityId), '每个新场景只能由用户明确创建')
  created.set(state.activityId,state)
  await dialog(p).waitFor({state:'hidden'})
  const reveal = btn(p,'查看新活动')
  if (expectFiltered) {
    await reveal.waitFor()
    assert.equal(await row(p,state.activityId).count(),0)
  }
  if (await reveal.count()) await reveal.click()
  await row(p,state.activityId).waitFor()
  assert.equal(await row(p,state.activityId).getByText('演示',{exact:true}).count(),1)
  assert.ok(await row(p,state.activityId).evaluate(el => el.classList.contains('highlighted')))
  assert.equal(await btn(row(p,state.activityId),'分享').count(),0)
  if (scenario === 'edit') assert.equal((await getActivity(p,state.activityId)).location,'G324')
  else {
    const a = await getActivity(p,state.activityId)
    assert.equal(a.status,'OPEN')
    assert.equal(a.capacity,2)
    assert.equal(a.registeredCount,1)
    assert.ok(!a.publicCode, '演示不得暴露公开报名码')
  }
  return state
}
async function show(p,state,scenario=state.scenario) {
  await btn(row(p,state.activityId),'更多').click()
  await btn(row(p,state.activityId),demoNames[scenario]).click()
  await p.getByRole('dialog',{name:demoNames[scenario]}).waitFor()
  if (scenario === state.scenario) {
    await box(p,scenario).waitFor()
    assert.equal(await box(p,scenario).getAttribute('data-activity-id'),String(state.activityId))
    assert.equal(p.url(),link(state.activityId,scenario))
  }
}
async function verifyList(p,state,location,capacity) {
  const q = p.waitForResponse(r=>r.url().startsWith(api+'?') && r.request().method()==='GET')
  await btn(dialog(p),'返回活动列表').click()
  assert.equal(new URL(p.url()).hash,'')
  await q
  const a = await getActivity(p,state.activityId)
  assert.equal(a.capacity,capacity)
  if (location) {
    assert.equal(a.location,location)
    await row(p,state.activityId).getByText(location,{exact:true}).waitFor()
  } else {
    assert.equal(a.registeredCount,2)
    assert.equal(await row(p,state.activityId).locator('.count-cell b').textContent(),'2')
  }
}
async function finish(p,state,run) {
  await btn(dialog(p),'结束演示').click()
  const ended = await respond(p,btn(dialog(p),'确认结束'),stateUrl(state.activityId)+'/end')
  assert.equal(ended.phase,'ended')
  assert.equal(ended.activityId,state.activityId)
  assert.equal((await getActivity(p,state.activityId)).demoScenario,state.scenario,'结束后应保留原行')
  if (keep && run === 2) {
    retained.add(state.activityId)
    await btn(dialog(p),'返回活动列表').click()
    return
  }
  await btn(dialog(p),'清理演示活动').click()
  await btn(dialog(p),'取消').click()
  assert.equal((await getDemo(p,state.activityId)).phase,'ended')
  await btn(dialog(p),'清理演示活动').click()
  const clean = await respond(p,btn(dialog(p),'确认清理'),stateUrl(state.activityId)+'/cleanup')
  assert.equal(clean.phase,'cleaned')
  assert.equal(clean.activityId,state.activityId)
  await dialog(p).waitFor({state:'hidden'})
  await row(p,state.activityId).waitFor({state:'detached'})
  assert.equal((await p.request.get(api+'/'+state.activityId)).status(),404)
}
async function prepareOrdinary(p) {
  const minute = offset=>new Date(Date.now()+(480+offset)*60000).toISOString().slice(0,16)
  const types = await assertBody(await p.request.get(api+'/types'),200)
  ordinaryTitle = '行内演示隔离验收 ' + randomUUID().slice(0,8)
  const data = { name:ordinaryTitle,typeId:types[0].id,location:'原活动教室',capacity:13,
    startTime:minute(600),endTime:minute(720),registrationDeadline:minute(500),description:'普通活动，不可作演示目标' }
  const made = await signedWrite(p,'POST',api,{...data,demoScenario:'seat'})
  if (made.status()===400) ordinary=(await assertBody(await signedWrite(p,'POST',api,data),201)).activity
  else ordinary=(await assertBody(made,201)).activity
  assert.ok(!ordinary.demoScenario,'普通新增不得伪造演示标记')
  await p.reload()
  await row(p,ordinary.id).waitFor()
  assert.equal(await btn(row(p,ordinary.id),'更多').count(),0)
}
async function protect(p,state) {
  const other = await browser.newContext()
  try {
    assert.equal((await other.request.get(stateUrl(state.activityId))).status(),401)
    assert.equal((await p.request.post(stateUrl(state.activityId)+'/race',{data:{roundId:state.roundId}})).status(),403)
  } finally { await other.close() }
  if (ordinary) {
    const forged = await signedWrite(p,'POST',stateUrl(ordinary.id)+'/race',{roundId:state.roundId})
    assert.ok([403,404,409].includes(forged.status()))
    const before = await getActivity(p,ordinary.id)
    assert.equal(before.version,ordinary.version)
    assert.equal(before.capacity,ordinary.capacity)
    assert.equal(before.location,ordinary.location)
    assert.ok(!before.demoScenario)
    const bypass = await signedWrite(p,'PUT',api+'/'+state.activityId,{version:(await getActivity(p,state.activityId)).version})
    assert.ok([400,403,404,409].includes(bypass.status()))
  }
  if (local && process.env.ACTIVITY_DEMO_ALT_USER && process.env.ACTIVITY_DEMO_ALT_PASSWORD) {
    const alt = await signed(process.env.ACTIVITY_DEMO_ALT_USER,process.env.ACTIVITY_DEMO_ALT_PASSWORD)
    try {
      assert.ok([403,404].includes((await alt.request.get(stateUrl(state.activityId))).status()))
      assert.ok([403,404].includes((await alt.request.get(api+'/'+state.activityId)).status()))
      assert.ok([403,404].includes((await action(alt,state,'race')).status()))
      await alt.goto(link(state.activityId,state.scenario))
      await alt.getByText(/当前账号无权查看/).waitFor()
      assert.equal(await dialog(alt).count(),0)
    } finally { await alt.context().close() }
  }
}

async function checkSeat(p, state, run) {
  const id = state.activityId
  if (run === 1) {
    await show(p,state,'edit')
    await dialog(p).getByText('这行活动的演示场景不匹配。').waitFor()
    assert.equal(await btn(dialog(p),'新建此场景的演示活动').count(),1)
    assert.equal(await edit(p).count(),0)
    await btn(dialog(p),'返回活动列表').click()
  }
  await show(p,state)
  assert.equal((await getRoster(p,id)).total,1)
  assert.equal((await getDemo(p,id)).baseline.count,1)
  await btn(dialog(p),'核对报名名单').click()
  await dialog(p).getByRole('table',{name:'本行演示报名名单'}).getByText('已报名同学').waitFor()
  if (run === 1) await shot(p,'01-seat-ready')
  let stale
  if (local && run === 1) {
    stale = await signed('admin',password,await p.context().storageState())
    await stale.goto(link(id,'seat'))
    await phase(stale,'seat','ready').waitFor()
    await p.context().setOffline(true)
    try {
      await btn(dialog(p),'同时提交').click()
      await dialog(p).getByRole('alert').filter({hasText:'网络连接异常'}).waitFor()
    } finally { await p.context().setOffline(false) }
    await btn(dialog(p),'重新同步').click()
    await btn(dialog(p),'同时提交').waitFor()
    assert.equal((await getDemo(p,id)).phase,'ready')
    assert.equal(writes.filter(url=>url===stateUrl(id)+'/race').length,0)
  }
  const pending = p.waitForResponse(r=>r.url()===stateUrl(id)+'/race' && r.request().method()==='POST')
  await btn(dialog(p),'同时提交').evaluate(button=>{button.click();button.click()})
  const result = await assertBody(await pending,200)
  assert.equal(result.activityId,id)
  assert.equal(result.roundId,state.roundId)
  assert.equal(result.phase,'passed')
  assert.equal(result.passed,true)
  assert.deepEqual(result.racers.map(r=>r.code).sort(),[201,409])
  const winner = result.racers.find(r=>r.code===201)
  const loser = result.racers.find(r=>r.code===409)
  assert.ok(winner.empty && loser.full)
  assert.equal(loser.reason,'报名人数已满')
  assert.deepEqual(new Set((await getRoster(p,id)).items.map(x=>x.name)),new Set(['已报名同学',winner.name]))
  assert.equal(result.roster.count,2)
  assert.equal(writes.filter(x => x === stateUrl(id)+'/race').length,1)
  for (const r of result.racers) {
    const text = await dialog(p).getByRole('article',{name:r.name+'报名端'}).innerText()
    assert.ok(text.includes(r.status) && text.includes(r.code) && text.includes(r.ms+' ms'))
  }
  if (stale) {
    try {
      const denied = await action(stale,state,'race')
      assert.equal(denied.status(),409)
      assert.equal((await getRoster(p,id)).total,2)
    } finally { await stale.context().close() }
  }
  if (run === 1) {
    await shot(p,'02-seat-result')
    await p.reload()
    await phase(p,'seat','passed').waitFor()
    assert.equal((await getDemo(p,id)).roundId,state.roundId)
  }
  await verifyList(p,state,null,2)
  if (run === 1) {
    await p.reload()
    await row(p,id).waitFor()
    assert.equal(await dialog(p).count(),0)
  }
  await show(p,state)
  await finish(p,state,run)
  console.log('PASS 报名 ' + run + '：' + winner.name + ' ' + winner.code + ' / ' + loser.name + ' ' + loser.code +
    '，原行 #' + id + ' '+ state.title + '，真实名单 1/2 → 2/2')
}
async function checkEdit(p,state,run) {
  const id = state.activityId
  await show(p,state)
  assert.equal(state.baseline.location,'G324')
  assert.equal(state.baseline.capacity,100)
  const actionName = run === 1 ? 'race' : 'first-b'
  const result = await respond(p,btn(dialog(p),run===1?'同时提交编辑':'让乙先提交'),stateUrl(id)+'/'+actionName)
  assert.equal(result.phase,'conflict',result.error || '未验证一次版本冲突')
  assert.deepEqual(result.results.map(r=>r.status).sort(),[200,409])
  const winner = result.results.find(r=>r.status===200)
  const loser = result.results.find(r=>r.status===409)
  assert.equal(loser.conflict,true)
  assert.equal(result.loser,loser.name)
  if (run===2) assert.match(winner.name,/乙/)
  assert.equal(result.readback.version,state.baseline.version+1)
  const persisted = await getActivity(p,id)
  assert.deepEqual([persisted.location,persisted.capacity,persisted.version],
    [result.readback.location,result.readback.capacity,result.readback.version])
  await dialog(p).getByText('冲突方的草稿仍保留：').waitFor()
  if (run === 1) await shot(p,'03-edit-conflict')
  const review = await respond(p,btn(dialog(p),'加载最新值'),stateUrl(id)+'/load')
  assert.equal(review.phase,'review')
  assert.equal((await getActivity(p,id)).version,persisted.version,'加载不能重试或提交')
  await p.reload()
  await phase(p,'edit','review').waitFor()
  assert.equal(p.url(),link(id,'edit'))
  assert.equal((await getDemo(p,id)).roundId,state.roundId)
  assert.equal(await seat(p).count(),0)
  await btn(dialog(p),'应用保留的草稿').click()
  assert.equal((await getActivity(p,id)).version,persisted.version,'仅打开二次确认不能提交')
  const final = await respond(p,btn(dialog(p),'确认应用草稿'),stateUrl(id)+'/apply')
  assert.equal(final.phase,'passed',final.error || '未能完成合并')
  assert.equal(final.passed,true)
  assert.deepEqual([final.readback.location,final.readback.capacity,final.readback.version],['G328',200,persisted.version+1])
  if (run === 1) {
    await shot(p,'04-edit-result')
    await p.setViewportSize({width:390,height:820})
    await shot(p,'05-edit-mobile')
    await p.setViewportSize({width:1280,height:720})
  }
  await verifyList(p,state,'G328',200)
  await btn(row(p,id),'详情').click()
  await dialog(p).getByText(/G328/).waitFor()
  await btn(dialog(p),'关闭').last().click()
  await show(p,state)
  await finish(p,state,run)
  console.log('PASS 编辑 ' + run + '：' + winner.name + '成功/' + loser.name + '版本冲突；原行 #' + id + ' ' +
    state.title + '，确认应用后 G328、200 人')
}

try {
  page = await signed()
  page.on('request',r => { if (r.method()==='POST' && r.url().startsWith(demos)) writes.push(r.url()) })
  assert.equal(await btn(page,'并发演示').count(),0,'不应保留工作台全局演示按钮')
  await page.goto(base+'/#concurrency-demo')
  await page.getByText(/演示已移到活动行/).waitFor()
  assert.equal(new URL(page.url()).hash,'')
  if (local) await prepareOrdinary(page)
  const currentRun = []
  for (const scenario of scope ? [scope] : ['seat','edit']) {
    for (let run=1;run<=2;run++) {
      if (run===1) {
        await page.getByRole('searchbox').fill('排除专用标记 ' + randomUUID().slice(0,8))
        await btn(page,'查询').click()
        await page.getByText('暂无符合条件的活动',{exact:true}).waitFor()
      } else if (await btn(page,'重置').isVisible()) {
        await btn(page,'重置').click()
        await page.locator('.activities[aria-busy=false]').waitFor()
      }
      const state = await create(page,scenario,run===1)
      if (currentRun.length === 0) await protect(page,state)
      if (currentRun.length && local) {
        const source = currentRun.at(-1)
        assert.equal((await action(page,state,'race',source.roundId)).status(),409)
        assert.equal((await getDemo(page,state.activityId)).phase,'ready')
      }
      if (scenario === 'seat') await checkSeat(page,state,run)
      else await checkEdit(page,state,run)
      currentRun.push(state)
    }
  }
  if (local) {
    await page.goto(link(ordinary.id,'seat'))
    await page.getByText(/当前账号无权查看/).waitFor()
    assert.equal(await dialog(page).count(),0)
    assert.equal(new URL(page.url()).hash,'')
  }
  assert.deepEqual(errors,[])
  const keepInfo = currentRun.filter(x=>retained.has(x.activityId)).map(x=>({id:x.activityId,title:x.title,scenario:x.scenario}))
  if (keepInfo.length) console.log('保留示例：' + JSON.stringify(keepInfo))
  console.log('PASS 普通列表同一 ID、筛选定位、旧书签、错场景、刷新/关闭、清理与访问边界')
} finally {
  try {
    for (const info of created.values()) {
      if (retained.has(info.activityId)) continue
      try {
        const existing = await page.request.get(api+'/'+info.activityId)
        if (existing.status()===404) continue
        const {activity} = await assertBody(existing,200)
        if (activity.name!==info.title || activity.demoScenario!==info.scenario) throw Error('只清理本次创建的活动')
        let s = await getDemo(page,info.activityId)
        if (s.phase!=='ended') s = await assertBody(await action(page,s,'end'),200)
        if (s.phase!=='ended') throw Error('未能确认活动已结束')
        const cleaned = await assertBody(await action(page,s,'cleanup'),200)
        assert.equal(cleaned.phase,'cleaned')
      } catch (e) { console.error('请核对本轮演示活动 #' + info.activityId + ' 是否已清理：' + e.message) }
    }
    if (ordinary) {
      const a = await getActivity(page,ordinary.id)
      assert.equal(a.name,ordinaryTitle)
      assert.ok(!a.demoScenario && a.capacity===13)
      assert.equal((await signedWrite(page,'DELETE',api+'/'+a.id,{version:a.version})).status(),204)
    }
  } finally { await browser.close() }
}
