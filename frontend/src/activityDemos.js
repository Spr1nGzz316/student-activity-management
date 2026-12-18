import { UserMessage } from './auth.js'

const prefix = '/api/activity-demos'
export const scenarioNames = { seat: '模拟并发报名', edit: '模拟多人编辑' }
export const isScenario = value => value === 'seat' || value === 'edit'
export const availableScenarios = Object.keys(scenarioNames)
export const isActivityId = value => Number.isSafeInteger(value) && value > 0
const problemStatus = {
  400: '请求与本轮不匹配，请重新打开本行演示。',
  403: '没有操作权限，或页面校验已过期。',
  404: '本行演示已删除、已失效或你没有查看权限。',
  409: '活动或轮次状态已变化。请同步进度，核对当前条件后再操作。',
  429: '操作过于频繁，请稍后再试。',
  503: '演示服务暂不可用，请稍后重试。'
}

export function demoHash(id, scenario) {
  return '#activity-demo=' + id + '&scenario=' + scenario
}
export function parseDemoHash(hash) {
  const [, raw, scenario] = hash.match(/^#activity-demo=([1-9][0-9]{0,15})&scenario=(seat|edit)$/) || []
  const id = Number(raw)
  return isActivityId(id) && isScenario(scenario) ? { id, scenario } : null
}
export function isDemoHash(hash) {
  return /^#(?:activity-demo|concurrency-demo)(?:\b|$)/.test(hash)
}
export const demoUrl = id => prefix + '/' + id

async function readJson(path, signal, options = {}) {
  const response = await fetch(path, { signal, cache: 'no-store', redirect: 'error', ...options })
  signal?.throwIfAborted()
  if (response.status === 401) window.dispatchEvent(new Event('session-expired'))
  if (!response.ok) {
    const e = new UserMessage(response.status === 401 ? '登录已过期，请重新登录。' :
      problemStatus[response.status] || '暂时无法确认演示结果。')
    e.status = response.status
    // 不把 HTTP 错误页、未经验证的上游消息或凭据显示到演示界面。
    throw e
  }
  return response.json()
}
async function post(path, body, signal) {
  const { token } = await readJson('/api/auth/csrf', signal)
  if (typeof token !== 'string' || !token) throw new UserMessage('未取得页面校验令牌。')
  return readJson(path, signal, {
    method: 'POST', headers: { 'X-CSRF-TOKEN': token, 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  })
}
export function checkSnapshot(value, id, scenario, originalRound) {
  if (!value || !isActivityId(value.activityId) || (id != null && value.activityId !== id) ||
      value.scenario !== scenario || !Array.isArray(value.events) ||
      !(scenario === 'seat' ? Array.isArray(value.racers) : Array.isArray(value.results)) ||
      typeof value.roundId !== 'string' || !value.roundId ||
      (originalRound != null && value.roundId !== originalRound)) {
    throw new UserMessage('未能确认活动与轮次一致，已停止。')
  }
  return value
}
export async function createDemo(scenario, signal) {
  if (!isScenario(scenario)) throw new UserMessage('请选择一个演示场景。')
  return checkSnapshot(await post(prefix, { scenario }, signal), null, scenario)
}
export async function getDemo(id, scenario, signal) {
  if (!isActivityId(id) || !isScenario(scenario)) throw new UserMessage('演示链接无效。')
  return checkSnapshot(await readJson(demoUrl(id), signal), id, scenario)
}
export async function runDemo(current, action, signal) {
  const { activityId: id, scenario, roundId } = current
  const next = action === 'state' ? await getDemo(id, scenario, signal)
    : await post(demoUrl(id) + '/' + action, { roundId }, signal)
  return checkSnapshot(next, id, scenario, roundId)
}
