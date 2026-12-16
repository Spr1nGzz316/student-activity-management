import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
const deployment = readFileSync(new URL('../../deploy/https.template', import.meta.url), 'utf8')
const framePolicy = deployment.split('\n').find(line => line.includes('add_header Content-Security-Policy') && line.includes('sandbox allow-scripts'))?.split('"')[1]
if (!framePolicy) throw new Error('Map frame policy is missing')

// 仅供本地开发服务器，生产构建不使用此插件。密钥来自进程环境，不用 VITE_ 注入。
const paths = new Set(['/v3/place/text', '/v5/place/text', '/v3/assistant/coordinate/convert'])
const prefix = '/_AMapService/'
const config = '/__checkin-map/config'

export function checkinMapDev() {
  return {
    name: 'checkin-local-amap',
    apply: 'serve',
    configureServer(server) {
      const webKey = process.env.ACTIVITY_AMAP_WEB_KEY
      const securityCode = process.env.ACTIVITY_AMAP_SECURITY_CODE
      const enabled = process.env.ACTIVITY_AMAP_ENABLED === '1' && webKey && securityCode
      const generation = randomUUID()
      const target = server.config.server.proxy?.['/api']
      const auth = new URL('/api/auth/me', typeof target === 'string' ? target : target?.target ?? 'http://127.0.0.1:8085')
      server.middlewares.use(async (req, res, next) => {
        if (req.url?.split('?')[0] === '/checkin-map-frame.html') {
          const authority = req.headers.host ?? ''
          if (!/^(127\.0\.0\.1|localhost)(:\d+)?$/.test(authority)) { res.writeHead(403).end(); return }
          const scheme = req.socket.encrypted ? 'https://' : 'http://'
          res.setHeader('Content-Security-Policy', framePolicy.replace('https://__IP__', scheme + authority))
          res.setHeader('Permissions-Policy', 'geolocation=(), camera=(), microphone=()')
          res.setHeader('Referrer-Policy', 'strict-origin')
          res.setHeader('Cache-Control', 'no-store')
          return next()
        }
        if (req.url !== config && !req.url.startsWith(prefix)) return next()
        const send = (status, body = '', type = 'application/json', extra = {}) => {
          res.writeHead(status, { 'Cache-Control': 'no-store', 'Content-Type': type,
            'X-Content-Type-Options': 'nosniff', 'Cross-Origin-Resource-Policy': 'same-origin', ...extra })
          res.end(body)
        }
        if (!enabled) return send(req.url === config ? 204 : 404)
        const probe = req.method === 'HEAD' && req.url === config
        if ((!probe && req.method !== 'GET') || !['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(req.socket.remoteAddress) ||
            !['127.0.0.1', 'localhost', '[::1]'].includes(auth.hostname) ||
            !/^(127\.0\.0\.1|localhost)(:\d+)?$/.test(req.headers.host) ||
            req.headers['sec-fetch-site'] !== 'same-origin' || !req.headers.cookie) return send(403)
        try {
          const status = await fetch(auth, { headers: { cookie: req.headers.cookie }, redirect: 'error',
            signal: AbortSignal.timeout(2500) })
          await status.body?.cancel()
          if (status.status !== 200) return send(403)
          if (req.url === config) {
            return send(200, probe ? '' : JSON.stringify({ webKey }), 'application/json', { 'X-Map-Generation': generation })
          }
          const url = new URL(req.url, 'https://restapi.amap.com')
          const path = url.pathname.slice(prefix.length - 1)
          if (!url.pathname.startsWith(prefix) || !paths.has(path)) return send(404)
          // 只代理地点检索、坐标转换。禁止客户端指定上游、转发 Cookie、跟随重定向或替换密钥。
          url.pathname = path
          url.searchParams.set('key', webKey)
          url.searchParams.set('jscode', securityCode)
          const result = await fetch(url, { redirect: 'error', signal: AbortSignal.timeout(5000) })
          const body = await result.text()
          if (!result.ok || body.includes(securityCode)) return send(502)
          const isScript = url.searchParams.has('callback')
          return send(200, body, isScript ? 'application/javascript; charset=utf-8' : 'application/json; charset=utf-8')
        } catch {
          // 错误及上游地址可能携带私有参数，不回显也不记录。
          return send(502)
        }
      })
    }
  }
}
