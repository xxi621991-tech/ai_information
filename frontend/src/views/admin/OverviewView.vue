<script setup>
// 后台概览页。
// 读取统计接口并提供前往各管理模块的入口。
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { apiRequest } from '../../state/session'
import { adminError } from '../../utils/admin'
const data = ref(null), loading = ref(false), error = ref('')
let controller
const metrics = [['events','有效事件'],['articles','来源文章'],['subscriptions','有效订阅'],['users','注册用户'],['enabledSources','启用数据源'],['disabledUsers','停用账号']]
async function load() { controller?.abort(); controller = new AbortController(); loading.value=true; error.value=''; try { data.value=await apiRequest('/api/admin/overview',{signal:controller.signal}) } catch(e){if(e.name!=='AbortError')error.value=adminError(e)} finally{loading.value=false} }
onMounted(load); onBeforeUnmount(()=>controller?.abort())
</script>
<template><section><div class="admin-page-heading"><div><p class="admin-eyebrow">运营概览</p><h1>掌握网站运行情况</h1><p>查看当前数据库中的资讯、账号与订阅。</p></div><button class="login-btn" :disabled="loading" @click="load">刷新概览</button></div><p v-if="error" class="admin-error" role="alert">{{ error }}</p><p v-if="loading && !data" class="admin-loading">正在读取运行数据…</p><div v-else class="admin-metrics"><div v-for="[key,label] in metrics" :key="key" class="admin-metric"><span>{{ label }}</span><strong>{{ data?.[key] ?? '—' }}</strong></div></div><div class="admin-card admin-quick-links"><h2>日常管理</h2><RouterLink to="/admin/tasks"><strong>更新与整理资讯</strong><span>采集、精确去重、语义聚类与任务日志</span></RouterLink><RouterLink to="/admin/sources"><strong>维护数据源</strong><span>配置当前支持来源的RSS地址和启用状态</span></RouterLink><RouterLink to="/admin/users"><strong>账号与订阅</strong><span>查看用户状态，管理事件订阅</span></RouterLink></div></section></template>
