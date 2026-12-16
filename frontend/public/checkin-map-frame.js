(() => {
  'use strict'
  if (window.top === window || window.parent !== window.top) return
  const origin = location.origin
  const local = location.protocol === 'http:' && ['127.0.0.1', 'localhost', '[::1]'].includes(location.hostname)
  if (location.protocol !== 'https:' && !local) return
  if (location.pathname !== '/checkin-map-frame.html') return
  const canvas = document.getElementById('map')
  const prefix = '/_AMapService/'
  const paths = new Map([
    [prefix + 'v3/place/text', 'search'],
    [prefix + 'v5/place/text', 'search'],
    [prefix + 'v3/assistant/coordinate/convert', 'project']
  ])
  const commonFields = ['output', 'platform', 's', 'logversion', 'sdkversion', 'plugin', 'appname', 'csid', 'lang', 'ts', '_']
  const fields = {
    search: new Set([...commonFields, 'keywords', 'city', 'citylimit', 'children', 'offset', 'page', 'extensions',
      'types', 'region', 'page_num', 'page_size', 'show_fields']),
    project: new Set([...commonFields, 'locations', 'coordsys'])
  }
  const proxyPending = new Map(), services = new Map(), calls = new Map()
  const codes = new Set(['failed', 'blocked', 'limit', 'timeout'])
  const unsafeCallbacks = new Set(Object.getOwnPropertyNames(window))
  let send, sdk, boot, view, proxyId = 0, scriptBlocks = 0

  function err(code) { return Object.assign(new Error('地图暂不可用'), { code }) }
  function codeOf(error) {
    if (['EvalError', 'SecurityError'].includes(error?.name)) return 'blocked'
    return codes.has(error?.code) ? error.code : 'failed'
  }
  function record(value) { return value !== null && typeof value === 'object' && !Array.isArray(value) }
  function coordinates(latitude, longitude) {
    if (!Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
      throw err('failed')
    }
    return { latitude, longitude }
  }
  function position(value) {
    if (Array.isArray(value)) return coordinates(value[1], value[0])
    return coordinates(value?.getLat?.() ?? value?.lat, value?.getLng?.() ?? value?.lng)
  }
  function authorizeURL(raw) {
    if (raw == null) return null
    let url
    try { url = new URL(raw, location.href) } catch { return null }
    if (url.origin !== origin || !(url.pathname === prefix.slice(0, -1) || url.pathname.startsWith(prefix))) return null
    const action = paths.get(url.pathname)
    if (!action || url.username || url.password || url.search.length > 4096) return { denied: true }
    const params = new URLSearchParams()
    for (const [name, value] of url.searchParams) {
      // 不转发 SDK 里的凭据、回调函数、任意自定义字段或响应格式。
      if (!fields[action].has(name) || name === 'output') continue
      // The deployed AMap SDK adds the same optional source field in two URL builders.
      // Canonicalize it before the server's strict no-duplicate input validation.
      if (params.has(name) && name === 's') continue
      if (params.has(name) || value.length > 240) return { denied: true }
      params.set(name, value)
    }
    const required = action === 'search' ? 'keywords' : 'locations'
    if (!params.get(required)?.trim()) return { denied: true }
    return { action, path: url.pathname, query: params.toString(), callback: url.searchParams.get('callback') }
  }
  function relay(request) {
    if (request.denied) return Promise.reject(err('blocked'))
    const operation = services.get(request.action)
    if (!operation) return Promise.reject(err('blocked'))
    const query = new URLSearchParams(request.query)
    if (request.action === 'search' && query.get('keywords') !== operation.input) return Promise.reject(err('blocked'))
    if (request.action === 'project') {
      const values = query.get('locations')?.split(',')
      if (values?.length !== 2 || values.some(value => value.trim() === '' || !Number.isFinite(Number(value))) ||
          Math.abs(Number(values[0]) - operation.input.longitude) > .000001 ||
          Math.abs(Number(values[1]) - operation.input.latitude) > .000001) return Promise.reject(err('blocked'))
    }
    if (operation.request) {
      // SDK 可能改用另一种网络方式重试。只允许同一个请求复用已经发送的承诺。
      return operation.request.path === request.path && operation.request.query === request.query
        ? operation.request.promise : Promise.reject(err('blocked'))
    }
    const id = ++proxyId
    const promise = new Promise((resolve, reject) => {
      const timer = setTimeout(() => settle(err('timeout')), 6500)
      const settle = (problem, result) => {
        if (!proxyPending.delete(id)) return
        clearTimeout(timer)
        if (problem) { operation.fail(problem); reject(problem) }
        else resolve(result)
      }
      proxyPending.set(id, reply => {
        if (reply.status !== 200) {
          const kind = reply.status === 429 ? 'limit' : [401, 403, 404].includes(reply.status) ? 'blocked' : 'failed'
          return settle(err(kind))
        }
        if (typeof reply.body !== 'string' || reply.body.length > 262144) return settle(err('failed'))
        try {
          const json = JSON.parse(reply.body)
          if (!record(json)) return settle(err('failed'))
          settle(null, { body: reply.body, json })
        } catch { settle(err('failed')) }
      })
      operation.cancelRelay = () => settle(err('failed'))
      send({ event: 'proxy', id, path: request.path, query: request.query })
    })
    operation.request = { path: request.path, query: request.query, promise }
    return promise
  }
  function approvedCallback(name) {
    if (!/^[$A-Za-z_][$A-Za-z0-9_]{0,99}$/.test(name ?? '') || unsafeCallbacks.has(name) ||
        ['__proto__', 'constructor', 'prototype'].includes(name)) return null
    const callback = Object.getOwnPropertyDescriptor(window, name)?.value
    return typeof callback === 'function' ? callback : null
  }

  // 只搬运指定路径的 JSONP 数据，不插入代理脚本，不执行服务端返回的文本。
  const nativeSrc = Object.getOwnPropertyDescriptor(HTMLScriptElement.prototype, 'src')
  const nativeSetAttribute = Element.prototype.setAttribute
  const nativeGetAttribute = Element.prototype.getAttribute
  const nativeRemoveAttribute = Element.prototype.removeAttribute
  const scriptWork = new WeakMap()
  function runScript(node) {
    const current = scriptWork.get(node)
    if (!current || current.started || !node.isConnected) return
    current.started = true
    const callback = approvedCallback(current.request.callback)
    if (!callback) {
      queueMicrotask(() => node.dispatchEvent(new Event('error')))
      return
    }
    relay(current.request).then(({ json }) => {
      if (scriptWork.get(node) !== current || !node.isConnected ||
          approvedCallback(current.request.callback) !== callback) return
      callback.call(window, json)
      node.dispatchEvent(new Event('load'))
    }).catch(() => {
      if (scriptWork.get(node) === current) node.dispatchEvent(new Event('error'))
    })
  }
  function rewriteScript(node, raw) {
    const request = authorizeURL(raw)
    if (!request) { scriptWork.delete(node); return false }
    nativeRemoveAttribute.call(node, 'src')
    scriptWork.set(node, { request, raw: String(raw), started: false })
    runScript(node)
    return true
  }
  Object.defineProperty(HTMLScriptElement.prototype, 'src', {
    ...nativeSrc,
    get() {
      const assigned = scriptWork.get(this)
      return assigned ? new URL(assigned.raw, location.href).href : nativeSrc.get.call(this)
    },
    set(value) { if (!rewriteScript(this, value)) nativeSrc.set.call(this, value) }
  })
  Element.prototype.setAttribute = function (name, value) {
    if (this instanceof HTMLScriptElement && String(name).toLowerCase() === 'src' && rewriteScript(this, value)) return
    return nativeSetAttribute.call(this, name, value)
  }
  function prepare(node, scripts) {
    if (node instanceof HTMLScriptElement) scripts.push(node)
    else if (node?.nodeType === 11 || (node?.nodeType === 1 && node.hasChildNodes())) {
      scripts.push(...node.querySelectorAll('script'))
    }
    for (const script of scripts) {
      if (!scriptWork.has(script)) {
        const src = nativeGetAttribute.call(script, 'src')
        if (src != null) rewriteScript(script, src)
      }
    }
  }
  for (const method of ['appendChild', 'insertBefore', 'replaceChild']) {
    const native = Node.prototype[method]
    Node.prototype[method] = function (node, ...rest) {
      const scripts = []
      prepare(node, scripts)
      const result = native.call(this, node, ...rest)
      scripts.forEach(runScript)
      return result
    }
  }
  for (const method of ['append', 'prepend', 'replaceChildren']) {
    const native = Element.prototype[method]
    Element.prototype[method] = function (...nodes) {
      const scripts = []
      for (const node of nodes) prepare(node, scripts)
      native.apply(this, nodes)
      scripts.forEach(runScript)
    }
  }

  const nativeFetch = window.fetch.bind(window)
  window.fetch = (input, options) => {
    const request = authorizeURL(input instanceof Request ? input.url : input)
    if (!request) return nativeFetch(input, options)
    const method = options?.method || (input instanceof Request ? input.method : 'GET')
    if (String(method).toUpperCase() !== 'GET' || options?.body != null) return Promise.reject(err('blocked'))
    const signal = options?.signal || (input instanceof Request ? input.signal : null)
    if (signal?.aborted) return Promise.reject(err('failed'))
    return relay(request).then(({ body }) => {
      if (signal?.aborted) throw err('failed')
      return new Response(body, { headers: { 'Content-Type': 'application/json' } })
    })
  }

  const NativeXHR = window.XMLHttpRequest
  const xhrState = new WeakMap()
  window.XMLHttpRequest = class MapXHR extends NativeXHR {
    open(method, url, asynchronous = true, ...rest) {
      const request = authorizeURL(url)
      if (!request) { xhrState.delete(this); return super.open(method, url, asynchronous, ...rest) }
      const permitted = asynchronous !== false && String(method).toUpperCase() === 'GET' && !rest.some(Boolean)
      xhrState.set(this, { request, permitted, state: 1, type: '', body: '', status: 0 })
      this.dispatchEvent(new Event('readystatechange'))
    }
    send(body) {
      const current = xhrState.get(this)
      if (!current) return super.send(body)
      if (!current.permitted || current.sent || body != null) throw err('blocked')
      current.sent = true
      const end = (name, status = 0, response) => {
        if (xhrState.get(this) !== current || current.state === 4) return
        Object.assign(current, { state: 4, status, body: response?.body || '', json: response?.json || null })
        this.dispatchEvent(new Event('readystatechange'))
        this.dispatchEvent(new Event(name))
        this.dispatchEvent(new Event('loadend'))
      }
      relay(current.request).then(response => end('load', 200, response), problem => {
        if (problem?.code === 'limit') end('load', 429)
        else end(problem?.code === 'timeout' ? 'timeout' : 'error')
      })
    }
    abort() {
      const current = xhrState.get(this)
      if (!current) return super.abort()
      current.state = 4
      xhrState.delete(this)
      this.dispatchEvent(new Event('abort'))
      this.dispatchEvent(new Event('loadend'))
    }
    setRequestHeader(...args) { if (!xhrState.has(this)) return super.setRequestHeader(...args) }
    overrideMimeType(...args) { if (!xhrState.has(this)) return super.overrideMimeType(...args) }
    get readyState() { return xhrState.get(this)?.state ?? super.readyState }
    get status() { return xhrState.get(this)?.status ?? super.status }
    get responseText() { return xhrState.get(this)?.body ?? super.responseText }
    get response() {
      const current = xhrState.get(this)
      return current ? (current.type === 'json' ? current.json ?? null : current.body) : super.response
    }
    get responseType() { return xhrState.get(this)?.type ?? super.responseType }
    set responseType(value) {
      const current = xhrState.get(this)
      if (current) current.type = value
      else super.responseType = value
    }
    getResponseHeader(name) {
      if (!xhrState.has(this)) return super.getResponseHeader(name)
      return this.status === 200 && String(name).toLowerCase() === 'content-type' ? 'application/json' : null
    }
    getAllResponseHeaders() {
      if (!xhrState.has(this)) return super.getAllResponseHeaders()
      return this.status === 200 ? 'content-type: application/json\r\n' : ''
    }
  }

  document.addEventListener('securitypolicyviolation', event => {
    if (event.disposition === 'report') return
    if (event.blockedURI === 'eval' || event.blockedURI === 'wasm-eval' ||
        event.effectiveDirective?.startsWith('script-src')) scriptBlocks++
  })

  function bounded(invoke, millis, timeoutKind = 'timeout') {
    let timer
    const before = scriptBlocks
    return new Promise((resolve, reject) => {
      timer = setTimeout(() => reject(err(scriptBlocks !== before ? 'blocked' : timeoutKind)), millis)
      invoke(resolve, reject, before)
    }).finally(() => clearTimeout(timer))
  }
  function loadSDK({ webKey }) {
    if (typeof webKey !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(webKey)) throw err('blocked')
    if (boot) return boot
    const script = document.createElement('script')
    const callback = 'checkinMapFrameSdkReady'
    // JS API 2.0 官方栅格模式；隔离页使用现有许可的图片瓦片，不依赖矢量地图线程。
    window.forbidenWebGL = true
    // 安全密钥始终留在服务端，浏览器请求只可经父页面转交指定路径。
    window._AMapSecurityConfig = { serviceHost: origin + '/_AMapService' }
    boot = bounded((resolve, reject, before) => {
      window[callback] = () => {
        const candidate = window.AMap
        if (typeof candidate?.PlaceSearch !== 'function' || typeof candidate?.convertFrom !== 'function') {
          return reject(err(scriptBlocks !== before ? 'blocked' : 'failed'))
        }
        sdk = candidate
        resolve(true)
      }
      script.onerror = () => reject(err(scriptBlocks !== before ? 'blocked' : 'failed'))
      script.async = true
      script.src = 'https://webapi.amap.com/maps?' + new URLSearchParams({
        v: '2.0', key: webKey, callback, plugin: 'AMap.PlaceSearch'
      })
      document.head.appendChild(script)
    }, 10000).finally(() => {
      script.remove()
      // 已取消的第三方脚本仍可能迟到。既不公开状态，也不能恢复已失败的能力。
      window[callback] = () => {}
    })
    return boot
  }
  function service(action, input, invoke, timeout, call) {
    if (!sdk) throw err('failed')
    if (services.has(action)) throw err('failed')
    const attempt = { input }
    return bounded((resolve, reject) => {
      attempt.fail = reject
      services.set(action, attempt)
      call.cancel = () => {
        // 同一频道按顺序处理消息；立即释放本次调用，允许下一条搜索进入。
        // 旧 SDK 回调和旧代理回复不会影响更新的调用。
        if (services.get(action) !== attempt) return
        services.delete(action)
        attempt.cancelRelay?.()
        reject(err('failed'))
      }
      invoke(resolve, reject)
    }, timeout).finally(() => {
      if (services.get(action) === attempt) services.delete(action)
      attempt.cancelRelay?.()
    })
  }
  function cleanText(value, max = 180) {
    return typeof value === 'string' ? value.replace(/[\x00-\x1f\x7f]/g, '').slice(0, max) : ''
  }
  function search({ text }, call) {
    if (typeof text !== 'string' || !text.trim() || text.trim().length > 80 || /[\x00-\x1f\x7f]/.test(text)) throw err('failed')
    return service('search', text.trim(), (resolve, reject) => {
      const finder = new sdk.PlaceSearch({ city: '全国', pageSize: 5, pageIndex: 1, extensions: 'base' })
      finder.search(text.trim(), (status, result) => {
        if (status === 'no_data') return resolve([])
        if (status !== 'complete' || !Array.isArray(result?.poiList?.pois)) return reject(err('failed'))
        const places = []
        for (const poi of result.poiList.pois) {
          if (places.length === 5) break
          const name = cleanText(poi?.name)
          if (!name) continue
          try {
            places.push({ name, address: [poi.cityname, poi.adname, poi.address].map(x => cleanText(x)).filter(Boolean).join(' '),
              location: position(poi.location) })
          } catch { /* 忽略没有有效坐标的候选。 */ }
        }
        resolve(places)
      })
    }, 7000, call)
  }
  function project({ point }, call) {
    const { latitude, longitude } = coordinates(point?.latitude, point?.longitude)
    return service('project', { latitude, longitude }, (resolve, reject) => {
      sdk.convertFrom([longitude, latitude], 'gps', (status, result) => {
        if (status !== 'complete') return reject(err('failed'))
        try { resolve(position(result?.locations?.[0])) } catch { reject(err('failed')) }
      })
    }, 7000, call)
  }
  function close() {
    const current = view
    view = null
    current?.fail?.(err('failed'))
    try { current?.map?.destroy() } catch { /* 必须仍能关闭和重新打开。 */ }
    canvas.replaceChildren()
    return true
  }
  function open(_args, call) {
    if (!sdk) throw err('failed')
    if (view) return view.result
    if (typeof sdk.Map !== 'function') throw err('blocked')
    const current = view = { map: null, layers: [], ready: false, result: null, fail: null }
    call.cancel = () => { if (view === current) close() }
    current.result = bounded((resolve, reject) => {
      current.fail = reject
      const map = current.map = new sdk.Map(canvas, { zoom: 4, center: [104, 35], viewMode: '2D', resizeEnable: true })
      map.on('click', event => {
        if (view !== current || !current.ready) return
        try { send({ event: 'point', value: position(event?.lnglat) }) } catch { /* 忽略无效点。 */ }
      })
      map.on('complete', () => {
        if (view !== current || current.ready) return
        current.ready = true
        current.fail = null
        resolve(true)
      })
    }, 10000).catch(error => {
      if (view === current) close()
      throw error
    })
    return current.result
  }
  function reset() {
    if (view?.ready && view.layers.length) {
      view.map.remove(view.layers)
      view.layers = []
    }
    return true
  }
  function draw({ point, radius }) {
    const current = view
    if (!current?.ready) throw err('failed')
    const { latitude, longitude } = coordinates(point?.latitude, point?.longitude)
    if (!Number.isInteger(radius) || radius < 0 || radius > 2147483647) throw err('failed')
    const { map, layers } = current
    const center = [longitude, latitude]
    const marker = new sdk.Marker({ position: center, bubble: true })
    const circle = new sdk.Circle({ center, radius: radius || 1, strokeColor: '#2455d5', fillColor: '#4276ff',
      fillOpacity: .15, strokeWeight: 2, bubble: true })
    const previousView = [map.getZoom(), map.getCenter()]
    const next = [circle, marker]
    let removing = false
    try {
      map.add(next)
      if (radius) map.setFitView([circle], true, [24, 24, 24, 24], 18)
      else circle.hide()
      // 适配可沿用上一帧边界，仍需对新选点居中。
      map.setCenter(center, true)
      if (layers.length) {
        removing = true
        map.remove(layers)
      }
    } catch (error) {
      try { map.remove(next) } catch { /* 尽量回滚可见层。 */ }
      if (removing) {
        try { map.add(layers) } catch { /* 刷新地图后可根据原草稿重画。 */ }
      }
      try { map.setZoomAndCenter(...previousView, true) } catch { /* 不影响父页表单。 */ }
      throw error
    }
    current.layers = next
    return true
  }

  const actions = new Map([['boot', loadSDK], ['search', search], ['project', project], ['open', open],
    ['close', close], ['draw', draw], ['reset', reset]])
  function dispatch({ data }) {
    if (!record(data)) return
    if (data.event === 'proxy-result') {
      proxyPending.get(data.id)?.(data)
      return
    }
    if (data.event === 'cancel') {
      const call = calls.get(data.id)
      if (call) {
        calls.delete(data.id)
        call.cancel?.()
      }
      return
    }
    const { id, args, action } = data
    if (!(Number.isSafeInteger(id) && id > 0) && !(typeof id === 'string' && /^[\w-]{1,64}$/.test(id))) return
    if (!actions.has(action) || !record(args) || calls.has(id) || calls.size >= 12) {
      send({ id, error: 'blocked' })
      return
    }
    const call = {}
    calls.set(id, call)
    const live = () => calls.get(id) === call
    Promise.resolve().then(() => live() && actions.get(action)(args, call)).then(
      value => { if (live()) send({ id, value }) },
      error => { if (live()) send({ id, error: codeOf(error) }) }
    ).finally(() => { if (live()) calls.delete(id) })
  }
  function init(event) {
    if (event.source !== window.parent || event.origin !== origin || !record(event.data) ||
        event.data.type !== 'checkin-map-frame-init' || event.ports.length !== 1) return
    window.removeEventListener('message', init)
    const port = event.ports[0]
    // 在第三方 SDK 加载前绑定能力，之后不通过可被 SDK 改写的端口原型调用。
    send = port.postMessage.bind(port)
    port.onmessage = dispatch
  }
  window.addEventListener('message', init)
  window.parent.postMessage({ type: 'checkin-map-frame-ready' }, origin)
})()
