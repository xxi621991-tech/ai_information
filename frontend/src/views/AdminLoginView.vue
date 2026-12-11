<script setup>
// 管理员独立登录入口。
// 先通过通用账号验证，再确认返回的角色能进入后台。
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { apiRequest, saveSession, refreshSession, currentToken } from '../state/session'
import { adminError } from '../utils/admin'
const router = useRouter(), route = useRoute()
const email = ref(''), password = ref(''), busy = ref(false), error = ref(route.query.denied ? '当前账号没有管理权限，请使用管理员账号登录。' : '')
let disposed = false, controller, version = 0
onBeforeUnmount(() => { disposed = true; version++; controller?.abort() })
async function submit() {
  busy.value = true; error.value = ''; controller?.abort(); controller = new AbortController(); const requestVersion = ++version, tokenBefore = currentToken()
  try {
    const auth = await apiRequest('/api/auth/login', { method:'POST', auth:false, signal:controller.signal, body:JSON.stringify({email:email.value.trim(), password:password.value}) })
    if (disposed || requestVersion !== version || tokenBefore !== currentToken()) return
    if (auth?.role !== 'ADMIN') { error.value = '该账号没有管理员权限。'; return }
    saveSession(auth)
    const user = await refreshSession()
    if (disposed || requestVersion !== version) return
    if (user?.role !== 'ADMIN') throw new Error('该账号没有管理员权限。')
    await router.replace('/admin/overview')
  } catch (cause) { if (!disposed && requestVersion === version && cause.name !== 'AbortError') error.value = adminError(cause) }
  finally { if (!disposed && requestVersion === version) { busy.value = false; password.value = '' } }
}
onMounted(async () => { if (currentToken() && !route.query.denied) { try { if ((await refreshSession())?.role === 'ADMIN' && !disposed && !busy.value) router.replace('/admin/overview') } catch {} } })
</script>
<template><main class="admin-login-page"><RouterLink to="/" class="brand brand-link"><span class="brand-mark" aria-hidden="true"><span/><span/></span><span>AI事件聚合</span></RouterLink><form class="admin-login-card" @submit.prevent="submit"><p class="admin-eyebrow">运营管理</p><h1>管理员登录</h1><p class="admin-description">使用管理员邮箱和密码进入后台。</p><label>管理员邮箱<input v-model.trim="email" type="email" required autocomplete="username" /></label><label>密码<input v-model="password" type="password" required autocomplete="current-password" /></label><p v-if="error" class="admin-error" role="alert">{{ error }}</p><button class="register-btn" :disabled="busy">{{ busy ? '登录中…' : '登录后台' }}</button><RouterLink to="/" class="text-link">返回事件信息流</RouterLink></form></main></template>
