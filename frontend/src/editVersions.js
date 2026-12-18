export const ACTIVITY_CONFLICT = 'ACTIVITY_VERSION_CONFLICT'
export const CHECKIN_CONFLICT = 'CHECKIN_VERSION_CONFLICT'

export const activityFields = [
  ['name', '活动名称'], ['typeId', '活动类型'], ['capacity', '人数上限'], ['description', '活动简介'],
  ['location', '活动地点'], ['startTime', '开始时间'], ['endTime', '结束时间'],
  ['registrationDeadline', '报名截止时间'], ['pageExpiresAt', '宣传页失效时间'], ['liveUrl', '直播链接']
]
export const checkinFields = [
  ['opensAt', '签到开始时间'], ['closesAt', '签到结束时间'], ['radiusMeters', '签到半径（米）'],
  ['refreshIntervalSeconds', '换码间隔（秒）'], [['latitude', 'longitude'], '签到地点（纬度、经度）']
]

const temporal = new Set(['startTime', 'endTime', 'registrationDeadline', 'pageExpiresAt', 'opensAt', 'closesAt'])
function normalize(key, value) {
  if (value == null) return ''
  // Only local datetime controls have equivalent minute and zero-second forms.
  // Text fields must preserve literal text even when it looks like a timestamp.
  return temporal.has(key) && typeof value === 'string'
    ? value.replace(/^(\d{4}-\d\d-\d\dT\d\d:\d\d):00(?:\.0+)?$/, '$1') : value
}
const keysOf = key => Array.isArray(key) ? key : [key]
const valueOf = (key, data) => keysOf(key).map(k => normalize(k, data[k]))
const changed = (key, a, b) => {
  const current = valueOf(key, b)
  return valueOf(key, a).some((value, i) => value !== current[i])
}

// 同一个字段双方都改过时，先展示两份值。只有用户主动确认才把自己的改动应用至最新表单。
export function reapply(fields, base, draft, latest) {
  const next = { ...latest }
  for (const [key] of fields) {
    if (changed(key, base, draft)) for (const k of keysOf(key)) next[k] = draft[k]
  }
  return next
}

export function compare(fields, base, draft, latest, format = (_key, value) => value) {
  const display = (key, data) => valueOf(key, data).map((v, i) => v === '' ? '—' : format(keysOf(key)[i], v)).join('，')
  return fields.map(([key, label]) => ({
    label, draft: display(key, draft), latest: display(key, latest),
    mine: changed(key, base, draft), theirs: changed(key, base, latest)
  }))
}
