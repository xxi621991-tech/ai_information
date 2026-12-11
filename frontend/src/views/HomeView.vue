<script setup>
// 网站首页。
// 把事件列表、来源、筛选、登录状态和订阅动作组织成一个页面。
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import AppIcon from '../components/AppIcon.vue'
import ArticleCover from '../components/ArticleCover.vue'
import { useDialog } from '../composables/useDialog'
import { appliedFilterSummary,appliedFilterCount } from '../utils/mobile'
import { beginFeedRender } from '../utils/feedReady'
import { eventCoverage } from '../utils/clustering'
import { articleTime, buildEventQuery, eventLanguage } from '../utils/news'
import { useRoute, useRouter } from 'vue-router'
import { sessionUser, currentToken, saveSession, clearSession, refreshSession, apiRequest } from '../state/session'

const categories = [
  { key: 'all', label: '全部', icon: 'appstore' },
  { key: 'model', label: '模型发布', icon: 'robot' },
  { key: 'paper', label: '论文', icon: 'file-text' },
  { key: 'industry', label: '行业动态', icon: 'rise' },
  { key: 'open-source', label: '开源项目', icon: 'code' },
]
const dateOptions = [
  ['all', '全部时间'], ['day', '最近 24 小时'], ['three-days', '最近 3 天'],
  ['week', '最近 7 天'], ['month', '最近 30 天'], ['custom', '自定义范围'],
]
const feedLanguages = [
  { key: 'zh', label: '中文' },
  { key: 'en', label: '英文' },
  { key: 'all', label: '全部语言' },
]
const feedLanguageKey = 'ai-event-feed-language'
// 首次打开默认阅读中文资讯，也可恢复本地已保存的语言选择。
function initialFeedLanguage() {
  try {
    const saved = sessionStorage.getItem(feedLanguageKey)
    return feedLanguages.some(language => language.key === saved) ? saved : 'zh'
  } catch {
    return 'zh'
  }
}
const activeLanguage = ref(initialFeedLanguage())

const sources = ref([])
const sourceSearch = ref('')
const sourceError = ref('')
const events = ref([])
const loading = ref(true)
const loadError = ref('')
const activeCategory = ref('all')
const dateFilter = ref('all')
const appliedDate = ref({ date: 'all', dateFrom: '', dateTo: '' })
const sourceFilter = ref('')
const search = ref('')
const subscriptions = ref(new Set())
const customStart = ref('')
const customEnd = ref('')
const customError = ref('')
const authMode = ref('')
const authDialog = ref(null)
const filtersExpanded = ref(false)
const {onDialogKeydown}=useDialog(authDialog,authMode,closeAuth)
const authEmail = ref('')
const authPassword = ref('')
const authMessage = ref('')
const authSubmitting = ref(false)
const currentUser = sessionUser
const route = useRoute(), router = useRouter()
const subscriptionBusy = ref(new Set())
const subscriptionError = ref('')
const subscriptionLoading = ref(false)
const subscriptionReady = ref(!currentToken())
let subscriptionController, subscriptionVersion = 0, authController, authVersion = 0
let eventController
let sourceController
let debounceTimer
let disposed = false
let requestVersion = 0
let finishFeedRender=()=>{}

const visibleSources = computed(() => sources.value.filter((source) => source.name.toLowerCase().includes(sourceSearch.value.trim().toLowerCase())))
// 页面选择的条件变化后，重新拼出后端查询参数。
// 语言选择会在前端进一步过滤当前事件列表。
const queryString = computed(() => buildEventQuery({
  category: activeCategory.value, source: sourceFilter.value, search: search.value, ...appliedDate.value,
}))
const hasFilters = computed(() => Boolean(queryString.value))
const visibleEvents = computed(() => activeLanguage.value === 'all'
  ? events.value
  : events.value.filter(event => event.language === activeLanguage.value))
const languageLabel = computed(() => feedLanguages.find(language => language.key === activeLanguage.value).label)
const canShowOtherLanguages = computed(() => events.value.length > 0 && visibleEvents.value.length === 0)
const filterSummary=computed(()=>appliedFilterSummary({category:activeCategory.value,categoryLabel:categories.find(item=>item.key===activeCategory.value)?.label,source:sourceFilter.value,search:search.value,...appliedDate.value}))
const filterCount=computed(()=>appliedFilterCount({category:activeCategory.value,source:sourceFilter.value,search:search.value,...appliedDate.value}))

