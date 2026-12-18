// Local browser acceptance against the production build and the deployed page CSP.
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { randomUUID } from 'node:crypto'
import { chromium } from 'playwright-core'
import { toBrowser, toMap } from './src/checkinMap.js'
const pt = (lng,lat) => ({ getLng: () => lng, getLat: () => lat })
const coords = { longitude:108, latitude:34 }
const fakeTransform = { convertFrom([x,y],type,cb) {
  assert.equal(type,'gps')
  cb('complete',{ locations:[pt(x+.005+.001*(x-108),y-.003)] })
}}
assert.deepEqual(await toBrowser(fakeTransform,await toMap(fakeTransform,coords)),coords)
const rounding = { convertFrom([x,y],_,cb) { cb('complete',{locations:[pt(x+.0050016+.00036*(x-108),y)]}) } }
const roundTrip = await toBrowser(rounding,pt(108,34))
assert.deepEqual(roundTrip,{longitude:107.995,latitude:34})
assert.ok(Math.abs((await toMap(rounding,roundTrip)).getLng()-108)<=.000002)
let attempts=0
await assert.rejects(toBrowser({convertFrom(_p,_t,cb){attempts++;cb('complete',{locations:[pt(109,35)]})}},pt(108,34)))
assert.equal(attempts,4)

const cfg=await readFile(new URL('../deploy/https.template',import.meta.url),'utf8')
const parentPolicy=cfg.split('\n').find(x=>x.includes('~^/(?:admin/map-pilot)?') && x.includes('default-src'))?.split('"')[1]
const framePolicy=cfg.split('\n').find(x=>x.includes('add_header Content-Security-Policy') && x.includes('sandbox allow-scripts'))?.split('"')[1]
const publicPolicy=cfg.split('\n').find(x=>x.trimStart().startsWith('default "default-src') && x.includes('frame-ancestors'))?.split('"')[1]
assert.ok(parentPolicy && publicPolicy && framePolicy)
assert.match(parentPolicy,/frame-src https:\/\/__IP__\/checkin-map-frame\.html;/)
assert.match(publicPolicy,/frame-src 'none';/)
assert.ok(!parentPolicy.includes('unsafe-eval') && framePolicy.includes('unsafe-eval'))
let pilotStatus=200, generation=randomUUID(), charges=0, loads=0, saves=0, saved
let providerStatus=200, failConvert=false, failBoot=false, failMap=false, pilotAuthorized=true
let probes=0
const requests=[]
const event={
 id:1, version:2, name:'地图独立搜索验收', location:'南校区', typeName:'讲座', publicCode:'mock-map-pilot',
 startTime:'2027-01-01T10:00:00',endTime:'2027-01-01T11:00:00',publishedAt:'2026-12-10T10:00:00',
 registrationDeadline:'2026-12-31T12:00:00',registeredCount:0,capacity:10,status:'OPEN'
}
const initial=()=>({ opensAt:event.startTime,closesAt:event.endTime,
 latitude:34,longitude:108,radiusMeters:100,refreshIntervalSeconds:30 })
