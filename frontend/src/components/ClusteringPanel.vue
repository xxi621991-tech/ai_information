<script setup>
// 管理后台的聚类弹窗。
// 打开时计算预览，确认时提交同一个预览方案并跟踪处理结果。
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { canApplyPreview, clusteringErrorMessage, mergeGroups } from '../utils/clustering'
import { useDialog } from '../composables/useDialog'

const props = defineProps({ request: { type: Function, required: true }, mode: { type: String, default: 'SEMANTIC' } })
const exact = computed(() => props.mode === 'EXACT')
const panelTitle = computed(() => exact.value ? '精确去重' : '聚合事件')
const emit = defineEmits(['close', 'applied', 'auth-expired'])
const panelElement = ref(null)
const {onDialogKeydown}=useDialog(panelElement,ref(true),()=>emit('close'))
const preview = ref(null)
const activeRun = ref(null)
const busy = ref(false)
const operation = ref('preview')
const message = ref('')
const error = ref('')
const permissionLost = ref(false)
const applied = ref(false)
const proposedGroups = computed(() => mergeGroups(preview.value))
const canApply = computed(() => !busy.value && !permissionLost.value && canApplyPreview(preview.value))
let requestController
let pollTimer
let disposed = false
let version = 0
let deadline = 0

function stopWatching() {
  version += 1
  requestController?.abort()
  clearTimeout(pollTimer)
}
onBeforeUnmount(() => {
  disposed = true
  stopWatching()
})

async function request(url, options = {}) {
  requestController?.abort()
  const controller = new AbortController()
  requestController = controller
  let timedOut = false
  const timer = setTimeout(() => { timedOut = true; controller.abort() }, 20000)
  try {
    return await props.request(url, { ...options, signal: controller.signal })
  } catch (cause) {
    if (timedOut) {
      const timeout = new Error('请求超时')
      timeout.status = 408
      throw timeout
    }
    throw cause
  } finally { clearTimeout(timer) }
}

function fail(cause) {
  if (operation.value === 'apply') preview.value = null
  busy.value = false
  error.value = clusteringErrorMessage(cause.status, cause.message)
  if (cause.status === 401 || cause.status === 403) {
    permissionLost.value = true
    preview.value = null
    if (cause.status === 401) emit('auth-expired')
  }
  if (cause.status === 409) preview.value = null
}
function handleRun(run, taskVersion) {
  if (disposed || taskVersion !== version) return
  activeRun.value = run
  if (run.status === 'SUCCESS') {
    busy.value = false
    if (operation.value === 'preview') {
      if (run.dryRun !== true || !Array.isArray(run.groups) || !run.snapshotHash) {
        preview.value = null
        error.value = '本次预览信息不完整，请重新预览。'
        return
      }
      preview.value = run
      message.value = proposedGroups.value.length ? '预览已完成，请检查下方报道后决定是否应用。' : '预览已完成，目前没有需要合并的事件。'
    } else {
      applied.value = true
      preview.value = null
      message.value = '事件聚合已完成，信息流已刷新。'
      emit('applied')
    }
    return
  }
  if (run.status === 'FAILED') {
    fail({ message: run.message || '事件聚合失败，请稍后重试。' })
    return
  }
  if (!['QUEUED', 'RUNNING'].includes(run.status)) {
    fail({ message: '暂时无法确认任务状态，请稍后重新预览。' })
    return
  }
  if (!run.id || Date.now() >= deadline) {
    fail({ status: 408, message: '聚合等待超时' })
    return
  }
  message.value = operation.value === 'preview' ? '正在生成聚合预览，不会修改现有事件…' : '正在应用聚合结果…'
  pollTimer = setTimeout(() => pollRun(run.id, taskVersion), 1500)
}
// 用任务编号刷新后台状态。
// 弹窗关闭或换了任务时，用版本标记拒绝旧结果。
async function pollRun(id, taskVersion) {
  if (disposed || taskVersion !== version) return
  try {
    const run = await request('/api/admin/clustering-runs/' + encodeURIComponent(id))
    handleRun(run, taskVersion)
  } catch (cause) {
    if (!disposed && taskVersion === version && cause.name !== 'AbortError') fail(cause)
  }
}

