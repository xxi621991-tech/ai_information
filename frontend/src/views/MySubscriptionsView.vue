<script setup>
// 账号的订阅清单，读取登录用户自己的数据。
// 取消关注后刷新这一页，必要时回到上一页。
import { ref, watch, onBeforeUnmount } from 'vue'
import AppIcon from '../components/AppIcon.vue'
import ArticleCover from '../components/ArticleCover.vue'
import PaginationBar from '../components/PaginationBar.vue'
import { usePagedResource } from '../composables/usePagedResource'
import { apiRequest,sessionUser,clearSession } from '../state/session'
import { useRouter } from 'vue-router'
import { adminError,buildQuery } from '../utils/admin'
import { eventCoverage } from '../utils/clustering'
const router=useRouter(),busy=ref(null),notice=ref('')
const {items,total,page,size,loading,error,load}=usePagedResource((page,size)=>'/api/subscriptions?'+buildQuery({page,size}))
let disposed=false,leaving=false
watch(sessionUser,user=>{if(!user&&!leaving)router.replace('/?login=1&redirect=/subscriptions')})
onBeforeUnmount(()=>{disposed=true})
async function cancel(item){busy.value=item.id;error.value='';try{await apiRequest('/api/subscriptions/events/'+item.eventId,{method:'DELETE'});if(disposed)return;notice.value='已取消订阅。';await load();if(!items.value.length&&page.value>0)await load(page.value-1)}catch(e){if(disposed)return;error.value=adminError(e);if(e.status===401)router.replace('/?login=1&redirect=/subscriptions')}finally{busy.value=null}}
function logout(){leaving=true;clearSession();router.push('/')}
</script>
<template><div class="app-shell"><header class="topbar"><RouterLink to="/" class="brand brand-link"><span class="brand-mark" aria-hidden="true"><span/><span/></span><span>AI事件聚合</span></RouterLink><div class="top-actions"><RouterLink to="/" class="login-btn return-link">返回事件流</RouterLink><RouterLink v-if="sessionUser?.role==='ADMIN'" to="/admin" class="login-btn return-link">管理后台</RouterLink><button class="login-btn" @click="logout">退出</button></div></header><main class="subscriptions-body"><div class="admin-page-heading"><div><p class="admin-eyebrow">我的关注</p><h1>我的订阅</h1><p>关注的事件保存在当前账号中，可随时继续阅读。</p></div><button class="login-btn" :disabled="loading" @click="load()">刷新订阅</button></div><p v-if="error" class="admin-error" role="alert">{{error}}</p><p v-if="notice" class="admin-success" role="status">{{notice}}</p><div class="my-subscriptions-list" :aria-busy="loading"><article v-for="item in items" :key="item.id" class="event-card"><ArticleCover :src="item.event?.coverImageUrl||''" :to="'/events/'+item.eventId" :link-label="'阅读：'+(item.event?.title||'事件')"/><div class="event-content"><RouterLink :to="'/events/'+item.eventId" class="event-title-link"><h2>{{item.event?.title||'事件 '+item.eventId}}</h2></RouterLink><p class="event-summary">{{item.event?.summary}}</p><div class="event-footer"><span class="meta-item">{{eventCoverage(item.event)}}</span><button class="subscribe-btn icon-label" :disabled="busy!==null" @click="cancel(item)"><AppIcon name="star-filled" />{{busy===item.id?'取消中…':'取消订阅'}}</button></div></div></article><div v-if="!items.length" class="empty-state"><strong>{{loading?'正在读取订阅':'还没有订阅事件'}}</strong><p>在事件信息流点击“订阅”，即可在这里找到关注的事件。</p><RouterLink to="/" class="detail-btn">浏览事件</RouterLink></div></div><PaginationBar :page="page" :size="size" :total="total" :busy="loading||busy!==null" @change="load"/></main></div></template>
