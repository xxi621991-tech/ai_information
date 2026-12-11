// 集中维护浏览器的登录状态和 API 请求。
// 页面通过同一份 sessionUser 获得账号信息。
import { ref } from 'vue'
import { readCurrentUser } from '../utils/news.js'
const storage = typeof localStorage === 'undefined' ? null : localStorage
export const sessionUser = ref(storage ? readCurrentUser(storage) : null)
export function currentToken() { return storage?.getItem('ai-event-token') || '' }
export function clearSession() { storage?.removeItem('ai-event-token'); storage?.removeItem('ai-event-user'); sessionUser.value = null }
// 统一登录响应与当前账户接口的字段，同时更新浏览器存储及 Vue 响应式状态。
export function saveSession(payload) {
  if (payload.token) storage?.setItem('ai-event-token', payload.token)
  const user = { id: payload.id ?? payload.userId, email: payload.email, role: payload.role, enabled: payload.enabled !== false, createdAt: payload.createdAt }
  storage?.setItem('ai-event-user', JSON.stringify(user)); sessionUser.value = user
  return user
}
// 给需要登录的请求带上令牌，把调用方取消和请求超时统一接到同一请求。
// 最后清理计时器和监听器。
export async function apiRequest(url, options = {}) {
  const { auth = true, ...rest } = options
  const token = auth ? currentToken() : ''
  const controller = new AbortController()
  const parentSignal = rest.signal
  const abort = () => controller.abort()
  if (parentSignal?.aborted) controller.abort()
  parentSignal?.addEventListener('abort', abort, { once: true })
  let timedOut = false
  const timer = setTimeout(() => { timedOut = true; controller.abort() }, 20000)
  try {
    const response = await fetch(url, { ...rest, signal: controller.signal, headers: { 'Content-Type':'application/json', ...(token ? { Authorization: 'Bearer ' + token } : {}), ...rest.headers } })
    const payload = response.status === 204 ? null : await response.json().catch(() => null)
    if (!response.ok) {
      // 只有本次请求用的令牌仍是当前令牌时才清理会话，旧请求迟到不会让刚登录的用户下线。
      if (response.status === 401 && token && token === currentToken()) clearSession()
      const error = new Error(payload?.message || (response.status === 401 ? '登录已失效或账号已停用，请重新登录。' : response.status === 403 ? '当前账号没有此操作权限。' : '请求失败，请稍后重试。'))
      error.status = response.status; error.code = payload?.code; throw error
    }
    return payload
  } catch (error) {
    if (timedOut) { const timeout = new Error('请求超时，请稍后重试。'); timeout.status = 408; throw timeout }
    throw error
  } finally { clearTimeout(timer); parentSignal?.removeEventListener('abort', abort) }
}
let refreshPromise, refreshToken
// 同一令牌发起的并行校验共享一次请求。
// 校验期间如果用户切换账号，旧响应会被忽略。
export async function refreshSession() {
  const token = currentToken()
  if (!token) { clearSession(); return null }
  if (refreshPromise && refreshToken === token) return refreshPromise
  refreshToken = token
  refreshPromise = apiRequest('/api/auth/me').then(user => {
    if (currentToken() !== token) return sessionUser.value
    if (!user || user.enabled === false) { clearSession(); return null }
    return saveSession(user)
  }).finally(() => { if (refreshToken === token) refreshPromise = null })
  return refreshPromise
}