// 先请求计算计划，后端会返回分组和合并依据供管理员检查。
async function startPreview() {
  if (busy.value || permissionLost.value) return
  stopWatching()
  const taskVersion = version
  operation.value = 'preview'
  busy.value = true
  preview.value = null
  applied.value = false
  activeRun.value = null
  error.value = ''
  message.value = '正在生成聚合预览，不会修改现有事件…'
  deadline = Date.now() + 360000
  try {
    const run = await request('/api/admin/clustering-runs', { method: 'POST', body: JSON.stringify({ dryRun: true, mode: props.mode }) })
    handleRun(run, taskVersion)
  } catch (cause) {
    if (!disposed && taskVersion === version && cause.name !== 'AbortError') fail(cause)
  }
}
// 只有预览成功且确有可合并事件时才允许提交。
// 服务器最后再核对预览是否仍有效。
async function applyPreview() {
  if (!canApply.value) return
  const previewRunId = preview.value.id
  stopWatching()
  const taskVersion = version
  operation.value = 'apply'
  busy.value = true
  error.value = ''
  message.value = '正在应用聚合结果…'
  deadline = Date.now() + 360000
  try {
    const run = await request('/api/admin/clustering-runs', {
      method: 'POST', body: JSON.stringify({ dryRun: false, previewRunId, mode: props.mode }),
    })
    handleRun(run, taskVersion)
  } catch (cause) {
    if (!disposed && taskVersion === version && cause.name !== 'AbortError') fail(cause)
  }
}
function contextMessage(value) { return exact.value ? value.replaceAll('事件聚合', '精确去重').replaceAll('聚合预览', '去重预览').replaceAll('聚合结果', '去重结果') : value }
function groupTitle(group) {
  return group.articles.find((article) => (article.articleId ?? article.id) === group.representativeArticleId)?.title || group.articles[0]?.title || '待合并报道'
}
onMounted(() => { startPreview() })
</script>

<template>
  <div class="auth-backdrop clustering-backdrop" @click.self="emit('close')" @keydown="onDialogKeydown">
    <section ref="panelElement" class="clustering-panel" role="dialog" aria-modal="true" aria-labelledby="clustering-title" :aria-busy="busy" tabindex="-1">
      <button class="auth-close dialog-close" type="button" aria-label="关闭聚合预览" @click="emit('close')">×</button>
      <div class="clustering-header">
        <div><h2 id="clustering-title">{{ panelTitle }}</h2><p>{{ exact ? '检查标题、摘要或正文一致的重复报道，不使用语义模型。' : '先预览同一事件的相关报道，检查后再应用。' }}预览不会修改现有数据。</p></div>

      </div>
      <p v-if="message" class="clustering-status" role="status">{{ contextMessage(message) }}</p>
      <p v-if="error" class="clustering-error" role="alert">{{ contextMessage(error) }}</p>
      <template v-if="preview">
        <dl class="clustering-stats">
          <div><dt>扫描报道</dt><dd>{{ preview.articlesScanned ?? preview.articleCount ?? '—' }}</dd></div>
          <div><dt>当前事件</dt><dd>{{ preview.currentEventCount ?? '—' }}</dd></div>
          <div><dt>预计事件</dt><dd>{{ preview.projectedEventCount ?? preview.groupCount ?? '—' }}</dd></div>
          <div><dt>建议合并</dt><dd>{{ proposedGroups.length }} 组</dd></div>
        </dl>
        <div v-if="proposedGroups.length" class="clustering-groups">
          <section v-for="(group, index) in proposedGroups" :key="group.representativeArticleId ?? index" class="clustering-group">
            <h3>{{ groupTitle(group) }}</h3><p class="clustering-group-hint">以下报道将归入同一事件，原文与来源保留。</p>
            <ul><li v-for="article in group.articles" :key="article.articleId ?? article.id"><span>{{ article.title }}</span><small>{{ article.sourceName || '来源未提供' }}</small></li></ul>
          </section>
        </div>
        <p v-else class="clustering-empty">没有可合并的事件，现有信息流将保持不变。</p>
      </template>
      <div class="clustering-actions">
        <button class="login-btn" type="button" @click="emit('close')">关闭</button>
        <button v-if="!permissionLost" class="login-btn" type="button" :disabled="busy" @click="startPreview">{{ busy && operation === 'preview' ? '预览中…' : applied ? '再次预览' : '重新预览' }}</button>
        <button v-if="canApply" class="register-btn" type="button" @click="applyPreview">{{ exact ? '应用去重' : '应用聚合' }}</button>
        <button v-else-if="busy && operation === 'apply'" class="register-btn" type="button" disabled>应用中…</button>
      </div>
    </section>
  </div>
</template>



