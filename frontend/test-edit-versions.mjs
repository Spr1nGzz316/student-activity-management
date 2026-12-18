import assert from 'node:assert/strict'
import { activityFields, checkinFields, compare, reapply } from './src/editVersions.js'

const withZeroSeconds = '2026-12-20T09:00:00'
const withoutSeconds = '2026-12-20T09:00'
const base = { name: withZeroSeconds, location: withZeroSeconds, description: withZeroSeconds,
  capacity: 100, startTime: withZeroSeconds, endTime: '2026-12-20T11:00:00' }
const draft = { ...base, name: withoutSeconds, location: withoutSeconds, description: withoutSeconds,
  startTime: withoutSeconds, endTime: '2026-12-20T11:00:00.000' }
const latest = { ...base, capacity: 200, endTime: '2026-12-20T12:00:00' }
const rows = Object.fromEntries(compare(activityFields, base, draft, latest).map(r => [r.label, r]))
for (const label of ['活动名称', '活动地点', '活动简介']) {
  assert.equal(rows[label].mine, true, label + '是普通文本，不得去秒')
  assert.equal(rows[label].theirs, false)
  assert.equal(rows[label].draft, withoutSeconds)
  assert.equal(rows[label].latest, withZeroSeconds)
}
assert.equal(rows['开始时间'].mine, false)
assert.equal(rows['结束时间'].mine, false)
assert.equal(rows['结束时间'].theirs, true)
assert.equal(rows['人数上限'].theirs, true)
assert.deepEqual(reapply(activityFields, base, draft, latest), { ...latest, name: withoutSeconds,
  location: withoutSeconds, description: withoutSeconds })
const coordinates = { latitude: 34, longitude: 108, opensAt: withZeroSeconds }
assert.deepEqual(reapply(checkinFields, coordinates, { ...coordinates, opensAt: withoutSeconds, latitude: 34.1 },
  { ...coordinates, opensAt: '2026-12-20T10:00:00', longitude: 109 }),
  { ...coordinates, latitude: 34.1, opensAt: '2026-12-20T10:00:00' }, '坐标必须一起重放，真正的时间仍按语义比较')
console.log('PASS 文本时间戳不丢秒；控件语义归一，地点经纬度成对重放。')