// 把接口记录补齐为卡片所需的字段，例如类别名称、语言和来源数组。
function normalizeEvent(event) {
  const category = event.category || 'industry'
  return {
    ...event, category, language: eventLanguage(event),
    categoryLabel: event.categoryLabel || categories.find((item) => item.key === category)?.label || '行业动态',
    sourceNames: Array.isArray(event.sourceNames) ? event.sourceNames : [],
    sources: event.sources ?? 0,
  }
}

// 取最新筛选结果并更新信息流。
// 取消上一条网络请求并跟踪请求版本，防止连续筛选时旧数据覆盖新数据。
async function loadEvents() {
  const rendered=beginFeedRender()
  finishFeedRender=rendered
  clearTimeout(debounceTimer)
  eventController?.abort()
  const version = ++requestVersion
  const controller = new AbortController()
  eventController = controller
  loading.value = true
  loadError.value = ''
  try {
    const response = await fetch('/api/events' + (queryString.value ? '?' + queryString.value : ''), { signal: controller.signal })
    if (!response.ok) throw new Error('暂时无法读取资讯，请稍后重试')
    const payload = await response.json()
    const rows = Array.isArray(payload) ? payload : payload.data
    if (!Array.isArray(rows)) throw new Error('资讯数据格式异常，请稍后重试')
    if (!disposed && version === requestVersion) events.value = rows.map(normalizeEvent)
  } catch (error) {
    if (error.name !== 'AbortError' && !disposed && version === requestVersion) loadError.value = error.message || '事件加载失败'
  } finally {
    if (!disposed && version === requestVersion) {
      loading.value = false
      await nextTick()
      if (!disposed && version === requestVersion) rendered()
    }
  }
}

// 来源菜单直接读取后台返回的名单，后端接入的数据源因此可以出现在筛选项中。
async function loadSources() {
  sourceController?.abort()
  const controller = new AbortController()
  sourceController = controller
  sourceError.value = ''
  try {
    const response = await fetch('/api/sources', { signal: controller.signal })
    if (!response.ok) throw new Error('来源列表暂时无法加载')
    const payload = await response.json()
    const rows = Array.isArray(payload) ? payload : payload.data
    if (!Array.isArray(rows)) throw new Error('来源列表格式异常')
    sources.value = rows.filter((source) => typeof source.name === 'string')
  } catch (error) {
    if (error.name !== 'AbortError' && !disposed) sourceError.value = error.message
  }
}

// 条件改变时短暂合并连续输入，避免每敲一个字都马上发送网络请求。
watch(queryString, () => {
  finishFeedRender=beginFeedRender()
  // Cancel immediately so older requests cannot replace results while the next search is debounced.
  eventController?.abort()
  requestVersion += 1
  clearTimeout(debounceTimer)
  debounceTimer = setTimeout(loadEvents, 250)
}, { immediate: true })
onMounted(async () => {
  loadSources()
  if (route.query.login) openAuth('login')
  if (currentToken()) { try { await refreshSession(); await loadSubscriptions() } catch (error) { if (error.status !== 401) subscriptionError.value = '暂时无法验证登录状态，请刷新重试。' } }
})
// 离开首页时停止定时器和正在等待的请求，避免已关闭的页面继续响应。
onBeforeUnmount(() => {
  finishFeedRender()
  disposed = true
  authVersion += 1
  authController?.abort()
  eventController?.abort()
  sourceController?.abort()
  subscriptionVersion += 1
  subscriptionController?.abort()
  clearTimeout(debounceTimer)
})

