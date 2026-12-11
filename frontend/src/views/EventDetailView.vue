<script setup>
// 事件详情页。
// 一次请求获取事件与所有报道，页面用选中的报道显示正文和原文入口。
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import AppIcon from '../components/AppIcon.vue'
import ArticleCover from '../components/ArticleCover.vue'
import EventStructure from '../components/EventStructure.vue'
import { eventCoverage } from '../utils/clustering'
import { articleTime, safeHttpUrl } from '../utils/news'

const route = useRoute()
const event = ref(null)
const selectedArticleId = ref(null)
const readerElement = ref(null)
const loading = ref(true)
const error = ref('')
let controller
let requestVersion = 0
const articles = computed(() => Array.isArray(event.value?.articles) ? event.value.articles : [])
// 从事件的报道中选出用户当前看的那一篇，未主动选择时用第一篇作为默认。
const selectedArticle = computed(() => articles.value.find((article) => article.id === selectedArticleId.value) || articles.value[0] || null)
const paragraphs = computed(() => (selectedArticle.value?.content || selectedArticle.value?.summary || '').split(/\n\s*\n|\n/).map((paragraph) => paragraph.trim()).filter(Boolean))
const originalUrl = computed(() => safeHttpUrl(selectedArticle.value?.url))
const summaryOnly = computed(() => selectedArticle.value?.contentStatus !== 'full')

// 点击证据对应来源时，切换到该报道并定位阅读区域，读者能继续查看原文。
async function selectEvidenceSource(articleId) {
  if (!articles.value.some(article => article.id === articleId)) return
  const version = requestVersion
  selectedArticleId.value = articleId
  await nextTick()
  if (version === requestVersion && articles.value.some(article => article.id === articleId)) readerElement.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

// 路由里的事件编号决定加载目标。
// 编号变化时取消旧请求，避免两篇详情交叉显示。
async function loadEvent() {
  controller?.abort()
  controller = new AbortController()
  const currentController = controller
  const version = ++requestVersion
  loading.value = true
  error.value = ''
  event.value = null
  try {
    const response = await fetch('/api/events/' + encodeURIComponent(route.params.id), { signal: currentController.signal })
    const payload = await response.json()
    if (!response.ok) throw new Error(response.status === 404 ? '该事件不存在或已移除' : payload.message || '事件详情暂时无法加载')
    if (version !== requestVersion) return
    event.value = payload
    selectedArticleId.value = Array.isArray(payload.articles) ? payload.articles[0]?.id ?? null : null
  } catch (cause) {
    if (cause.name !== 'AbortError' && version === requestVersion) error.value = cause.message || '事件加载失败'
  } finally {
    if (version === requestVersion) loading.value = false
  }
}
watch(() => route.params.id, loadEvent, { immediate: true })
onBeforeUnmount(() => { requestVersion += 1; controller?.abort() })
</script>

<template>
  <div class="app-shell detail-page">
    <header class="topbar">
      <RouterLink to="/" class="brand brand-link" aria-label="AI事件聚合首页"><span class="brand-mark" aria-hidden="true"><span /><span /><span /></span><span>AI事件聚合</span></RouterLink>
      <div class="top-actions"><RouterLink to="/" class="login-btn return-link">返回事件流</RouterLink></div>
    </header>
    <main class="detail-body" :aria-busy="loading">
      <div v-if="loading" class="empty-state"><span aria-hidden="true">◷</span><strong>正在加载事件</strong><p>正在读取事件详情。</p></div>
      <div v-else-if="error" class="empty-state" role="alert"><strong>事件加载失败</strong><p>{{ error }}</p><button class="detail-btn" @click="loadEvent">重试</button><RouterLink to="/" class="text-link">返回首页</RouterLink></div>
      <article v-else-if="event" class="detail-card">
        <div class="detail-heading">
          <span :class="['tag', 'tag-' + event.category]">{{ event.categoryLabel }}</span>
          <h1>{{ event.title }}</h1>
          <div class="detail-meta">{{ articleTime(event) }} · {{ eventCoverage(event) }}</div>
        </div>
        <p v-if="event.summary" class="detail-summary">{{ event.summary }}</p>
        <EventStructure :structure="event.structure" :articles="articles" @select-source="selectEvidenceSource" />
        <section class="source-list">
          <h2>来源文章</h2>
          <div v-if="articles.length" class="article-source-tabs" role="group" aria-label="选择来源文章">
            <button v-for="article in articles" :key="article.id" :class="['article-source-tab', { active: selectedArticle?.id === article.id }]" :aria-pressed="selectedArticle?.id === article.id" @click="selectedArticleId = article.id">
              <span>{{ article.sourceName }}</span><small>{{ article.title }}</small>
            </button>
          </div>
          <p v-else class="source-hint">该事件暂无可阅读的来源文章。</p>
        </section>
        <section v-if="selectedArticle" ref="readerElement" class="article-reader" :aria-label="selectedArticle.title">
          <div class="reader-heading">
            <div><h2>{{ selectedArticle.title }}</h2><p class="reader-meta">{{ selectedArticle.sourceName }}<span v-if="selectedArticle.author"> · {{ selectedArticle.author }}</span> · {{ articleTime(selectedArticle) }}</p></div>
            <a v-if="originalUrl" class="detail-btn original-link icon-label" :href="originalUrl" target="_blank" rel="noopener noreferrer">查看原文<AppIcon name="export" /></a>
          </div>
          <ArticleCover :src="selectedArticle.coverImageUrl || ''" :alt="selectedArticle.title + '的文章配图'" large />
          <p v-if="summaryOnly" class="content-status">仅获取摘要，可查看原文。</p>
          <div v-if="paragraphs.length" class="article-text"><p v-for="(paragraph, index) in paragraphs" :key="index">{{ paragraph }}</p></div>
          <p v-else class="source-hint">暂未获取正文，请通过原文链接阅读。</p>
        </section>
      </article>
    </main>
  </div>
</template>


