// 浏览器模拟：只运行本机 Vite 与受控 API 响应，不使用真实账号、雨云或数据库。
import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'

const baseline = process.argv[2] === '--baseline'
if (process.argv.length !== (baseline ? 3 : 2)) throw Error('node test-activity-demo-navigation.mjs [--baseline]')
const vite = await createServer({
  // Disable the project dev proxy, and avoid its ordinary port even when it is active.
  configFile:false, plugins:[vue()], root:fileURLToPath(new URL('.', import.meta.url)), logLevel:'error',
  server:{host:'127.0.0.1',port:5319,strictPort:false,hmr:false}
})
await vite.listen()
const base = 'http://127.0.0.1:' + vite.httpServer.address().port
const browser = await chromium.launch({channel:'chrome'})
const prefix = '/api/activity-demos/'
const labels = {seat:'模拟并发报名',edit:'模拟多人编辑'}
const initial = [
  {id:101,scenario:'seat',title:'报名样例 A',round:'aaa11100-1111-4111-8111-111111111111'},
  {id:102,scenario:'edit',title:'编辑样例 B',round:'bbb22200-2222-4222-8222-222222222222'},
  {id:103,scenario:'seat',title:'报名样例 C',round:'ccc33300-3333-4333-8333-333333333333'},
  {id:104,scenario:'seat',title:'截止样例 D',round:'ddd44400-4444-4444-8444-444444444444'},
  {id:105,scenario:null,title:'普通活动 E',round:null},
  {id:106,scenario:'seat',title:'无权限的场合 F',round:'fff66600-6666-4666-8666-666666666666'}
]
const [A, B, C, D, E, F] = initial
const cutoff = Date.parse('2026-12-17T15:00:00+08:00')
const btn = (area, name) => area.getByRole('button',{name,exact:true})
const modal = p => p.getByRole('dialog')
const row = (p,target) => p.locator('tbody [data-activity-id="' + target.id + '"]')
const activityCard = (p,x) => p.locator('dialog [data-activity-id="' + x.id + '"]')
const hash = (x, scenario=x.scenario) => '#activity-demo=' + x.id + '&scenario=' + scenario
const navigate = (p,h) => p.evaluate(fragment => { location.hash = fragment }, h)
const expire = p => p.getByText('当前活动已不满足这个场景的初始条件。',{exact:true})
const turn = p => p.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))))
const expectBound = async (p,x,phase='ready') => {
  await p.getByRole('dialog',{name:labels[x.scenario]}).waitFor()
  await activityCard(p,x).and(p.locator('[data-phase="'+phase+'"]')).waitFor()
  // Same ID, scene, round and no stale notices. Check actions after Vue's DOM flush.
  await turn(p)
  assert.equal(new URL(p.url()).hash,hash(x))
  assert.ok((await modal(p).innerText()).includes(x.round.slice(0,8)))
}
function gate() {
  let enter, release, done
  return {
    started: new Promise(r => { enter = r }),
    until: new Promise(r => { release = r }),
    finished: new Promise(r => { done = r }),
    enter,release,done
  }
}
function participantData() {
  return {count:1,capacity:2,listCount:1,listCapacity:2,total:1,names:['已报名同学']}
}
function snapshot(x) {
  const seat = x.scenario==='seat', roster = participantData()
  return {activityId:x.id,scenario:x.scenario,phase:x.phase,roundId:x.round,title:x.title,baseline:seat?roster:{location:'G324',capacity:100,version:1},
    roster:seat?roster:null,racers:seat?['同学甲','同学乙'].map(name=>({name,status:'等待提交'})):[],results:[],
    events:[{at:'2026-12-17T06:59:59Z',step:'prepare',message:'准备活动'}],error:'',cleanup:'',passed:null}
}