function selectCategory(key) { activeCategory.value = key }
function selectLanguage(key) {
  activeLanguage.value = key
  try { sessionStorage.setItem(feedLanguageKey, key) } catch { /* Keep the current selection if storage is unavailable. */ }
}
// 登录后读取已订阅事件编号，让首页卡片恢复正确的关注状态。
async function loadSubscriptions() {
  if (disposed || subscriptionBusy.value.size) return
  subscriptionError.value = ''
  subscriptionController?.abort(); subscriptionController = new AbortController()
  const version = ++subscriptionVersion, token = currentToken()
  subscriptions.value = new Set(); subscriptionReady.value = !token
  if (!token) return
  subscriptionLoading.value = true
  try {
    const ids = await apiRequest('/api/subscriptions/event-ids', { signal: subscriptionController.signal })
    if (!disposed && version === subscriptionVersion && currentToken() === token) { subscriptions.value = new Set(ids); subscriptionReady.value = true }
  } catch (error) { if (!disposed && version === subscriptionVersion && error.name !== 'AbortError') subscriptionError.value = error.message }
  finally { if (!disposed && version === subscriptionVersion) subscriptionLoading.value = false }
}
// 检查登录状态后按当前订阅状态选择增加或取消。
// 成功后同步卡片显示。
async function toggleSubscription(eventId) {
  if (!currentToken()) { subscriptionError.value = '请先登录，再订阅关注的事件。'; openAuth('login'); return }
  if (!subscriptionReady.value || subscriptionLoading.value || subscriptionBusy.value.has(eventId)) return
  const token = currentToken(), version = subscriptionVersion, wasSubscribed = subscriptions.value.has(eventId)
  subscriptionBusy.value = new Set([...subscriptionBusy.value, eventId]); subscriptionError.value = ''
  try {
    await apiRequest('/api/subscriptions/events/' + eventId, { method: wasSubscribed ? 'DELETE' : 'PUT' })
    if (!disposed && version === subscriptionVersion && token === currentToken()) {
      const next = new Set(subscriptions.value); wasSubscribed ? next.delete(eventId) : next.add(eventId); subscriptions.value = next
    }
  } catch (error) { if (!disposed && token === currentToken()) subscriptionError.value = error.message }
  finally { if (!disposed && token === currentToken()) { const next = new Set(subscriptionBusy.value); next.delete(eventId); subscriptionBusy.value = next } }
}
watch(currentUser, user => {
  if (!user) { subscriptionVersion += 1; subscriptionController?.abort(); subscriptions.value = new Set(); subscriptionBusy.value = new Set(); subscriptionReady.value = true; subscriptionLoading.value = false }
})
function onDateFilterChange(value) {
  dateFilter.value = value
  customError.value = ''
  // Selecting custom opens the draft fields without changing the currently applied range.
  if (value !== 'custom') appliedDate.value = { date: value, dateFrom: '', dateTo: '' }
}
// 只在日期完整且顺序有效时提交自定义范围。
// 日期输入过程中先保留为草稿，避免触发不完整查询。
function applyCustomDate() {
  customError.value = ''
  if (!customStart.value || !customEnd.value) {
    customError.value = '请选择开始日期和结束日期'
    return
  }
  if (customEnd.value < customStart.value) {
    customError.value = '结束日期不能早于开始日期'
    return
  }
  dateFilter.value = 'custom'
  appliedDate.value = { date: 'custom', dateFrom: customStart.value, dateTo: customEnd.value }
}
function clearCustomDate() {
  customStart.value = ''
  customEnd.value = ''
  customError.value = ''
  dateFilter.value = 'all'
  appliedDate.value = { date: 'all', dateFrom: '', dateTo: '' }
}
function clearFilters() {
  sourceSearch.value = ''
  activeCategory.value = 'all'
  sourceFilter.value = ''
  search.value = ''
  clearCustomDate()
}
function openAuth(mode) {
  if (authSubmitting.value) return
  authMode.value = mode
  authEmail.value = ''
  authPassword.value = ''
  authMessage.value = ''
}
function closeAuth() {
  authVersion += 1
  authController?.abort()
  authSubmitting.value = false
  authMode.value = ''
  authPassword.value = ''
}
// 同一个弹窗支持登录和注册，提交时根据模式选择接口，成功后同步全站会话。
async function submitAuth() {
  authSubmitting.value = true
  authMessage.value = ''
  authController?.abort(); authController = new AbortController()
  const controller=authController
  const version = ++authVersion, tokenBefore = currentToken()
  let timedOut=false
  const timeout=setTimeout(()=>{timedOut=true;controller.abort()},20000)
  try {
    const response = await fetch('/api/auth/' + authMode.value, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, signal: controller.signal,
      body: JSON.stringify({ email: authEmail.value, password: authPassword.value }),
    })
    const payload = await response.json()
    if (!response.ok) throw new Error(payload.message || '操作失败')
    if (disposed || version !== authVersion || currentToken() !== tokenBefore) return
    saveSession(payload)
    authMode.value = ''
    authPassword.value = ''
    await loadSubscriptions()
    if (disposed || version !== authVersion || payload.token !== currentToken()) return
    if (route.query.redirect === '/subscriptions') await router.replace('/subscriptions')
    else if (route.query.login) await router.replace('/')
  } catch (error) {
    if (!disposed && version === authVersion && (error.name !== 'AbortError'||timedOut)) authMessage.value = timedOut?'请求超时，请重试。':error.message || '操作失败'
  } finally { clearTimeout(timeout);if (!disposed && version === authVersion) authSubmitting.value = false }
}
function logout() { clearSession(); subscriptionError.value = '' }
</script>

