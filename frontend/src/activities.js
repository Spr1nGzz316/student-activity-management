import { UserMessage, csrfToken } from './auth.js'

export const states = { UNPUBLISHED: '未发布', OPEN: '报名中', CLOSED: '已截止', ENDED: '已结束' }
export const dateTime = value => value ? value.slice(0, 16).replace('T', ' ') : '—'
export const period = a => dateTime(a.startTime) + ' – ' +
  (a.startTime.slice(0, 10) === a.endTime.slice(0, 10) ? a.endTime.slice(11, 16) : dateTime(a.endTime))
export const posterUrl = a => location.origin + '/events/' + a.publicCode
export const signupUrl = a => posterUrl(a) + '/register'
export const publicApi = code => '/api/public/activities/' + encodeURIComponent(code)
export function registrationClosedReason(activity) {
  if (activity.status === 'ENDED') return '活动已结束'
  if (activity.status === 'CLOSED') return '报名已截止'
  if (activity.registeredCount >= activity.capacity) return '报名人数已满'
  return ''
}
export const describe = e => e instanceof UserMessage ? e.message : '网络连接异常，请稍后重试'

async function request(url, method = 'GET', data, options) {
  const headers = {}
  if (method !== 'GET') headers['X-CSRF-TOKEN'] = await csrfToken(options?.signal)
  let body = data
  if (data && !(data instanceof FormData)) {
    headers['Content-Type'] = 'application/json'
    body = JSON.stringify(data)
  }
  const response = await fetch(url, { method, headers, body, ...options })
  // 已被替代的读取也不应触发登录过期之类的副作用。
  options?.signal?.throwIfAborted()
  if (response.status === 401) {
    window.dispatchEvent(new Event('session-expired'))
    const err = new UserMessage('登录已过期，请重新登录')
    err.status = 401
    throw err
  }
  if (response.status === 403) throw new UserMessage('页面已过期，请重试')
  if (response.status === 413) throw new UserMessage('附件过大，请选择 5 MB 以内的文件')
  if (response.status === 429) throw new UserMessage('操作过于频繁，请稍后重试')
  if (!response.ok) {
    const reason = await response.json().catch(() => null)
    const known = [400, 404, 409, 410].includes(response.status) && typeof reason?.message === 'string'
    const err = new UserMessage(known ? reason.message : '暂时无法完成操作，请稍后重试')
    err.status = response.status
    err.code = known && typeof reason.code === 'string' ? reason.code : undefined
    throw err
  }
  if (response.status === 204 || response.headers.get('content-length') === '0') return
  if (response.ok && !response.headers.get('content-type')?.includes('application/json')) return
  return response.json()
}

const adminApi = '/api/activities'
export const loadTypes = () => request(adminApi + '/types')
export function listActivities(filters, page) {
  const params = new URLSearchParams({ page })
  for (const [key, value] of Object.entries(filters)) {
    if (value !== '' && value != null) params.set(key, value)
  }
  return request(adminApi + '?' + params)
}
export function getRegistrations(id, keyword, page, checkedIn = null, signal) {
  const url = adminApi + '/' + id + '/registrations'
  const params = new URLSearchParams({ page })
  if (checkedIn != null) params.set('checkedIn', checkedIn)
  const options = { signal, cache: 'no-store' }
  return keyword ? request(url + '/search', 'POST', { keyword, page, checkedIn }, options) : request(url + '?' + params, 'GET', undefined, options)
}

export const getActivity = (id, signal) => request(adminApi + '/' + id, 'GET', undefined, { signal, cache: 'no-store' })
export const removeActivity = (id, version) => request(adminApi + '/' + id, 'DELETE', { version })
export const publishActivity = (id, pageExpiresAt, version) =>
  request(adminApi + '/' + id + '/publish', 'POST', { pageExpiresAt, version })
export function saveActivity(id, form, files) {
  let data = form
  if (files.length) {
    data = new FormData()
    data.append('activity', new Blob([JSON.stringify(form)], { type: 'application/json' }))
    files.forEach(file => data.append('attachments', file))
  }
  return request(id ? adminApi + '/' + id : adminApi, id ? 'PUT' : 'POST', data)
}
export const getPublicActivity = code => request(publicApi(code))
export const register = (code, form) => request(publicApi(code) + '/registrations', 'POST', form)

const checkinApi = id => adminApi + '/' + id + '/checkin'
const attendanceApi = (id, registrationId) => checkinApi(id) + '/registrations/' + registrationId
// 从获取 CSRF 起限定一次请求时间。写请求超时只回读，不重放。
async function attendanceRequest(url, method, data) {
  const controller = new AbortController()
  const timeout = setTimeout(() => controller.abort(), 12000)
  try { return await request(url, method, data, { signal: controller.signal, cache: 'no-store' }) }
  finally { clearTimeout(timeout) }
}
export const correctAttendance = (id, registrationId, action, expectedVersion) =>
  attendanceRequest(attendanceApi(id, registrationId) + '/operation', 'POST', { action, expectedVersion })
export const readAttendance = (id, registrationId) =>
  attendanceRequest(attendanceApi(id, registrationId), 'GET')
export const getCheckin = (id, signal) => request(checkinApi(id), 'GET', undefined, { signal, cache: 'no-store' })
export const enableCheckin = (id, settings) => request(checkinApi(id), 'PUT', settings)
export const stopCheckin = (id, versions) => request(checkinApi(id) + '/stop', 'POST', versions)
export const scanCheckin = (event, code) => request(publicApi(event) + '/checkin/scan', 'POST', { code })
export const submitCheckin = (event, form) => request(publicApi(event) + '/checkin', 'POST', form)
