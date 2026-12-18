const byId = id => document.getElementById(id)
const prepare = byId('prepare')
const race = byId('race')
let current
let requesting = false
let transportError = ''
const words = {
  idle: '等待演示', preparing: '正在准备真实测试活动', ready: '等待同时提交',
  racing: '并发提交中', verifying: '正在核对人数和名单', passed: '验收通过', failed: '验收未通过'
}
function render(state) {
  current = state
  byId('event').textContent = state.title || '准备后将创建一场测试活动，不写入线上数据。'
  byId('before').textContent = state.baseline ? state.baseline.count + ' / ' + state.baseline.capacity : '— / 2'
  byId('remaining').textContent = state.baseline ? state.baseline.capacity - state.baseline.count : '—'
  for (const [i, person] of state.racers.entries()) {
    const panel = byId('racer' + i)
    panel.dataset.result = person.status === '报名成功' ? 'accepted' : person.status === '名额已满' ? 'full' : ''
    panel.querySelector('.status').textContent = person.status
    panel.querySelector('.detail').textContent = [
      person.code ? 'HTTP ' + person.code : '',
      Number.isInteger(person.ms) ? person.ms + ' 毫秒' : ''
    ].filter(Boolean).join(' · ') || (state.phase === 'idle' ? '等待独立会话' : '—')
    panel.querySelector('.reason').textContent = person.reason || ''
  }
  const roster = state.roster
  byId('roster').textContent = roster
    ? '最终 ' + roster.count + ' / ' + roster.capacity + ' · 名单 ' + roster.total + ' 人：' + (roster.names.join('、') || '无')
    : '待并发完成后核对人数与名单。不是直接查询数据库。'
  const verdict = byId('verdict')
  if (verdict.textContent !== words[state.phase]) verdict.textContent = words[state.phase]
  verdict.dataset.phase = state.phase
  const error = transportError || state.error
  byId('problem').hidden = !error
  byId('problem').textContent = error
  byId('cleanup').hidden = !state.cleanup
  byId('cleanup').textContent = state.cleanup
  prepare.disabled = requesting || ['preparing', 'racing', 'verifying'].includes(state.phase)
  prepare.textContent = ['idle', 'preparing'].includes(state.phase) ? '准备演示' : '重新准备'
  race.disabled = requesting || state.phase !== 'ready'
}
async function refresh() {
  try {
    const res = await fetch('/state', { cache: 'no-store' })
    if (!res.ok) throw new Error('无法读取演示状态')
    const state = await res.json()
    transportError = ''
    render(state)
  } catch {
    transportError = '无法读取投屏状态，请检查独立演示服务是否仍在运行。'
    if (current) render(current)
    prepare.disabled = race.disabled = true
  }
}
async function command(action) {
  if (requesting || !current) return
  requesting = true
  render(current)
  try {
    const res = await fetch('/' + action, { method: 'POST', headers: { 'X-Activity-Demo': '1' } })
    if (!res.ok && res.status !== 409) throw new Error('提交演示指令失败')
    await refresh()
  } catch {
    transportError = '提交演示指令失败，请检查本机演示服务。'
    render(current)
  } finally {
    requesting = false
    render(current)
  }
}
prepare.disabled = true
prepare.addEventListener('click', () => command('prepare'))
race.addEventListener('click', () => command('race'))
async function poll() {
  await refresh()
  setTimeout(poll, 180)
}
await poll() 