async function setup({lag=null, bResponse=200, nonAbortable=false}={}) {
  const p = await browser.newPage({viewport:{width:1280,height:780},locale:'zh-CN'})
  p.setDefaultTimeout(7000)
  const errors = []
  p.on('pageerror',e=>errors.push(e.message))
  const data = new Map(initial.map(x=>[x.id,{...x,phase:'ready'}]))
  let time = cutoff-60000
  const requests = []
  let cleanupGate, nextCleanupError
  const delay=lag?gate():null
  let held=false
  if (nonAbortable) {
    // Also exercise transports which receive an already-in-flight response after browser abort.
    await p.addInitScript(({detail,round})=>{
      const fetcher=window.fetch.bind(window)
      window.fetch=(input,options)=> input===detail || input===round
        ? fetcher(input,{...options,signal:undefined})
        : fetcher(input,options)
    },{detail:'/api/activities/'+B.id,round:prefix+B.id})
  }
  const detail = x => ({activity:{id:x.id,name:x.title,description:'样例',location:'G324',capacity:x.scenario==='seat'?2:100,
    registeredCount:x.scenario==='seat'?1:0,typeId:1,typeName:'讲座',version:1,demoScenario:x.scenario,
    publishedAt:x.scenario==='seat'?'2026-12-17T12:00:00':null,
    registrationDeadline:'2026-12-17T15:00:00',startTime:'2026-12-17T15:30:00',endTime:'2026-12-17T17:00:00',
    status:x.scenario==='seat'?(x.id===D.id&&time>=cutoff?'CLOSED':'OPEN'):'UNPUBLISHED'},attachments:[]})
  await p.route('**/*',async r=>{
    const req=r.request(), {origin,pathname:path}=new URL(req.url()), method=req.method()
    if(origin!==base)return r.abort()
    const send=(status,json)=>r.fulfill({status,json})
    if(path==='/api/auth/me')return send(200,{username:'admin',displayName:'仅测试管理员'})
    if(path==='/api/auth/csrf')return send(200,{token:'browser-mock-csrf'})
    if(path==='/api/activities/types')return send(200,[{id:1,name:'讲座'}])
    if(path==='/api/activities'){
      const items=[...data.values()].filter(x=>x.id!==F.id&&x.phase!=='cleaned').map(x=>detail(x).activity)
      return send(200,{items,total:items.length,page:1,pageSize:8})
    }
    const detailId=path.match(/^\/api\/activities\/(\d+)$/)?.[1]
    const demo=path.match(/^\/api\/activity-demos\/(\d+)(?:\/(.+))?$/)
    const id=Number(detailId ?? demo?.[1]), target=data.get(id)
    if(!id || !(detailId || demo))return path.startsWith('/api/')?send(404,{message:'未知模拟路由'}):r.continue()
    if(method==='GET' && id===B.id && !held && (lag==='detail'?!!detailId:lag==='round'&&!!demo)){
      held=true
      delay.enter()
      await delay.until
      try {
        await (bResponse===200?send(200,detailId?detail(target):snapshot(target)):send(bResponse,{message:'旧请求失败，不应显示'}))
      } catch(e) {
        if (!p.isClosed() && !/aborted|cancel|disposed|Target|interception/i.test(String(e))) throw e
      } finally { delay.done() }
      return
    }
    if(method==='GET')return !target||target.phase==='cleaned'||target.id===F.id||(!detailId&&!target.scenario)
      ? send(404,{message:'未找到'}) :send(200,detailId?detail(target):snapshot(target))
    if(method==='POST'&&demo?.[2]){
      const body=req.postDataJSON()
      const action=demo[2]
      requests.push({id,action,body})
      if (!target||target.phase==='cleaned'||target.id===F.id||!target.scenario)return send(404,{message:'未找到'})
      if(req.headers()['x-csrf-token']!=='browser-mock-csrf'||body.roundId!==target.round)return send(403,{message:'校验失败'})
      if(action==='end'&&target.phase==='ready'){target.phase='ended';return send(200,snapshot(target))}
      if(action==='cleanup'&&target.phase==='ended'){
        if (nextCleanupError) {
          const status=nextCleanupError
          nextCleanupError=0
          return send(status,{message:'请先同步核对'})
        }
        if(cleanupGate){cleanupGate.enter();await cleanupGate.until}
        if(target.phase!=='ended')return send(404,{message:'已清理'})
        target.phase='cleaned'
        return send(200,{...snapshot(target),cleanup:'本轮演示活动已清理'})
      }
      return send(409,{message:'重复或状态不匹配'})
    }
    return send(404,{message:'未找到'})
  })
  return {p,data,delay,requests,errors,timeTo:t=>time=t,deferCleanup:()=>cleanupGate=gate(),
    rejectNextCleanup:status=>nextCleanupError=status}
}