saved=initial()
const server=createServer(async (req,res)=>{
 try {
  const url=new URL(req.url,base), path=url.pathname
  const isAuthenticated=req.headers.cookie==='mock=admin'
  function send(status,data,headers={}) {
    if (data && typeof data!=='string' && !Buffer.isBuffer(data)) {
      headers['Content-Type']='application/json'; data=JSON.stringify(data)
    }
    res.writeHead(status,headers);res.end(req.method==='HEAD'?undefined:data)
  }
  if (path==='/__checkin-map/config'){
    if (!isAuthenticated || req.headers['sec-fetch-site']!=='same-origin') return send(401)
    if (req.method==='HEAD') probes++
    if(!pilotAuthorized)return send(403)
    if(pilotStatus!==200)return send(pilotStatus)
    if(req.method==='GET')charges++
    return send(200,{webKey:'x'.repeat(32)},{'X-Map-Generation':generation,'Cache-Control':'no-store'})
  }
  if (path.startsWith('/_AMapService/')){
    requests.push({site:req.headers['sec-fetch-site'],origin:req.headers.origin,
      bad:['key','callback','jscode'].some(key=>url.searchParams.has(key)),path})
    if(!isAuthenticated || !pilotAuthorized || req.headers['sec-fetch-site']!=='same-origin') return send(403)
    if(providerStatus!==200)return send(providerStatus,undefined,{'Retry-After':'100'})
    if(path.endsWith('/convert')){
      if(failConvert)return send(200,{status:'0',info:'failed'})
      const [x,y]=url.searchParams.get('locations').split(',').map(Number)
      return send(200,{status:'1',locations:(x+.005)+','+(y-.003)})
    }
    const keyword=url.searchParams.get('keywords')
    if(keyword==='迟到查询')await new Promise(r=>setTimeout(r,650))
    if(keyword==='无结果')return send(200,{status:'1',pois:[]})
    const title=keyword==='迟到查询'?'不应出现旧结果':'西安电子科技大学南校区'
    return send(200,{status:'1',pois:[
      {name:title,address:'西安市 长安区 西沣路兴隆段',location:'108.015,34.007'},
      {name:'西安电子科技大学北校区',address:'西安市 雁塔区 太白南路',location:'108.33,34.283'}]})
  }
  if (path==='/csp-probe.js')return send(200, 'try { new Function("return 1"); window.evalWasBlocked=false } catch { window.evalWasBlocked=true }', {'Content-Type':'application/javascript'})
  if (path==='/api/auth/me')return isAuthenticated?send(200,{username:'admin',displayName:'管理员'}):send(401)
  if (path==='/api/auth/csrf')return send(200,{token:'mock'})
  if (path==='/api/activities/types')return send(200,[{id:1,name:'讲座'}])
  if (path==='/api/activities')return send(200,{items:[event],total:1,pageSize:8,page:1})
  if (path.startsWith('/api/') && path.endsWith('/registrations'))return send(200,{total:0,items:[],registeredCount:0,checkedInCount:0})
  if (/^\/api\/activities\/\d+\/checkin$/.test(path)){
    if (req.method==='PUT'){
      const body=await Array.fromAsync(req)
      const {version, activityVersion, ...fields}=JSON.parse(Buffer.concat(body).toString())
      assert.equal(version,1+saves)
      assert.equal(activityVersion,event.version)
      saved=fields
      saves++
    }
    return send(200,{...event, setting:{...saved,version:1+saves}, settingVersion:1+saves, activityVersion:event.version, serverTime:'2026-12-16T12:00:00',
      checkedInCount:0,registeredCount:0,state:'SCHEDULED'})
  }
  if (path.startsWith('/api/'))return send(200,{activity:event,attachments:[]})
  if (['/checkin-map-frame.html','/admin/map-pilot'].includes(path) && !isAuthenticated)return send(401)
  const frame=path==='/checkin-map-frame.html'
  const file=frame||path==='/checkin-map-frame.js'||path.startsWith('/assets/')||path==='/campus.svg'?path.slice(1):'index.html'
  const ext=file.split('.').at(-1)
  return send(200,await readFile(new URL('./dist/'+file,import.meta.url)),{
    'Content-Type':{html:'text/html; charset=utf-8',js:'application/javascript; charset=utf-8',css:'text/css',svg:'image/svg+xml'}[ext],
    ...(frame?{'Content-Security-Policy':framePolicy.replace('https://__IP__',base)}:
      ext==='html'?{'Content-Security-Policy':(['/','/admin/map-pilot'].includes(path)?parentPolicy:publicPolicy).replace('https://__IP__',base),'Referrer-Policy':'no-referrer'}:{})
  })
 }catch{if(!res.headersSent)res.writeHead(500);res.end()}
})
await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve))
const base='http://127.0.0.1:'+server.address().port
function vendor(cb,brokenMap) {
  // Demonstrate the real failure mode without executing any external script in this test.
  const allowDynamic = new Function('return 17')
  if (allowDynamic()!==17 || window.origin!=='null') throw new Error('SDK was not confined to its own CSP')
  const point=(x,y)=>({getLng:()=>x,getLat:()=>y})
  const provider=(path,q)=>fetch(window._AMapSecurityConfig.serviceHost+path+'?'+new URLSearchParams(q)).then(r=>r.json())
  class Shape {constructor(o){Object.assign(this,o)} hide(){} getPosition(){return point(...this.position)}}
  window.AMap={
    Map:class {
      constructor(el){if(brokenMap||!el.clientWidth||!el.clientHeight)throw new Error('mock map failed')
        this.el=el;el.textContent='模拟地图';this.layers=[]}
      on(kind,f){if(kind==='complete')queueMicrotask(f)
        if(kind==='click')this.el.onclick=()=>f({lnglat:point(108.045,34.027)})}
      resize(){}
      add(x){this.layers.push(x); const [circle,marker]=x;this.el.dataset.shape=JSON.stringify([marker.position,circle.radius])}
      remove(x){this.layers=this.layers.filter(y=>!y.some(o=>x.includes(o)))}
      setFitView(){}
      setCenter(p){this.el.dataset.center=JSON.stringify(p)}
      setZoomAndCenter(_,p){this.setCenter(p)}
      getCenter(){return [104,35]}
      getZoom(){return 14}
      destroy(){this.el.onclick=null;this.el.textContent='';delete this.el.dataset.shape}
    },Marker:Shape,Circle:Shape,
    convertFrom([x,y],_,cb){
      const xhr=new XMLHttpRequest()
      xhr.open('GET',window._AMapSecurityConfig.serviceHost+'/v3/assistant/coordinate/convert?locations='+x+','+y)
      xhr.onload=()=>{try{const z=JSON.parse(xhr.responseText);if(z.status!=='1')return cb('error')
        cb('complete',{locations:[point(...z.locations.split(',').map(Number))]})}catch{cb('error')}}
      xhr.onerror=()=>cb('error');xhr.send()
    },
    PlaceSearch:class {
      search(keyword,cb){
        if(keyword==='脚本运输'){
          const name='testJsonpReceiver'
          window[name]=z=>cb('complete',{poiList:{pois:z.pois.map(v=>({...v,location:point(...v.location.split(',').map(Number))}))}})
          const tag=document.createElement('script')
          tag.src=window._AMapSecurityConfig.serviceHost+'/v3/place/text?'+new URLSearchParams({keywords:keyword,callback:name,key:'scrub-me'})
          tag.onerror=()=>cb('error');document.head.appendChild(tag);return
        }
        provider('/v3/place/text',{keywords:keyword,key:'scrub-me'}).then(z=>{
          if(!z.pois.length)return cb('no_data')
          cb('complete',{poiList:{pois:z.pois.map(v=>({...v,location:point(...v.location.split(',').map(Number))}))}})
        }).catch(()=>cb('error'))
      }
    }
  }
  window[cb]?.()
}
const browser=await chromium.launch({channel:'chrome'})
const button=(page,name)=>page.getByRole('button',{name,exact:true})
const searchBox=page=>page.getByRole('searchbox',{name:'搜索签到地点'})
const frame=page=>page.frameLocator('iframe[title="签到地点地图"]')
const closeContext=page=>page.context().close()
async function pageSetup({ geolocation=true, signedIn=true } = {}) {
 const page=await browser.newPage({viewport:{width:940,height:800}, permissions:geolocation?['geolocation']:[],geolocation:coords})
 page.setDefaultTimeout(13000)
 if(signedIn)await page.context().addCookies([{name:'mock',value:'admin',url:base}])
 await page.route('**/*',route=>{
  const u=new URL(route.request().url())
  if(u.origin===base)return route.continue()
  if(u.origin==='https://webapi.amap.com' && u.pathname==='/maps'){
    loads++
    if(failBoot)return route.abort()
    return route.fulfill({contentType:'application/javascript',body:'('+vendor.toString()+')('+
      JSON.stringify(u.searchParams.get('callback'))+','+String(failMap)+')'})
  }
  return route.abort()
 })
 return page
}
async function edit(page){
 await page.goto(base+'/?source=normal-test')
 await button(page,'签到管理').click()
 await button(page,'修改设置').click()
}
const values=async page=>Promise.all(['latitude','longitude','radiusMeters','opensAt','closesAt']
 .map(name=>page.locator('[name="'+name+'"]').inputValue()))
