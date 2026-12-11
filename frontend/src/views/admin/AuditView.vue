<script setup>
// 审计记录页。
// 按操作类型查询，可分页查看操作者、目标和操作时间。
import { ref } from 'vue'
import PaginationBar from '../../components/PaginationBar.vue'
import { usePagedResource } from '../../composables/usePagedResource'
import { buildQuery } from '../../utils/admin'
import { formatDateTime } from '../../utils/news'
const action=ref('')
const {items,total,page,size,loading,error,load}=usePagedResource((page,size)=>'/api/admin/audit-logs?'+buildQuery({action:action.value,page,size}))
</script>
<template><section><div class="admin-page-heading"><div><p class="admin-eyebrow">管理留痕</p><h1>操作记录</h1><p>查看账号、来源、订阅与任务的管理操作。</p></div></div><form class="admin-filter-bar" @submit.prevent="load(0)"><label>操作类型<input v-model="action" type="search" placeholder="输入操作类型，留空查看全部" /></label><button class="register-btn" :disabled="loading">查询记录</button></form><p v-if="error" class="admin-error" role="alert">{{error}}</p><p id="audit-scroll-hint" class="table-scroll-hint">表格内容较宽时，可左右滑动查看；键盘可聚焦表格区域后使用方向键。</p><div class="admin-card admin-table-wrap" role="region" tabindex="0" aria-label="操作审计列表，可横向滚动" aria-describedby="audit-scroll-hint" :aria-busy="loading"><table class="admin-table"><thead><tr><th>时间</th><th>操作者</th><th>操作</th><th>对象</th><th>说明</th></tr></thead><tbody><tr v-for="item in items" :key="item.id"><td>{{formatDateTime(item.createdAt)||'—'}}</td><td>{{item.actorEmail}}</td><td>{{item.action}}</td><td>{{item.targetType}} {{item.targetId}}</td><td>{{item.detail||'—'}}</td></tr><tr v-if="!items.length"><td colspan="5" class="admin-table-empty">{{loading?'正在读取记录…':'暂无匹配的操作记录'}}</td></tr></tbody></table></div><PaginationBar :page="page" :size="size" :total="total" :busy="loading" @change="load"/></section></template>
