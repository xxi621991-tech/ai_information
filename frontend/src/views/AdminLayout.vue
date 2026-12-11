<script setup>
// 管理后台外壳，统一放置导航和账号操作。
// 子路由负责展示具体管理页面。
import { watch } from 'vue'
import { useRouter } from 'vue-router'
import { sessionUser, clearSession } from '../state/session'
const router = useRouter()
const links = [['overview','概览'],['sources','数据源'],['tasks','任务与日志'],['users','用户管理'],['subscriptions','订阅管理'],['audit','操作记录']]
watch(sessionUser, user => { if (!user) router.replace('/admin/login') })
function logout() { clearSession(); router.replace('/admin/login') }
</script>
<template><div class="admin-shell"><header class="topbar admin-topbar"><RouterLink to="/" class="brand brand-link"><span class="brand-mark" aria-hidden="true"><span/><span/></span><span>AI事件聚合</span></RouterLink><div class="top-actions"><RouterLink to="/" class="login-btn return-link">返回网站</RouterLink><span class="user-chip">{{ sessionUser?.email }}</span><button class="login-btn" @click="logout">退出登录</button></div></header><div class="admin-workspace"><aside class="admin-sidebar"><p class="admin-sidebar-title">管理后台</p><nav aria-label="后台导航"><RouterLink v-for="[path,label] in links" :key="path" :to="'/admin/'+path">{{ label }}</RouterLink></nav><p class="admin-sidebar-note">数据、任务与账号管理</p></aside><main class="admin-main"><RouterView/></main></div></div></template>