async function ask(page,text){await searchBox(page).fill(text);await searchBox(page).press('Enter')}
async function pickFirst(page){await page.getByRole('button',{name:/西安电子科技大学南校区/}).click()}
async function marker(page,longitude,latitude,radius){
 const box=frame(page).locator('#map')
 await box.getAttribute('data-shape')
 await page.waitForFunction(()=>document.querySelector('iframe')!==null)
 const target=JSON.stringify([[longitude,latitude],radius])
 await frame(page).locator('#map[data-shape='+JSON.stringify(target)+']').waitFor()
}
async function cooldownUI(page,msg){await page.getByText(msg).first().waitFor()}
try {
 let page=await pageSetup()
 const direct=await page.goto(base+'/checkin-map-frame.html')
 assert.match(direct.headers()['content-security-policy'],/sandbox allow-scripts/)
 assert.equal(loads,0)
 const hr=await page.goto(base+'/?source=normal-test')
 assert.ok(!hr.headers()['content-security-policy'].includes('unsafe-eval'))
 assert.ok(hr.headers()['content-security-policy'].includes('frame-src '+base+'/checkin-map-frame.html;'))
 assert.equal(hr.headers()['referrer-policy'],'no-referrer')
 await page.addScriptTag({url:base+'/csp-probe.js'})
 assert.equal(await page.evaluate(()=>window.evalWasBlocked),true)
 await closeContext(page)
 console.log('PASS parent CSP unchanged; child sandbox header; direct frame does not boot SDK')

 const baseline={probes,loads,charges}
 page=await pageSetup({signedIn:false})
 await page.goto(base+'/')
 await page.locator('#username').waitFor()
 assert.equal((await page.request.get(base+'/checkin-map-frame.html')).status(),401)
 assert.equal((await page.request.get(base+'/admin/map-pilot')).status(),401)
 await closeContext(page)
 page=await pageSetup()
 await page.goto(base+'/')
 await button(page,'签到管理').click()
 await button(page,'查看签到记录').click()
 await button(page,'返回签到管理').click()
 await button(page,'修改设置').waitFor()
 assert.deepEqual({probes,loads,charges},baseline)
 await closeContext(page)
 page=await pageSetup()
 for(const path of ['/events/public-fixture','/events/public-fixture/register','/events/public-fixture/display','/events/public-fixture/checkin','/activities/1/checkin/display']){
  const response=await page.goto(base+path)
  assert.match(response.headers()['content-security-policy'],/frame-src 'none';/)
  await page.locator('#app > *').first().waitFor({state:'attached'}).catch(e=>{throw new Error('Public view failed to render: '+path,{cause:e})})
  assert.equal(await page.locator('iframe[title="签到地点地图"]').count(),0)
  assert.equal(await searchBox(page).count(),0)
 }
 assert.deepEqual({probes,loads,charges},baseline)
 await closeContext(page)
 console.log('PASS normal entry stays lazy; public routes, login, overview and records do not load maps')
 pilotAuthorized=false
 page=await pageSetup()
 const denied=page.waitForResponse(r=>r.url().endsWith('/__checkin-map/config')&&r.status()===403)
 await edit(page)
 await denied
 await page.getByText('手动输入坐标',{exact:true}).waitFor()
 assert.equal(await searchBox(page).isVisible(),false)
 assert.equal(await page.locator('iframe[title="签到地点地图"]').count(),0)
 assert.equal(charges,baseline.charges)
 await button(page,'使用当前位置').click()
 await page.getByText('已选：当前位置',{exact:true}).waitFor()
 await closeContext(page)
 pilotAuthorized=true
 console.log('PASS administrator not allowed to use maps still has manual and GPS fallback')
 page=await pageSetup()
 const legacy=await page.goto(base+'/admin/map-pilot')
 assert.ok(legacy.headers()['content-security-policy'].includes('frame-src '+base+'/checkin-map-frame.html;'))
 await button(page,'签到管理').click()
 await button(page,'修改设置').click()
 await searchBox(page).waitFor()
 assert.equal(await button(page,'地图选点').getAttribute('aria-expanded'),'false')
 assert.equal(loads,baseline.loads)
 assert.equal(charges,baseline.charges)
 await closeContext(page)
 console.log('PASS old authenticated bookmark uses the same settings without loading SDK')

 page=await pageSetup()
 await edit(page)
 const before=await values(page)
 await ask(page,'西安电子科技大学')
 await page.getByRole('button',{name:/西安电子科技大学南校区/}).waitFor()
 assert.deepEqual(await values(page),before,'不能默认保存第一条')
 assert.equal(await button(page,'地图选点').getAttribute('aria-expanded'),'false')
 assert.equal(saves,0)
 await pickFirst(page)
 await page.waitForFunction(()=>document.querySelector('[name=longitude]').value==='108.01')
 assert.deepEqual((await values(page)).slice(0,3),['34.01','108.01','100'])
 assert.equal(saves,0)
 await page.locator('[name=radiusMeters]').fill('230')
 const persisted=page.waitForResponse(r=>r.request().method()==='PUT' && r.url().endsWith('/checkin'))
 await button(page,'保存修改').click()
 assert.equal((await persisted).status(),200)
 assert.equal(saves,1)
 assert.equal(saved.radiusMeters,230)
 await button(page,'修改设置').click()
 assert.deepEqual((await values(page)).slice(0,3),['34.01','108.01','230'])
 await button(page,'地图选点').click()
 await marker(page,108.015,34.007,230)
 await frame(page).locator('#map').click({position:{x:100,y:90}})
 await page.waitForFunction(()=>document.querySelector('[name=longitude]')?.value==='108.04',undefined,{polling:50}).catch(async error=>{
  const hints=await page.locator('.map-picker [role=status]').allTextContents().catch(()=>[])
  throw new Error('Map click did not update the draft: '+JSON.stringify({fields:await values(page),hints,conversions:requests.filter(x=>x.path.endsWith('/convert')).length}),{cause:error})
 })
 await marker(page,108.045,34.027,230)
 await page.locator('[name=radiusMeters]').fill('250')
 await marker(page,108.045,34.027,250)
 assert.equal(saves,1)
 const target=page.frames().find(f=>f.url().endsWith('/checkin-map-frame.html'))
 assert.equal(await target.evaluate(()=>{try{return !!document.cookie}catch{return false}}),false)
 assert.equal(await target.evaluate(()=>fetch('/api/auth/me',{credentials:'include'}).then(()=>false,()=>true)),true)
 await closeContext(page)
 console.log('PASS collapsed search, explicit selection, save/reopen, map-only adjustment and radius; opaque sandbox')

 failMap=true
 page=await pageSetup()
 await edit(page)
 await button(page,'地图选点').click()
 await button(page,'重试地图').waitFor()
 await ask(page,'脚本运输')
 await pickFirst(page)
 await page.waitForFunction(()=>document.querySelector('[name=longitude]').value==='108.01')
 assert.equal((await values(page))[2],'230')
 await closeContext(page);failMap=false
 console.log('PASS map construction failure does not block independent JSONP search, conversion or draft')

 failBoot=true
 page=await pageSetup()
 await edit(page)
 const marks=await values(page)
 await ask(page,'西安电子科技大学')
 await page.getByText(/地点服务未能加载|地点服务暂不可用|地点服务响应超时/).first().waitFor()
 assert.deepEqual(await values(page),marks)
 failBoot=false
 await ask(page,'迟到查询')
 await page.waitForTimeout(100)
 await ask(page,'西安电子科技大学')
 await page.getByRole('button',{name:/南校区/}).waitFor()
 await page.waitForTimeout(750)
 assert.equal(await page.getByText('不应出现旧结果').count(),0)
 await ask(page,'无结果')
 await cooldownUI(page,'未找到地点，请补充城市或校区名称。')
 assert.deepEqual(await values(page),marks)
 await ask(page,'西安电子科技大学')
 failConvert=true
 await pickFirst(page)
 await cooldownUI(page,'未能确认该地点的坐标，原位置未更改。可重试、定位或手动输入。')
 assert.deepEqual(await values(page),marks)
 failConvert=false
 providerStatus=429
 await ask(page,'西安电子科技大学')
 await page.getByText(/地点服务请求已达上限/).first().waitFor()
 assert.deepEqual(await values(page),marks)
 providerStatus=200
 await closeContext(page)
 console.log('PASS failed SDK retry, stale search, empty results, conversion failure and 429; no draft field changes')

 pilotStatus=503
 page=await pageSetup()
 await edit(page)
 await button(page,'重试地点服务').waitFor()
 pilotStatus=200
 await button(page,'重试地点服务').click()
 await searchBox(page).waitFor()
 await button(page,'地图选点').click()
 await marker(page,108.015,34.007,230)
 pilotStatus=204
 await page.evaluate(()=>window.dispatchEvent(new Event('focus')))
 await page.locator('iframe[title="签到地点地图"]').waitFor({state:'detached'})
 await button(page,'使用当前位置').click()
 await page.waitForFunction(()=>document.querySelector('[name=latitude]').value==='34')
 assert.equal((await values(page))[2],'230')
 await closeContext(page)
 console.log('PASS initial 503 explicit recovery, revocation, locating fallback')
 assert.ok(requests.length>5)
 assert.ok(requests.every(x=>x.site==='same-origin'&&!x.bad&&x.origin!=='null'))
 console.log('PASS provider operations use the authenticated parent and strip credentials/callback')
}finally{
 await browser.close()
 await new Promise(resolve=>server.close(resolve))
}