<template>
  <div class="app-shell">
    <header class="topbar home-topbar">
      <RouterLink to="/" class="brand brand-link" aria-label="AI事件聚合首页">
        <span class="brand-mark" aria-hidden="true"><span /><span /><span /></span><span>AI事件聚合</span>
      </RouterLink>
      <div class="top-actions">
        <label class="search-box"><AppIcon name="search" /><input v-model="search" placeholder="搜索 AI 资讯..." aria-label="搜索 AI 资讯" /></label>
        <div class="account-actions">
        <RouterLink v-if="currentUser?.role === 'ADMIN'" to="/admin" class="login-btn return-link">管理后台</RouterLink>
        <template v-if="currentUser"><RouterLink to="/subscriptions" class="login-btn return-link">我的订阅</RouterLink><span class="user-chip">{{ currentUser.email }}</span><button class="login-btn" @click="logout">退出</button></template>
        <template v-else><button class="login-btn" @click="openAuth('login')">登录</button><button class="register-btn" @click="openAuth('register')">注册</button></template>
        </div>
      </div>
    </header>
    <main class="page-body">
      <nav class="category-sidebar" aria-label="事件分类">
        <button v-for="category in categories" :key="category.key" :class="['category-item', { active: activeCategory === category.key }]" :aria-pressed="activeCategory === category.key" @click="selectCategory(category.key)">
          <AppIcon :name="category.icon" class="category-icon" /><span>{{ category.label }}</span>
        </button>
      </nav>
      <aside :class="['filter-panel',{'filters-expanded':filtersExpanded}]" aria-label="日期与来源筛选">
        <button class="mobile-filter-toggle" type="button" :aria-expanded="filtersExpanded" aria-controls="event-filter-fields" :aria-label="filtersExpanded?'收起筛选条件':'展开筛选条件'" @click="filtersExpanded=!filtersExpanded"><span class="icon-label"><AppIcon name="filter" /><span>筛选条件</span><span v-if="filterCount" class="filter-count-badge">{{filterCount}}</span></span><span>{{filtersExpanded?'收起':'展开'}}</span></button>
        <p class="applied-filter-summary">{{filterSummary}}</p>
        <button v-if="hasFilters" type="button" class="filter-reset text-button" @click="clearFilters">重置全部条件</button>
        <div id="event-filter-fields" class="filter-fields">
        <div class="panel-title filter-desktop-title"><AppIcon name="filter" class="filter-icon" /> 筛选条件</div>
        <fieldset class="filter-group"><legend><AppIcon name="calendar" class="date-legend-icon" />日期</legend>
          <label v-for="[value, label] in dateOptions" :key="value" class="radio-row"><input type="radio" name="date" :checked="dateFilter === value" @change="onDateFilterChange(value)" /><span>{{ label }}</span></label>
          <div v-if="dateFilter === 'custom'" class="custom-date-form">
            <label>开始日期<input v-model="customStart" type="date" /></label>
            <label>结束日期<input v-model="customEnd" type="date" :min="customStart || undefined" /></label>
            <p v-if="customError" class="filter-error" role="alert">{{ customError }}</p>
            <div class="custom-date-actions"><button class="detail-btn" type="button" @click="applyCustomDate">应用</button><button class="subscribe-btn" type="button" @click="clearCustomDate">清除</button></div>
          </div>
        </fieldset>
        <fieldset class="filter-group"><legend>来源</legend>
          <label class="source-search"><AppIcon name="search" /><input v-model="sourceSearch" placeholder="搜索来源..." aria-label="搜索资讯来源" /></label>
          <label class="radio-row"><input v-model="sourceFilter" type="radio" name="source" value="" /><span>全部来源</span></label>
          <label v-for="source in visibleSources" :key="source.id" class="radio-row"><input v-model="sourceFilter" type="radio" name="source" :value="source.name" /><span>{{ source.name }}</span></label>
          <p v-if="sourceError" class="source-load-error">{{ sourceError }} <button class="text-button" @click="loadSources">重试</button></p>
          <p v-else-if="sourceSearch && !visibleSources.length" class="source-hint">没有匹配的来源</p>
        </fieldset>
        </div>
      </aside>
      <section class="feed-column" aria-label="事件信息流" :aria-busy="loading">
        <div class="feed-heading">
          <div class="feed-heading-title">
            <h1><AppIcon name="appstore" class="feed-heading-icon" /> 最新事件</h1>
            <span class="feed-count" aria-live="polite">{{ visibleEvents.length }} 个事件</span>
          </div>
          <div class="feed-language" role="group" aria-label="资讯语言">
            <button
              v-for="language in feedLanguages" :key="language.key" type="button"
              :aria-pressed="activeLanguage === language.key" @click="selectLanguage(language.key)"
            >{{ language.label }}</button>
          </div>
        </div>
        <p v-if="subscriptionError" class="admin-error" role="alert">{{ subscriptionError }} <button v-if="currentUser" class="text-button" :disabled="subscriptionBusy.size > 0" @click="loadSubscriptions">重试订阅状态</button></p>
        <div class="event-list">
          <div v-if="loading" class="empty-state"><span aria-hidden="true">◷</span><strong>正在加载事件</strong><p>正在读取最新资讯。</p></div>
          <div v-else-if="loadError" class="empty-state" role="alert"><strong>事件加载失败</strong><p>{{ loadError }}</p><button class="detail-btn" @click="loadEvents">重试</button></div>
          <template v-else>
            <article v-for="event in visibleEvents" :key="event.id" class="event-card">
              <ArticleCover :src="event.coverImageUrl || ''" :to="'/events/' + event.id" :link-label="'阅读：' + event.title" />
              <div class="event-content">
                <div class="event-heading">
                  <RouterLink :to="'/events/' + event.id" class="event-title-link"><h2 :lang="event.language">{{ event.title }}</h2></RouterLink>
                  <span :class="['tag', 'tag-' + event.category]">{{ event.categoryLabel }}</span>
                </div>
                <RouterLink :to="'/events/' + event.id" class="event-summary-link"><p class="event-summary" :lang="event.summary ? event.language : undefined">{{ event.summary || '该事件暂无摘要，可进入详情查看来源文章。' }}</p></RouterLink>
                <div class="event-footer">
                  <div class="event-meta"><span class="meta-item">{{ eventCoverage(event) }}</span><span class="meta-divider" /><time class="meta-item" :datetime="event.publishedAt || undefined">{{ articleTime(event) }}</time></div>
                  <div class="event-actions">
                    <button :class="['subscribe-btn icon-label', { 'is-subscribed': subscriptions.has(event.id) }]" :disabled="subscriptionBusy.has(event.id) || subscriptionLoading || !subscriptionReady" @click="toggleSubscription(event.id)"><AppIcon :name="subscriptions.has(event.id) ? 'star-filled' : 'star'" />{{ subscriptions.has(event.id) ? '已订阅' : '订阅' }}</button>
                    <RouterLink :to="'/events/' + event.id" class="detail-btn">查看详情</RouterLink>
                  </div>
                </div>
              </div>
            </article>
            <div v-if="!visibleEvents.length" class="empty-state">
              <template v-if="canShowOtherLanguages">
                <strong>暂无匹配的{{ languageLabel }}资讯</strong>
                <button class="detail-btn" @click="selectLanguage('all')">查看全部语言</button>
              </template>
              <template v-else>
                <strong>{{ hasFilters ? '没有找到匹配的事件' : '暂无资讯' }}</strong>
                <p>{{ hasFilters ? '试试更换分类、来源、日期或搜索关键词。' : '采集完成后，资讯会显示在这里。' }}</p>
                <button v-if="hasFilters" class="detail-btn" @click="clearFilters">清除筛选</button>
                <button v-else class="detail-btn" @click="loadEvents">刷新资讯</button>
              </template>
            </div>
          </template>
        </div>
      </section>

    </main>
    <div v-if="authMode" class="auth-backdrop" @click.self="closeAuth" @keydown="onDialogKeydown">
      <form ref="authDialog" class="auth-modal" role="dialog" aria-modal="true" aria-labelledby="auth-title" aria-describedby="auth-hint" tabindex="-1" @submit.prevent="submitAuth">
        <button type="button" class="auth-close dialog-close" aria-label="关闭" @click="closeAuth">×</button>
        <h2 id="auth-title">{{ authMode === 'login' ? '登录 AI事件聚合' : '注册 AI事件聚合' }}</h2>
        <p id="auth-hint" class="auth-hint">使用邮箱和密码访问你的事件信息流。</p>
        <label>邮箱<input v-model.trim="authEmail" data-dialog-initial-focus type="email" autocomplete="email" required placeholder="name@example.com" /></label>
        <label>密码<input v-model="authPassword" type="password" :autocomplete="authMode === 'login' ? 'current-password' : 'new-password'" minlength="8" required placeholder="至少 8 位密码" /></label>
        <p v-if="authMessage" class="auth-error" role="alert">{{ authMessage }}</p>
        <button class="register-btn auth-submit" type="submit" :disabled="authSubmitting">{{ authSubmitting ? '提交中…' : (authMode === 'login' ? '登录' : '注册并登录') }}</button>
        <button type="button" class="auth-switch" :disabled="authSubmitting" @click="openAuth(authMode === 'login' ? 'register' : 'login')">{{ authMode === 'login' ? '还没有账号？注册' : '已有账号？登录' }}</button>
      </form>
    </div>
  </div>
</template>


