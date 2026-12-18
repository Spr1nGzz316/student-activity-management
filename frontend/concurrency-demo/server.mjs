import { createServer } from 'node:http'
import { randomInt, randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { performance } from 'node:perf_hooks'
import { request } from 'playwright-core'

const serverPort = Number(process.env.ACTIVITY_DEMO_PORT ?? 5198)
const origin = 'http://127.0.0.1:' + serverPort
const api = process.env.ACTIVITY_DEMO_API ?? ''
const password = process.env.ADMIN_TEST_PASSWORD
if (!Number.isInteger(serverPort) || serverPort < 1024 || serverPort > 65535 ||
    process.env.ACTIVITY_DEMO_ISOLATED !== '1' ||
    !/^http:\/\/127\.0\.0\.1:[1-9][0-9]{3,4}$/.test(api) ||
    Number(api.split(':').at(-1)) > 65535 || api === origin || !password) {
  console.error('请指定隔离测试后端：ACTIVITY_DEMO_ISOLATED=1、ACTIVITY_DEMO_API=http://127.0.0.1:<端口>、ADMIN_TEST_PASSWORD。')
  process.exit(2)
}
const timeout = 8000
const assets = Object.fromEntries([['/', 'index.html', 'text/html'], ['/style.css', 'style.css', 'text/css'],
  ['/view.js', 'view.js', 'text/javascript']].map(([path, filename, type]) => [
    path, { body: readFileSync(new URL(filename, import.meta.url)), type }
  ]))
const clean = () => ({
  phase: 'idle', title: '', baseline: null, roster: null,
  racers: [{ name: '同学甲', status: '待准备' }, { name: '同学乙', status: '待准备' }],
  error: '', cleanup: ''
})
let state = clean()
let fixture = null
let contexts = []
let prepared = []
let task
let stopping = false

const opts = { timeout, maxRedirects: 0 }
async function expectStatus(res, status, operation) {
  if (res.status() !== status) {
    if (operation === '创建活动' || operation === '发布活动' || operation === '样例报名') {
      let message
      try { message = (await res.json()).message } catch {}
      if (message) throw new Error(operation + '：HTTP ' + res.status() + ' · ' + safeMessage(message))
    }
    throw new Error(operation + '：HTTP ' + res.status() + '（预期 ' + status + '）')
  }
  return res
}
function safeMessage(value) {
  return String(value).replace(/(?:\d[\s-]?){7,}/g, '【号码已隐藏】')
    .replace(/[A-Za-z0-9_\-+/.=]{20,}/g, '【标识已隐藏】').replace(/[\r\n\t]/g, ' ').slice(0, 120)
}
function readableError(error) {
  if (error?.name === 'TimeoutError') return '请求超时，无法确认该次提交结果'
  if (error?.code === 'ECONNREFUSED' || /ECONNREFUSED/.test(error?.message ?? '')) return '本机测试后端未运行或拒绝连接'
  if (/^apiRequestContext\./.test(error?.message ?? '')) return '本机测试后端连接失败'
  return safeMessage(error?.message ?? error)
}
async function csrf(ctx) {
  const r = await expectStatus(await ctx.get('/api/auth/csrf', opts), 200, '取得会话校验令牌')
  const token = (await r.json()).token
  if (typeof token !== 'string' || !token) throw new Error('测试后端未返回会话校验令牌')
  return token
}
async function newContext() {
  const ctx = await request.newContext({ baseURL: api, timeout })
  contexts.push(ctx)
  return ctx
}
async function dispose() {
  await Promise.allSettled(contexts.map(ctx => ctx.dispose()))
  contexts = []
  prepared = []
}
async function adminLogin(admin) {
  const token = await csrf(admin)
  await expectStatus(await admin.post('/api/auth/login', {
    ...opts, headers: { 'X-CSRF-TOKEN': token },
    form: { username: 'admin', password }
  }), 204, '管理员登录')
}
async function verifyRoster() {
  const [detailRes, listRes] = await Promise.all([
    fixture.admin.get(fixture.path, opts), fixture.admin.get(fixture.path + '/registrations', opts)
  ])
  const { activity } = await (await expectStatus(detailRes, 200, '回读活动')).json()
  const list = await (await expectStatus(listRes, 200, '回读报名名单')).json()
  if (activity.id !== fixture.id || activity.name !== fixture.title) throw new Error('管理端回读的活动标识不匹配')
  if (!Array.isArray(list.items)) throw new Error('管理端未返回可核验的报名名单')
  const known = new Set(fixture.people.map(p => p.name))
  return {
    count: activity.registeredCount, capacity: activity.capacity,
    listCount: list.registeredCount, listCapacity: list.capacity, total: list.total,
    names: list.items.map(p => known.has(p.name) ? p.name : '非本轮人员（已隐藏）')
  }
}
async function cleanup() {
  if (!fixture) {
    await dispose()
    return
  }
  const { admin, id, title, path } = fixture
  const get = await admin.get(path, opts)
  if (get.status() !== 404) {
    const { activity } = await (await expectStatus(get, 200, '核对待清理活动')).json()
    if (activity.id !== id || activity.name !== title) throw new Error('活动 ID 或演示标记不匹配，已停止清理')
    const token = await csrf(admin)
    await expectStatus(await admin.delete(path, { ...opts, headers: { 'X-CSRF-TOKEN': token }, data: { version: activity.version } }), 204, '清理本轮测试活动')
    await expectStatus(await admin.get(path, opts), 404, '确认测试活动已清理')
  }
  fixture = null
  await dispose()
  state.cleanup = '本轮测试活动已清理'
}
function seedPeople() {
  const suffix = String(randomInt(0, 10000)).padStart(4, '0')
  return ['已报名同学', '同学甲', '同学乙'].map((name, i) => ({
    name, college: '演示样例', phone: '139000' + suffix + (i + 1)
  }))
}
const signup = ({ client, token, path, data }) => client.post(path, {
  ...opts, headers: { 'X-CSRF-TOKEN': token }, data
})


async function prepare() {
  await cleanup()
  state = clean()
  state.phase = 'preparing'
  const title = '校园摄影分享会 · 并发演示 ' + randomUUID().slice(0, 8)
  state.title = title
  const [admin, seed, alice, bob] = await Promise.all(Array.from({ length: 4 }, newContext))
  await adminLogin(admin)
  const token = await csrf(admin)
  const types = await (await expectStatus(await admin.get('/api/activities/types', opts), 200, '读取活动类型')).json()
  const typeId = (types.find(type => type.name === '讲座') ?? types[0])?.id
  if (!Number.isSafeInteger(typeId)) throw new Error('测试后端缺少活动类型数据')
  const day = new Date(Date.now() + 7 * 86400000).toISOString().slice(0, 10)
  const headers = { 'X-CSRF-TOKEN': token }
  const created = await expectStatus(await admin.post('/api/activities', { ...opts, headers, data: {
    name: title, typeId, description: '独立测试活动，仅用于演示最后一个报名名额。',
    location: '测试展厅', capacity: 2,
    startTime: day + 'T15:00:00', endTime: day + 'T17:00:00',
    registrationDeadline: day + 'T12:00:00'
  } }), 201, '创建活动')
  const { activity } = await created.json()
  if (!Number.isSafeInteger(activity?.id) || activity.name !== title) throw new Error('创建返回的活动标识不匹配')
  fixture = { admin, id: activity.id, title, path: '/api/activities/' + activity.id, people: seedPeople() }
  const pub = await expectStatus(await admin.post(fixture.path + '/publish', {
    ...opts, headers, data: { pageExpiresAt: day + 'T18:00:00', version: activity.version }
  }), 200, '发布活动')
  const code = (await pub.json()).activity?.publicCode
  if (!/^[0-9a-f]{32}$/.test(code ?? '')) throw new Error('测试活动未取得有效报名入口')
  const path = '/api/public/activities/' + code + '/registrations'
  await expectStatus(await signup({ client: seed, token: await csrf(seed), path, data: fixture.people[0] }), 201, '样例报名')
  const racers = [alice, bob]
  const tokens = await Promise.all(racers.map(csrf))
  const sessions = await Promise.all(racers.map(client => client.storageState()))
  const ids = sessions.map(s => s.cookies.find(cookie => /^(JSESSIONID|ACTIVITY_SESSION)$/.test(cookie.name))?.value)
  if (!ids.every(Boolean) || ids[0] === ids[1]) throw new Error('未能建立两个独立报名会话')
  prepared = racers.map((client, i) => ({ client, token: tokens[i], path, data: fixture.people[i + 1] }))
  const before = await verifyRoster()
  if (before.count !== 1 || before.listCount !== 1 || before.total !== 1 ||
      before.capacity !== 2 || before.listCapacity !== 2 || before.names.join() !== '已报名同学') {
    throw new Error('初始条件不成立：须确认已有 1 人、容量 2 人')
  }
  state.baseline = before
  state.phase = 'ready'
  state.racers = state.racers.map(person => ({ ...person, status: '独立会话已就绪' }))
}

async function race() {
  if (prepared.length !== 2 || state.phase !== 'ready') throw new Error('请先准备测试活动')
  state.phase = 'racing'
  state.racers = state.racers.map(person => ({ ...person, status: '已发送并发请求' }))
  // Same JavaScript turn: both POSTs are started before any response is awaited.
  const start = performance.now()
  const pending = prepared.map(item => {
    item.sent = performance.now() - start
    return signup(item)
  })
  await Promise.all(pending.map(async (p, i) => {
    const slot = state.racers[i]
    try {
      const res = await p
      slot.ms = Math.round(performance.now() - start - prepared[i].sent)
      slot.code = res.status()
      const body = await res.text()
      let note
      try { note = JSON.parse(body)?.message } catch {}
      slot.empty = body.length === 0
      slot.full = slot.code === 409 && note === '报名人数已满'
      slot.status = slot.code === 201 && slot.empty ? '报名成功' :
        slot.full ? '名额已满' : '结果异常'
      slot.reason = slot.empty ? '空响应体' : typeof note === 'string' ? safeMessage(note) : '有响应体，未返回标准业务说明'
    } catch (error) {
      slot.ms ??= Math.round(performance.now() - start - prepared[i].sent)
      slot.status = error?.name === 'TimeoutError' ? '请求超时' : '请求失败'
      slot.reason = readableError(error)
    }
  }))
  state.phase = 'verifying'
  state.roster = await verifyRoster()
  const winner = state.racers.find(x => x.code === 201 && x.empty)
  const loser = state.racers.find(x => x.full)
  const roster = state.roster
  const valid = roster.count === 2 && roster.capacity === 2 && roster.listCount === 2 &&
    roster.listCapacity === 2 && roster.total === 2 && roster.names.length === 2 &&
    roster.names.includes('已报名同学') && winner && roster.names.includes(winner.name) &&
    loser && !roster.names.includes(loser.name)
  state.phase = valid ? 'passed' : 'failed'
  if (!valid) state.error = '响应或名单不符合预期，演示未通过'
  await cleanup()
}
function run(command) {
  if (task || stopping) return false
  if (command === 'race' && state.phase !== 'ready') return false
  task = (async () => {
    try {
      await (command === 'race' ? race() : prepare())
    } catch (error) {
      state.phase = 'failed'
      state.error = readableError(error)
      try { await cleanup() } catch (cleanupError) {
        state.cleanup = '清理未完成：' + readableError(cleanupError)
        console.error(state.cleanup + '。测试活动：' + fixture?.title)
      }
    }
  })().finally(() => { task = null })
  return true
}
const server = createServer((req, res) => {
  res.setHeader('Cache-Control', 'no-store')
  res.setHeader('X-Content-Type-Options', 'nosniff')
  res.setHeader('Content-Security-Policy', "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'")
  res.setHeader('Referrer-Policy', 'no-referrer')
  if (req.headers.host !== '127.0.0.1:' + serverPort) {
    res.writeHead(403).end()
    return
  }
  const asset = req.method === 'GET' && Object.hasOwn(assets, req.url) ? assets[req.url] : null
  if (asset) {
    res.writeHead(200, { 'Content-Type': asset.type + '; charset=utf-8' }).end(asset.body)
  } else if (req.method === 'GET' && req.url === '/state') {
    res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' }).end(JSON.stringify(state))
  } else if (req.method === 'POST' && ['/prepare', '/race'].includes(req.url)) {
    if (req.headers.origin !== origin || req.headers['x-activity-demo'] !== '1') {
      res.writeHead(403).end()
      return
    }
    req.resume()
    res.writeHead(run(req.url === '/race' ? 'race' : 'prepare') ? 202 : 409).end()
  } else {
    res.writeHead(404).end()
  }
})
async function shutdown() {
  if (stopping) return
  stopping = true
  await task
  try { await cleanup() } catch (error) {
    console.error('关闭前未能清理测试活动：' + fixture?.title + ' · ' + readableError(error))
    process.exitCode = 1
  }
  await dispose()
  server.close()
}
process.once('SIGINT', shutdown)
process.once('SIGTERM', shutdown)
server.on('error', () => { console.error('演示端口无法监听，请换用空闲本机端口。'); process.exitCode = 1 })
server.listen(serverPort, '127.0.0.1', () => console.log('打开投屏页：' + origin + '/（仅隔离测试）'))


