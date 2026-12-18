// 隔离浏览器测试：使用正式工作台入口，只将 /api 响应替换为内存中的虚构数据。
// 独立 Vite 不加载项目的开发代理。浏览器拒绝非本次环回服务的所有请求。
import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
import { mkdirSync } from 'node:fs'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import { chromium } from 'playwright-core'

const app = await createServer({configFile:false,plugins:[vue()],root:fileURLToPath(new URL('.',import.meta.url)),
  logLevel:'error',server:{host:'127.0.0.1',port:5347,strictPort:false,hmr:false}})
await app.listen()
const base = 'http://127.0.0.1:' + app.httpServer.address().port
let browser
const img = fileURLToPath(new URL('./coverage/manual-checkin/',import.meta.url))
mkdirSync(img,{recursive:true})
const at = '2026-12-15T12:30:35'
const event = {id:7001,name:'签到演练（虚构）',location:'测试教室',status:'OPEN',typeId:1,typeName:'测试',
  description:'仅隔离测试',capacity:20,registeredCount:4,publishedAt:at,startTime:'2026-12-17T14:00:00',
  endTime:'2026-12-17T17:00:00',registrationDeadline:'2026-12-17T13:00:00',version:1}
const sample = {...event,id:7002,name:'演示活动（虚构）',demoScenario:'seat'}
const initial = [
  {id:301,name:'样例同学',college:'虚构甲学院',maskedPhone:'139****0101'},
  {id:302,name:'样例同学',college:'虚构乙学院',maskedPhone:'139****0202',checkedInAt:at,checkinMethod:'SCAN'},
  {id:303,name:'样例三',college:'虚构丙学院',maskedPhone:'139****0303'},
  {id:304,name:'样例四',college:'虚构丁学院',maskedPhone:'139****0404'}]
const button=(sc,n)=>sc.getByRole('button',{name:n,exact:true})
const row=(p,id)=>p.locator('tr[data-registration-id="'+id+'"]')
const activity=(p,id)=>p.locator('tr[data-activity-id="'+id+'"]')
const conf=p=>p.locator('dialog.attendance-confirm[open]')
const roster=p=>p.getByRole('dialog',{name:'签到记录',exact:true})
const summary=p=>roster(p).locator('.roster-summary')
const turn=p=>p.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r))))
function gate(){let enter,release,done;return{entered:new Promise(r=>{enter=r}),until:new Promise(r=>{release=r}),
  finished:new Promise(r=>{done=r}),enter,release,done}}