async function expireDemo() {
  const f=await setup()
  const {p,data,requests,errors}=f
  try {
    await p.goto(base+hash(D))
    await expectBound(p,D)
    assert.equal(await btn(modal(p),'同时提交').count(),1)
    f.timeTo(cutoff+1000)
    await p.reload()
    await expire(p).waitFor()
    assert.equal(new URL(p.url()).hash,hash(D))
    assert.equal(await btn(modal(p),'同时提交').count(),0,'截止后不能执行模拟')
    if(baseline){
      assert.equal(await btn(modal(p),'结束演示').count(),0,'旧版应重现：已截止的 ready 轮没有结束按钮')
      assert.equal(await btn(modal(p),'清理演示活动').count(),0)
      console.log('REPRODUCED #2 已截止 ready 被卡在提示页，无法结束与清理。')
      return
    }
    await btn(modal(p),'结束演示').click()
    await btn(modal(p),'取消').click()
    assert.equal(data.get(D.id).phase,'ready')
    assert.equal(requests.length,0)
    await btn(modal(p),'结束演示').click()
    await btn(modal(p),'确认结束').click()
    await expectBound(p,D,'ended')
    assert.equal(data.get(D.id).phase,'ended')
    assert.equal(await row(p,D).count(),1,'结束不应移除原行')
    assert.deepEqual(requests,[{id:D.id,action:'end',body:{roundId:D.round}}])
    await p.reload()
    await expectBound(p,D,'ended')
    assert.equal(requests.length,1,'刷新不得重发结束')
    await btn(modal(p),'清理演示活动').click()
    await btn(modal(p),'取消').click()
    assert.equal(requests.length,1)
    await btn(modal(p),'清理演示活动').click()
    f.rejectNextCleanup(503)
    await btn(modal(p),'确认清理').click()
    await modal(p).getByText(/演示服务暂不可用/).waitFor()
    assert.equal(data.get(D.id).phase,'ended')
    assert.equal(await btn(modal(p),'清理演示活动').isEnabled(),false,'未知清理结果不可直接重试')
    await btn(modal(p),'重新同步').click()
    await expectBound(p,D,'ended')
    assert.equal(requests.length,2,'同步只读，不重放清理')
    await btn(modal(p),'清理演示活动').click()
    const cleanup=f.deferCleanup()
    await btn(modal(p),'确认清理').evaluate(el=>{el.click();el.click()})
    await cleanup.started
    assert.deepEqual(requests.slice(1),[
      {id:D.id,action:'cleanup',body:{roundId:D.round}},
      {id:D.id,action:'cleanup',body:{roundId:D.round}}
    ])
    cleanup.release()
    await modal(p).waitFor({state:'hidden'})
    await row(p,D).waitFor({state:'detached'})
    for(const x of [A,B,C,E])await row(p,x).waitFor()
    assert.equal(data.get(D.id).phase,'cleaned')
    assert.equal(new URL(p.url()).hash,'')
    await p.reload()
    await row(p,A).waitFor()
    assert.equal(await modal(p).count(),0)
    await navigate(p,hash(D))
    await p.getByText(/演示链接已失效/).waitFor()
    assert.equal(new URL(p.url()).hash,'')
    assert.equal(requests.length,3)
    assert.deepEqual(errors,[])
    console.log('PASS 截止、取消结束、结束保留原行、刷新不重发、取消清理、失败后同步与显式重试、防连击、仅移除目标行。')
  } finally { await p.close() }
}
async function stale(lag,bResponse,destination,nonAbortable) {
  const {p,delay,requests,errors}=await setup({lag,bResponse,nonAbortable})
  try {
    await p.goto(base+hash(A))
    await expectBound(p,A)
    await navigate(p,hash(B))
    await delay.started
    if(destination==='close')await btn(modal(p),'返回活动列表').click()
    else await navigate(p,hash(destination==='A'?A:C))
    if(destination==='C') await expectBound(p,C)
    if(destination==='close')await modal(p).waitFor({state:'hidden'})
    delay.release()
    await delay.finished
    await turn(p)
    if(baseline){
      if(bResponse===200)await expectBound(p,B)
      else {
        await modal(p).waitFor({state:'hidden'})
        await p.getByText(/演示链接已失效/).waitFor()
        assert.equal(new URL(p.url()).hash,'')
      }
      console.log('REPRODUCED #3 B-'+lag+' '+bResponse+' 迟到会替换/关闭已经回到的 A。')
      return
    }
    if(destination==='close'){
      assert.equal(await modal(p).count(),0)
      assert.equal(new URL(p.url()).hash,'')
    }else await expectBound(p,destination==='A'?A:C)
    assert.equal(await p.getByText(/演示链接已失效|暂时无法打开本行演示/).count(),0)
    assert.equal(await p.locator('button.create-main').isEnabled(),true,'旧请求不能滞留 loading')
    assert.equal(await p.locator('.workspace-popover').count(),0)
    assert.deepEqual(requests,[])
    await p.reload()
    if(destination==='close')await row(p,A).waitFor()
    else await expectBound(p,destination==='A'?A:C)
    assert.equal(await modal(p).count(),destination==='close'?0:1)
    assert.deepEqual(requests,[],'刷新不能重放写操作')
    assert.deepEqual(errors,[])
    console.log('PASS A→B→'+destination+'，B '+lag+'/'+bResponse+(nonAbortable?'（模拟底层不理会取消）':''))
  } finally { delay.release(); await p.close() }
}
async function staleBookmark() {
  const {p,delay,requests}=await setup({lag:'round',bResponse:200,nonAbortable:true})
  try {
    await p.goto(base+hash(A))
    await expectBound(p,A)
    await navigate(p,hash(B))
    await delay.started
    await navigate(p,'#concurrency-demo')
    await p.getByText(/演示已移到活动行/).waitFor()
    delay.release()
    await delay.finished
    await turn(p)
    assert.equal(await modal(p).count(),0)
    assert.equal(new URL(p.url()).hash,'')
    assert.deepEqual(requests,[])
    console.log('PASS 旧书签回到列表，撤销未完成的新链接。')
  }finally{delay.release(); await p.close()}
}
async function unmount() {
  const {p,delay,requests,errors}=await setup({lag:'round',bResponse:404,nonAbortable:true})
  try {
    await p.goto(base+hash(A))
    await expectBound(p,A)
    await navigate(p,hash(B))
    await delay.started
    await p.evaluate(()=>window.dispatchEvent(new Event('session-expired')))
    await p.locator('#username').waitFor()
    assert.equal(await modal(p).count(),0)
    delay.release()
    await delay.finished
    await turn(p)
    assert.equal(await modal(p).count(),0)
    assert.equal(await p.getByText(/演示链接已失效|暂时无法打开本行演示/).count(),0)
    assert.deepEqual(requests,[])
    assert.deepEqual(errors,[])
    console.log('PASS 工作台卸载后迟到响应不能重新开窗、提示或写入。')
  }finally{delay.release(); await p.close()}
}
async function limits() {
  const {p,data,requests,errors}=await setup()
  try {
    await p.goto(base)
    for (const x of [A,E]) await row(p,x).waitFor()
    assert.equal(await btn(row(p,E),'更多').count(),0)
    await btn(row(p,A),'更多').click()
    await btn(row(p,A),'模拟多人编辑').click()
    await p.getByText('这行活动的演示场景不匹配。',{exact:true}).waitFor()
    for(const label of ['结束演示','清理演示活动'])assert.equal(await btn(modal(p),label).count(),0)
    // A mismatch opened from the menu is an explanation, not a verified deep link.
    await navigate(p,hash(A,'edit'))
    await p.waitForURL(base+'/')
    await modal(p).waitFor({state:'hidden'})
    for(const h of [hash(E,'seat'),hash(F,'seat'),hash(A,'edit')]){
      await navigate(p,h)
      await p.waitForURL(base+'/')
      assert.equal(await modal(p).count(),0)
    }
    assert.deepEqual(requests,[])
    data.get(D.id).phase='ended'
    await navigate(p,hash(D))
    await expectBound(p,D,'ended')
    await btn(modal(p),'清理演示活动').click()
    data.get(D.id).phase='cleaned' // simulate matching changes committed by another window.
    await btn(modal(p),'确认清理').click()
    await modal(p).waitFor({state:'hidden'})
    await row(p,D).waitFor({state:'detached'})
    for(const x of [A,B,C,E])await row(p,x).waitFor()
    assert.deepEqual(requests,[{id:D.id,action:'cleanup',body:{roundId:D.round}}])
    assert.equal(new URL(p.url()).hash,'')
    assert.deepEqual(errors,[])
    console.log('PASS 普通/场景不匹配/无权限均不能清理；另一窗口已清理时不再尝试写入，不影响其他行。')
  } finally{await p.close()}
}

try {
  await expireDemo()
  if(baseline){
    for(const lag of ['detail','round'])for(const status of [200,404])await stale(lag,status,'A',true)
  }else{
    for(const lag of ['detail','round'])for(const status of [200,404])
      for(const dest of ['A','close','C'])await stale(lag,status,dest,true)
    await stale('detail',200,'A',false)
    await stale('round',200,'close',false)
    await staleBookmark()
    await unmount()
    await limits()
  }
} finally {
  await browser.close()
  await vite.close()
}
