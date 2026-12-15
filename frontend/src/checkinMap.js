// 所有活动表单、旧记录和浏览器定位统一为 WGS-84；仅地图视图及搜索结果使用 GCJ-02。
// 此模块仅由本机开发模式按需加载，手机签到不会调用地图服务。
let scriptReady

export function validPoint({ latitude, longitude }) {
  return Number.isFinite(latitude) && Math.abs(latitude) <= 90 &&
    Number.isFinite(longitude) && Math.abs(longitude) <= 180
}

function sdkCall(execute, timeout = 6000) {
  let timer
  return new Promise((resolve, reject) => {
    timer = setTimeout(reject, timeout)
    execute(resolve, reject)
  }).finally(() => clearTimeout(timer))
}

async function requestSDK() {
  const response = await fetch('/__checkin-map/config', { cache: 'no-store', signal: AbortSignal.timeout(4000) })
  if (response.status !== 200) throw new Error('地图不可用')
  const { webKey } = await response.json()
  if (!webKey) throw new Error('地图不可用')
  const script = document.createElement('script')
  const callback = 'readyCheckinMap'
  // 安全密钥只由本机服务端追加，客户端仅收到 JS Web Key。
  window._AMapSecurityConfig = { serviceHost: location.origin + '/_AMapService' }
  return sdkCall((resolve, reject) => {
    window[callback] = () => window.AMap?.Map && window.AMap?.PlaceSearch ? resolve(window.AMap) : reject()
    script.onerror = reject
    script.async = true
    script.src = 'https://webapi.amap.com/maps?' + new URLSearchParams({
      v: '2.0', key: webKey, callback, plugin: 'AMap.PlaceSearch'
    })
    document.head.appendChild(script)
  }, 10000).finally(() => {
    script.remove()
    delete window[callback]
  })
}

export function loadMap() {
  if (scriptReady) return scriptReady
  scriptReady = requestSDK().catch(() => {
    scriptReady = undefined
    throw new Error('地图不可用')
  })
  return scriptReady
}

function readPoint(position) {
  const point = { longitude: position?.getLng?.(), latitude: position?.getLat?.() }
  if (!validPoint(point)) throw new Error('无效坐标')
  return point
}

export function toMap(sdk, point) {
  if (!validPoint(point)) throw new Error('无效坐标')
  return sdkCall((resolve, reject) => {
    sdk.convertFrom([point.longitude, point.latitude], 'gps', (status, result) => {
      const value = result?.locations?.[0]
      if (status !== 'complete' || !value) return reject()
      try { readPoint(value); resolve(value) } catch { reject() }
    })
  }, 3000)
}

// 高德仅提供 GPS → 高德正向转换。用同一个服务逐次修正候选 GPS 点；
// 仅当实际写入的六位小数坐标正向回验每轴误差不超过 0.000002° 才采用。
export async function toBrowser(sdk, position, cancelled = () => false) {
  const target = readPoint(position)
  let guess = { ...target }
  for (let i = 0; i < 4; i++) {
    if (cancelled()) throw new Error('选点已取消')
    const candidate = { longitude: +guess.longitude.toFixed(6), latitude: +guess.latitude.toFixed(6) }
    const projected = readPoint(await toMap(sdk, candidate))
    const dx = target.longitude - projected.longitude
    const dy = target.latitude - projected.latitude
    if (Math.max(Math.abs(dx), Math.abs(dy)) <= .000002) return candidate
    guess = { longitude: candidate.longitude + dx, latitude: candidate.latitude + dy }
  }
  throw new Error('无法确认现场位置')
}

export function searchPlaces(sdk, text) {
  return sdkCall((resolve, reject) => {
    const search = new sdk.PlaceSearch({ city: '全国', pageSize: 5, pageIndex: 1, extensions: 'base' })
    search.search(text, (status, result) => {
      if (status === 'no_data') return resolve([])
      const pois = result?.poiList?.pois
      if (status !== 'complete' || !Array.isArray(pois)) return reject()
      resolve(pois.filter(p => p?.location && typeof p.name === 'string').slice(0, 5).map(p => ({
        name: p.name, location: p.location,
        address: [p.cityname, p.adname, p.address].filter(x => typeof x === 'string').join(' ')
      })))
    })
  })
}