async function state(p,id,text){await row(p,id).getByText(text,{exact:true}).waitFor()}
async function snap(p,name){
  assert.ok(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth &&
    [...document.querySelectorAll('dialog[open],.sheet-body')].every(e=>e.scrollWidth<=e.clientWidth+1)))
  await p.screenshot({path:img+name+'.png',fullPage:false})
}
async function fixture({mobile=false,ended=false}={}){
  const ctx=await browser.newContext({viewport:mobile?{width:375,height:812}:{width:1366,height:850},isMobile:mobile,locale:'zh-CN'})
  const p=await ctx.newPage()
  p.setDefaultTimeout(7000)
  const people=structuredClone(initial).map(x=>({registeredAt:at,checkedInAt:null,checkinMethod:null,selfCheckinBlocked:false,checkinVersion:0,...x}))
  const data={...event,status:ended?'ENDED':'OPEN'}
  const writes=[], reads=[], unknown=[], errors=[]
  let blockList,blockWrite,blockRow,loseResponse=false
  const db=(id)=>people.find(x=>x.id===id)
  const api='/api/activities/'+data.id
  p.on('pageerror',e=>errors.push(e.message))
  // 一个已在途的旧读取可能无视 abort；UI 的代次也必须防止渲染旧结果。
  await ctx.addInitScript(()=>{
    const original=window.fetch.bind(window)
    window.fetch=(input,opts)=>typeof input==='string'&&/\/registrations(?:\?|\/search)/.test(input)
      ?original(input,{...opts,signal:undefined}):original(input,opts)
  })
  await ctx.route('**/*',async r=>{
    const req=r.request(),u=new URL(req.url()),path=u.pathname,method=req.method()
    if(u.origin!==base)return r.abort()
    const send=(status,obj)=>r.fulfill({status,json:obj})
    if(path==='/api/auth/me')return send(200,{username:'test-admin',displayName:'虚构管理员'})
    if(path==='/api/auth/csrf')return send(200,{token:'isolated-browser-test'})
    if(path==='/api/activities/types')return send(200,[{id:1,name:'测试'}])
    if(path==='/api/activities')return send(200,{items:[data,sample],total:2,page:1,pageSize:8})
    if(path===api)return send(200,{activity:data,attachments:[]})
    const count=people.filter(x=>x.checkedInAt).length
    if(path===api+'/checkin'&&method==='GET')return send(200,{...data,activityVersion:1,settingVersion:0,state:ended?'ENDED':'UNSET',
      serverTime:ended?'2026-12-18T13:00:00':'2026-12-17T13:00:00',checkedInCount:count,setting:null})
    if(path===api+'/registrations'||path===api+'/registrations/search'){
      const args=method==='POST'?req.postDataJSON():Object.fromEntries(u.searchParams)
      let found=people.filter(x=>(args.checkedIn==null||!!x.checkedInAt===(String(args.checkedIn)==='true')) &&
        (!args.keyword||x.name.includes(args.keyword)||x.college.includes(args.keyword)))
      const n=Number(args.page)||1, reply={items:structuredClone(found.slice(2*n-2,2*n)),total:found.length,
        registeredCount:4,checkedInCount:count,page:n,pageSize:2}
      reads.push({list:true,page:n,keyword:args.keyword||'',checkedIn:args.checkedIn})
      if(blockList){const g=blockList;blockList=null;g.enter();await g.until;try{await send(200,reply)}finally{g.done()}return}
      return send(200,reply)
    }
    const m=path.match(/^\/api\/activities\/7001\/checkin\/registrations\/(\d+)(\/operation)?$/)
    if(m){
      const x=db(Number(m[1]))
      if(!x)return send(404,{message:'未找到'})
      const view=()=>({registrationId:x.id,checkedInAt:x.checkedInAt,checkinMethod:x.checkinMethod,
        selfCheckinBlocked:x.selfCheckinBlocked,checkinVersion:x.checkinVersion})
      if(!m[2]&&method==='GET'){
        reads.push({row:x.id})
        if(blockRow){const g=blockRow;blockRow=null;g.enter();await g.until;g.done()}
        return send(200,view())
      }
      if(m[2]&&method==='POST'){
        const body=req.postDataJSON(),{action,expectedVersion}=body
        assert.deepEqual(Object.keys(body).sort(),['action','expectedVersion'])
        assert.equal(req.headers()['x-csrf-token'],'isolated-browser-test')
        writes.push({id:x.id,action,expectedVersion})
        if(blockWrite){const g=blockWrite;blockWrite=null;g.enter();await g.until;g.done()}
        if(expectedVersion!==x.checkinVersion)return send(409,{message:'Mock internal detail MUST_NOT_RENDER'})
        if(action==='MANUAL_CHECKIN'&&!x.checkedInAt)Object.assign(x,{checkedInAt:at,checkinMethod:'MANUAL'})
        else if((action==='REVOKE'||action==='REVOKE_AND_BLOCK')&&x.checkedInAt)
          Object.assign(x,{checkedInAt:null,checkinMethod:null,selfCheckinBlocked:action==='REVOKE_AND_BLOCK'})
        else if(action==='RESTORE_SELF_CHECKIN'&&x.selfCheckinBlocked)x.selfCheckinBlocked=false
        else return send(409,{message:'状态冲突'})
        x.checkinVersion++
        if(loseResponse){loseResponse=false;return send(503,{message:'Mock internal detail MUST_NOT_RENDER'})}
        return send(200,view())
      }
    }
    if(path.startsWith('/api/')){if(!/map/.test(path))unknown.push(method+' '+path);return send(404,{message:'测试服务未启用'})}
    return r.continue()
  })
  await p.goto(base)
  await button(activity(p,data.id),'签到管理').waitFor()
  return {ctx,p,people,db,writes,reads,unknown,errors,holdList:()=>blockList=gate(),
    holdWrite:()=>blockWrite=gate(),holdRow:()=>blockRow=gate(),loseReply:()=>{loseResponse=true}}
}
async function records(p){await button(activity(p,event.id),'签到管理').click();await button(p,'查看签到记录').click();await row(p,301).waitFor()}
async function apply(p,id,entry,confirmName,block=false){
  await button(row(p,id),entry).click()
  if(block)await conf(p).getByRole('radio',{name:'撤销并禁止本场自主签到'}).check()
  await button(conf(p),'确认'+confirmName).click()
  await conf(p).waitFor({state:'hidden'})
  await p.waitForFunction(()=>!document.querySelector('.roster-footer button:last-child')?.disabled)
}
async function finish(f){
  assert.deepEqual(f.unknown,[]);assert.deepEqual(f.errors,[])
  await f.ctx.close()
}
try {
  browser=await chromium.launch({channel:'chrome'})
  const f=await fixture(),{p}=f
  assert.equal(await button(activity(p,sample.id),'签到管理').count(),0)
  await button(activity(p,event.id),'报名名单').click()
  await row(p,301).waitFor();assert.equal(await button(p,'手动签到').count(),0)
  await button(p,'返回列表').click()
  await button(activity(p,event.id),'签到管理').click()
  await p.locator('input[name=radiusMeters]').fill('245')
  await button(p,'查看签到记录').click();await state(p,302,'扫码签到')
  await button(row(p,301),'手动签到').click()
  const c=conf(p)
  for(const text of ['签到演练（虚构）','报名编号 #301','虚构甲学院','139****0101'])assert.ok((await c.innerText()).includes(text))
  assert.equal(await c.locator('textarea,input[type=text]').count(),0)
  await button(c,'取消').click();assert.equal(f.writes.length,0)
  console.log('PASS 1 公布的普通活动入口、演示隔离、报名名单只读、同名目标、取消零写入')

  const slow=f.holdList()
  await p.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));await slow.entered
  await button(row(p,301),'手动签到').click()
  const write=f.holdWrite(), read=f.holdRow()
  await button(c,'确认手动签到').evaluate(b=>{b.click();b.click()})
  await write.entered;assert.equal(f.writes.length,1);write.release();await read.entered
  read.release();await state(p,301,'管理员签到')
  slow.release();await slow.finished;await turn(p)
  assert.match(await summary(p).innerText(),/已签到\s*2\s*人/)
  assert.equal(f.writes[0].id,301)
  assert.ok(f.reads.some(r=>r.row===301));assert.equal(f.db(302).checkinVersion,0)
  await snap(p,'01-desktop-roster')
  console.log('PASS 2 双击单提交、迟到读不会覆盖新结果、逐条与汇总独立回读、正确重名记录')

  await apply(p,301,'撤销签到','撤销并禁止自主签到',true);await state(p,301,'已禁止自主签到')
  await apply(p,301,'手动签到','手动签到');await state(p,301,'管理员签到');await state(p,301,'已禁止自主签到')
  await button(row(p,301),'撤销签到').click()
  assert.ok(await c.getByRole('radio',{name:'普通撤销（允许自主签到）'}).isChecked())
  assert.ok(!await c.getByRole('radio',{name:'撤销并禁止本场自主签到'}).isChecked())
  assert.ok((await c.innerText()).includes('同时恢复本场自主签到权限'))
  await button(c,'确认撤销签到').click();await state(p,301,'未签到');assert.equal(f.db(301).selfCheckinBlocked,false)
  console.log('PASS 3 限制不随手动签到清除、普通撤销默认且明确恢复权限')

  await apply(p,302,'撤销签到','撤销并禁止自主签到',true);await state(p,302,'未签到')
  await button(row(p,302),'恢复自主签到').click()
  await button(c,'取消').click();assert.equal(f.db(302).selfCheckinBlocked,true)
  await apply(p,302,'恢复自主签到','恢复自主签到')
  assert.ok(!f.db(302).selfCheckinBlocked&&!f.db(302).checkedInAt)
  await button(row(p,301),'手动签到').click()
  Object.assign(f.db(301),{checkedInAt:at,checkinMethod:'SCAN',checkinVersion:f.db(301).checkinVersion+1})
  const before=f.writes.length
  await button(c,'确认手动签到').click()
  await state(p,301,'扫码签到');await p.getByText(/这条签到记录已发生变化/).waitFor()
  assert.equal(f.writes.length,before+1);assert.equal(f.db(301).checkinMethod,'SCAN')
  assert.ok(!(await p.locator('body').innerText()).includes('MUST_NOT_RENDER'))
  console.log('PASS 4 单独恢复不签到、冲突不自动重试、不展示服务端原始异常')

  const display=await f.ctx.newPage();await display.goto(base+'/activities/7001/checkin/display')
  await display.locator('.places strong',{hasText:'1'}).waitFor()
  await p.getByLabel('查询报名人').fill('样例');await p.getByLabel('签到状态').selectOption({label:'未签到'})
  await button(roster(p),'查询').click();await button(roster(p),'下一页').click();await row(p,304).waitFor()
  await p.getByLabel('查询报名人').fill('尚未提交的检索')
  await apply(p,304,'手动签到','手动签到')
  assert.equal(await row(p,304).count(),0);await row(p,302).waitFor()
  assert.match(await summary(p).innerText(),/已签到\s*2\s*人/)
  assert.equal(await p.getByLabel('查询报名人').inputValue(),'尚未提交的检索')
  assert.ok(f.reads.some(r=>r.row===304));assert.equal(f.reads.filter(r=>r.list).at(-1).keyword,'样例')
  assert.equal(f.reads.filter(r=>r.list).at(-1).page,1)
  await display.locator('.places strong',{hasText:'2'}).waitFor({timeout:11000})
  await button(roster(p),'返回签到管理').click();assert.equal(await p.locator('input[name=radiusMeters]').inputValue(),'245')
  assert.match(await p.locator('.attendance').innerText(),/已签到\s*2\s*\/\s*4/)
  console.log('PASS 5 筛选移出、空末页回退、保留未提交查询与签到草稿、管理页和独立投屏同步')
  await finish(f)

  const g=await fixture({mobile:true,ended:true}),m=g.p
  await records(m)
  await apply(m,302,'撤销签到','撤销并禁止自主签到',true)
  await apply(m,302,'手动签到','手动签到');await state(m,302,'已禁止自主签到')
  await button(row(m,302),'恢复自主签到').click()
  await snap(m,'02-mobile-confirm');await button(conf(m),'确认恢复自主签到').click()
  await row(m,302).getByText('已禁止自主签到',{exact:true}).waitFor({state:'hidden'})
  await state(m,302,'管理员签到');assert.equal(g.db(302).selfCheckinBlocked,false)
  assert.equal(g.db(302).checkinMethod,'MANUAL');await m.reload();await records(m);await state(m,302,'管理员签到')
  await button(roster(m),'返回签到管理').click()
  assert.equal(await m.locator('form#checkin-form').count(),0)
  console.log('PASS 6 手机窄屏、已结束仍可修正、解除限制不改变已签到、刷新回读、时段未变')
  await finish(g)

  const h=await fixture(), tablet=h.p
  await records(tablet);h.loseReply()
  await apply(tablet,301,'手动签到','手动签到');await state(tablet,301,'管理员签到')
  await tablet.getByText(/未能确认操作结果.*当前为管理员签到/).waitFor()
  assert.equal(h.writes.length,1);assert.ok(h.reads.some(r=>r.row===301))
  assert.ok(!(await tablet.locator('body').innerText()).includes('MUST_NOT_RENDER'))
  console.log('PASS 7 提交后响应异常只回读不重发，显示可查证状态')
  await finish(h)

  const pub=await browser.newContext({permissions:['geolocation'],geolocation:{latitude:34,longitude:108},
    viewport:{width:375,height:812},isMobile:true,locale:'zh-CN'})
  const phone=await pub.newPage(),url='/api/public/activities/mock-public/checkin'
  const counters={scan:0,submit:0}
  await pub.route('**/*',async r=>{
    const u=new URL(r.request().url())
    if(u.origin!==base)return r.abort()
    if(u.pathname==='/api/auth/csrf')return r.fulfill({json:{token:'isolated-browser-test'}})
    if(u.pathname===url+'/scan'){counters.scan++;return r.fulfill({json:{name:event.name,location:event.location,token:'mock-single-use',
      serverTime:'2026-12-17T13:00:00',expiresAt:'2026-12-17T13:02:00',closesAt:'2026-12-17T13:30:00'}})}
    if(u.pathname===url){counters.submit++;return r.fulfill({status:409,json:{message:'请联系现场管理员核实签到'}})}
    if(u.pathname.startsWith('/api/'))throw Error('Unexpected route')
    return r.continue()
  })
  await phone.goto(base+'/events/mock-public/checkin#'+'A'.repeat(43))
  await phone.getByLabel('报名手机号').fill('13900000301')
  await button(phone,'定位并签到').click()
  await phone.getByRole('heading',{name:'请联系现场管理员核实签到'}).waitFor()
  assert.equal(await phone.getByLabel('报名手机号').count(),0)
  assert.doesNotMatch(await phone.locator('body').innerText(),/代签|违规|封禁|13900000301/)
  assert.deepEqual(counters,{scan:1,submit:1})
  await snap(phone,'03-participant-feedback')
  console.log('PASS 8 参与者扫码受限反馈中性清晰，不公开推断、手机号或管理员资料')
  await pub.close()
} finally {await browser?.close();await app.close()}
