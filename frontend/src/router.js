// 定义公开页面、登录入口和管理页面的路径，同时负责切换页面时如何恢复滚动。
import { createRouter, createWebHistory } from 'vue-router'
import HomeView from './views/HomeView.vue'
import EventDetailView from './views/EventDetailView.vue'
import { currentToken, refreshSession } from './state/session'
import { waitForFeedRender } from './utils/feedReady'
let scrollVersion=0
const router = createRouter({
  history: createWebHistory(),
  // 用户从详情返回首页时，要等事件列表渲染完再恢复滚动，否则列表还短，浏览器会跳到错误位置。
  async scrollBehavior(to,from,savedPosition) {
    const current=++scrollVersion
    if(savedPosition) {
      if(to.name==='home')await waitForFeedRender()
      return current===scrollVersion&&router.currentRoute.value.fullPath===to.fullPath?savedPosition:false
    }
    if(to.path===from.path)return false
    return {left:0,top:0}
  },
  routes: [
    { path:'/', name:'home', component:HomeView },
    { path:'/events/:id', name:'event-detail', component:EventDetailView, props:true },
    { path:'/subscriptions', component:()=>import('./views/MySubscriptionsView.vue'), meta:{ auth:true } },
    { path:'/admin/login', component:()=>import('./views/AdminLoginView.vue') },
    { path:'/admin', component:()=>import('./views/AdminLayout.vue'), meta:{ admin:true }, children:[
      { path:'', redirect:'/admin/overview' },
      { path:'overview', component:()=>import('./views/admin/OverviewView.vue') },
      { path:'sources', component:()=>import('./views/admin/SourcesView.vue') },
      { path:'tasks', component:()=>import('./views/admin/TasksView.vue') },
      { path:'users', component:()=>import('./views/admin/UsersView.vue') },
      { path:'subscriptions', component:()=>import('./views/admin/SubscriptionsView.vue') },
      { path:'audit', component:()=>import('./views/admin/AuditView.vue') },
    ]},
  ],
})
// 进入订阅或后台页面之前向服务器确认当前账户。
// 没有可用会话就跳转登录，后台还要求管理员角色。
router.beforeEach(async to=>{
  if(!to.meta.admin&&!to.meta.auth)return true
  if(!currentToken())return to.meta.admin?'/admin/login':'/?login=1&redirect=/subscriptions'
  try{const user=await refreshSession();if(!user)return to.meta.admin?'/admin/login':'/?login=1&redirect=/subscriptions';if(to.meta.admin&&user.role!=='ADMIN')return '/admin/login?denied=1';return true}
  catch(error){return to.meta.admin?'/admin/login':'/?login=1&redirect=/subscriptions'}
})
export default router
