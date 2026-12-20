import assert from 'node:assert/strict'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright-core'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'

const vite = await createServer({configFile:false, plugins:[vue()], root:fileURLToPath(new URL('.',import.meta.url)),logLevel:'error',server:{host:'127.0.0.1',port:5324,strictPort:false,hmr:false}})
await vite.listen()
let browser
try {
  const base = 'http://127.0.0.1:' + vite.httpServer.address().port
  browser=await chromium.launch({channel:'chrome'})
  for (const width of [1280,390]) {
    const ctx=await browser.newContext({viewport:{width,height:810}})
    try {
      const page=await ctx.newPage()
      page.setDefaultTimeout(8000)
      const seen=[], errors=[]
      page.on('pageerror', e=>errors.push(e.message))
      await ctx.route('**/*', async route=>{
        const req=route.request(), u=new URL(req.url())
        if(u.origin!==base) return route.abort()
        if(!u.pathname.startsWith('/api/')) return route.continue()
        seen.push([req.method(),u.pathname])
        const send=(status,json)=>route.fulfill({status,json})
        if(u.pathname==='/api/auth/me') return send(200,{username:'admin',displayName:'Fixture admin'})
        if(u.pathname==='/api/activities/types') return send(200,[{id:1,name:'Fixture type'}])
        if(u.pathname==='/api/activities') return send(200,{items:[{id:105,name:'Ordinary fixture',typeId:1,typeName:'Fixture type',location:'Campus',status:'UNPUBLISHED',startTime:'2099-01-01T12:00:00',endTime:'2099-01-01T14:00:00',registeredCount:0,capacity:42}],total:1,page:1,pageSize:8})
        return send(404,{message:'Unexpected request'})
      })
      const create=page.getByRole('button',{name:/^\u521b\u5efa\u6d3b\u52a8$/})
      for(const hash of ['#activity-demo=101&scenario=seat','#concurrency-demo','#activity-demo=102&scenario=edit']) {
        await page.goto(base+'/'+hash)
        await page.getByText('Ordinary fixture',{exact:true}).waitFor()
        assert.equal(await create.count(),1)
        assert.equal(await page.getByRole('dialog').count(),0)
        assert.equal(await page.locator('.create-choices,.demo-badge,.row-menu').count(),0)
        assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
      }
      await page.evaluate(()=>{location.hash='#activity-demo=599&scenario=seat'})
      await page.reload()
      await page.getByText('Ordinary fixture',{exact:true}).waitFor()
      await create.click()
      await page.getByRole('dialog').waitFor()
      assert.ok(seen.every(([method,path]) => method==='GET' && ['/api/auth/me','/api/activities/types','/api/activities'].includes(path)),JSON.stringify(seen))
      assert.deepEqual(errors,[])
      console.log('PASS legacy bookmarks are inert; ordinary creation opens; width='+width)
    } finally { await ctx.close() }
  }
} finally {
  try { await browser?.close() } finally { await vite.close() }
}

