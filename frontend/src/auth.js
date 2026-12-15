export class UserMessage extends Error {}

const base = '/api/auth/'

export async function currentAdmin() {
  const response = await fetch(base + 'me')
  if (response.status === 401) return null
  if (!response.ok) throw new UserMessage('获取登录状态失败')
  return response.json()
}

// 登录后会更换会话，每次写入前获取当前会话的令牌。
export async function csrfToken() {
  const csrf = await fetch(base + 'csrf')
  if (!csrf.ok) throw new UserMessage('暂时无法连接登录服务')
  const { token } = await csrf.json()
  return token
}

async function submit(action, fields = {}) {
  const token = await csrfToken()
  const response = await fetch(base + action, {
    method: 'POST',
    headers: { 'X-CSRF-TOKEN': token },
    body: new URLSearchParams(fields)
  })
  if (response.status === 401) throw new UserMessage('账号或密码错误，请重新输入')
  if (response.status === 403) throw new UserMessage('页面已过期，请刷新后重试')
  if (response.status !== 204) throw new UserMessage('操作失败，请稍后重试')
}

export async function login(username, password) {
  await submit('login', { username, password })
  const admin = await currentAdmin()
  if (!admin) throw new UserMessage('登录状态未能保存，请刷新页面后重新登录')
  return admin
}

export function logout() {
  return submit('logout')
}
