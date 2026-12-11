<script setup>
// 后台任务页，把采集、精确去重、语义聚类和结构化提取的日志整理在同一列表中。
import { computed, onMounted, onBeforeUnmount, ref } from 'vue'
import ClusteringPanel from '../../components/ClusteringPanel.vue'
import { apiRequest, currentToken } from '../../state/session'
import { adminError, extractionEventId, taskEndpoint, taskType, taskLabels, statusLabel, isRunning } from '../../utils/admin'
import { formatDateTime } from '../../utils/news'
const tasks=ref([]), sources=ref([]), loading=ref(false), busy=ref(false), error=ref(''), notice=ref('')
const type=ref(''), status=ref(''), sourceId=ref(''), limit=ref(4), selected=ref(null), detail=ref(null), detailLoading=ref(false), clusterMode=ref(null)
const extractionId=ref(''), forceExtraction=ref(true)
let controller, detailController, actionController, timer, version=0, detailVersion=0, actionVersion=0, disposed=false, pollStarted=Date.now()
const visibleTasks=computed(()=>tasks.value.filter(task=>(!type.value||task.type===type.value)&&(!status.value||task.status===status.value)))
const backgroundBusy=computed(()=>tasks.value.some(task=>isRunning(task.status)))
const launchDisabled=computed(()=>loading.value||busy.value||backgroundBusy.value||!!clusterMode.value)
function executionLabel(task) {
  if(task.type==='COLLECTION') {
    const source = sources.value.find(source=>source.id===task.sourceId)?.name || '全部来源'
    const trigger = task.triggerType === 'SCHEDULED' ? '自动采集' : task.triggerType === 'MANUAL' ? '手动采集' : ''
    return trigger ? `${trigger} · ${source}` : source
  }
  if(task.type==='EXTRACTION') return `${task.eventId ? '事件 #'+task.eventId : '全部文章'} · ${task.force?'重建':'增量'}`
  return task.dryRun?'预览':'应用'
}
// 任务的类型决定查询详情的接口。
// 只在用户仍选中这条记录时显示返回结果。
async function readDetail(task) {
  if(disposed) return
  if(selected.value?.key!==task.key) detail.value=null
  detailController?.abort()
  const request=new AbortController(), current=++detailVersion, token=currentToken()
  detailController=request; selected.value=task; detailLoading.value=true
  try {
    const data=await apiRequest(taskEndpoint(task.type)+task.id,{signal:request.signal})
    if(!disposed&&current===detailVersion&&token===currentToken()) detail.value={...data,type:task.type}
  } catch(cause) {
    if(cause.name!=='AbortError'&&!disposed&&current===detailVersion) error.value=adminError(cause)
  } finally { if(!disposed&&current===detailVersion) detailLoading.value=false }
}
// 同时刷新来源和各类任务列表，在后台仍工作时继续轮询，完成时停止这轮等待。
async function load(auto=false) {
  if(disposed) return
  clearTimeout(timer); controller?.abort()
  const request=new AbortController(), current=++version, token=currentToken()
  controller=request
  if(!auto) loading.value=true
  error.value=''
  try {
    const [collection,cluster,extraction,sourceRows]=await Promise.all([
      apiRequest('/api/admin/collection-runs',{signal:request.signal}),
      apiRequest('/api/admin/clustering-runs',{signal:request.signal}),
      apiRequest('/api/admin/extraction-runs',{signal:request.signal}),
      apiRequest('/api/admin/sources',{signal:request.signal}),
    ])
    if(disposed||current!==version||token!==currentToken()) return
    if(![collection,cluster,extraction,sourceRows].every(Array.isArray)) throw new Error('任务列表格式异常，请稍后重试')
    tasks.value=[
      ...collection.map(task=>({...task,type:taskType(task,true),key:'collection-'+task.id})),
      ...cluster.map(task=>({...task,type:taskType(task),key:'cluster-'+task.id})),
      ...extraction.map(task=>({...task,type:'EXTRACTION',key:'extraction-'+task.id})),
    ].sort((a,b)=>(isRunning(b.status)-isRunning(a.status))||String(b.startedAt||b.finishedAt||'').localeCompare(String(a.startedAt||a.finishedAt||''))||b.id-a.id)
    sources.value=sourceRows
    if(selected.value) {
      const latest=tasks.value.find(task=>task.key===selected.value.key)
      if(latest) await readDetail(latest)
    }
    if(!disposed&&current===version&&token===currentToken()&&backgroundBusy.value&&Date.now()-pollStarted<900000) timer=setTimeout(()=>load(true),2000)
  } catch(cause) {
    if(cause.name!=='AbortError'&&!disposed&&current===version) error.value=adminError(cause)
  } finally { if(!disposed&&current===version) loading.value=false }
}
// 将表单内容交给对应任务接口。
// 接口返回的是任务受理信息，完成结果要从后台日志中读取。
async function submitTask(taskType, body, message) {
  if(launchDisabled.value) return
  actionController?.abort()
  const request=new AbortController(), current=++actionVersion, token=currentToken()
  actionController=request; busy.value=true; error.value=''; notice.value=''; pollStarted=Date.now()
  try {
    const run=await apiRequest(taskEndpoint(taskType).slice(0,-1),{method:'POST',body:JSON.stringify(body),signal:request.signal})
    if(disposed||current!==actionVersion||token!==currentToken()) return
    notice.value=message
    const task={...run,type:taskType,key:(taskType==='COLLECTION'?'collection-':'extraction-')+run.id}
    await load()
    if(disposed||current!==actionVersion||token!==currentToken()) return
    await readDetail(task)
  } catch(cause) {
    if(cause.name!=='AbortError'&&!disposed&&current===actionVersion) error.value=adminError(cause)
  } finally { if(!disposed&&current===actionVersion) busy.value=false }
}
function collect() {
  return submitTask('COLLECTION',{...(sourceId.value?{sourceId:sourceId.value}:{}),limit:Number(limit.value)},'采集任务已提交，可在下方查看进度与日志。')
}
function extract() {
  try {
    const eventId=extractionEventId(extractionId.value)
    return submitTask('EXTRACTION',{...(eventId?{eventId}:{}),force:forceExtraction.value},'结构化提取任务已提交，可在下方查看字段提取进度。')
  } catch(cause) { error.value=cause.message }
}
function open(mode) { if(!launchDisabled.value) clusterMode.value=mode }
function closePanel() { clusterMode.value=null; pollStarted=Date.now(); load() }
onMounted(()=>load())
onBeforeUnmount(()=>{
  disposed=true; version++; detailVersion++; actionVersion++
  controller?.abort(); detailController?.abort(); actionController?.abort(); clearTimeout(timer)
})
</script>

<template>
  <section>
    <div class="admin-page-heading"><div><p class="admin-eyebrow">任务中心</p><h1>任务与日志</h1><p>采集更新资讯；去重与聚类先预览后应用，结构化提取整理来源字段，不改变事件归属。</p></div><button class="login-btn" :disabled="loading" @click="pollStarted=Date.now();load()">刷新任务</button></div>
    <div class="admin-card task-launcher">
      <form class="admin-filter-bar" @submit.prevent="collect">
        <label>采集来源<select v-model="sourceId"><option value="">全部启用来源</option><option v-for="source in sources" :key="source.id" :value="source.id" :disabled="!source.enabled">{{source.name}}{{source.enabled?'':'（已停用）'}}</option></select></label>
        <label>每来源条数<input v-model="limit" type="number" min="1" max="20" required /></label>
        <button class="register-btn" :disabled="launchDisabled">{{busy?'提交中…':'开始采集'}}</button>
      </form>
      <div class="task-maintenance"><div><strong>整理已有资讯</strong><p>精确去重不使用语义模型；语义聚类可识别不同措辞的同事件报道。</p></div><button class="login-btn" :disabled="launchDisabled" @click="open('EXACT')">精确去重</button><button class="login-btn" :disabled="launchDisabled" @click="open('SEMANTIC')">语义聚类</button></div>
      <form class="task-extraction-launcher" @submit.prevent="extract">
        <div><strong>结构化信息</strong><p>从来源文章提取机构、产品、日期与关键原句，未明确的字段留空。</p></div>
        <label>事件 ID（选填）<input v-model="extractionId" type="number" min="1" step="1" placeholder="留空处理全部文章" /></label>
        <label class="task-force-check"><input v-model="forceExtraction" type="checkbox" />重建已提取内容</label>
        <button class="login-btn" :disabled="launchDisabled">{{busy?'提交中…':'结构化提取'}}</button>
      </form>
      <p v-if="backgroundBusy" class="admin-description" role="status">后台任务正在执行，完成后可继续触发其它任务。</p>
    </div>
    <p v-if="error" class="admin-error" role="alert">{{error}}</p><p v-if="notice" class="admin-success" role="status">{{notice}}</p>
    <div class="admin-task-filter"><h2>最近任务</h2><span>采集、整理与提取各显示最近50条</span><label>任务类型<select v-model="type"><option value="">全部类型</option><option value="COLLECTION">采集</option><option value="EXACT">精确去重</option><option value="SEMANTIC">语义聚类</option><option value="EXTRACTION">结构化提取</option></select></label><label>任务状态<select v-model="status"><option value="">全部状态</option><option value="QUEUED">等待执行</option><option value="RUNNING">执行中</option><option value="SUCCESS">成功</option><option value="PARTIAL">部分成功</option><option value="FAILED">失败</option><option value="SKIPPED">已跳过</option></select></label></div>
    <p id="tasks-scroll-hint" class="table-scroll-hint">表格内容较宽时，可左右滑动查看；键盘可聚焦表格区域后使用方向键。</p><div class="admin-card admin-table-wrap" role="region" tabindex="0" aria-label="任务列表，可横向滚动" aria-describedby="tasks-scroll-hint" :aria-busy="loading"><table class="admin-table"><thead><tr><th>任务</th><th>执行方式</th><th>状态</th><th>开始时间</th><th>操作</th></tr></thead><tbody><tr v-for="task in visibleTasks" :key="task.key"><td>{{taskLabels[task.type]}} #{{task.id}}</td><td>{{executionLabel(task)}}</td><td><span :class="['admin-badge',task.status==='FAILED'?'negative':task.status==='SUCCESS'?'positive':'muted']">{{statusLabel(task.status)}}</span></td><td>{{formatDateTime(task.startedAt)||'等待开始'}}</td><td><button class="admin-text-btn" @click="readDetail(task)">查看日志</button></td></tr><tr v-if="!visibleTasks.length"><td colspan="5" class="admin-table-empty">{{loading?'正在读取任务…':'暂无匹配任务'}}</td></tr></tbody></table></div>
    <section v-if="selected" class="admin-card task-detail" :aria-busy="detailLoading">
      <div class="source-card-heading"><h2>{{taskLabels[selected.type]}} #{{selected.id}} · 任务详情</h2><button class="login-btn" :disabled="detailLoading" @click="readDetail(selected)">刷新详情</button></div>
      <p v-if="detailLoading&&!detail" class="admin-loading">正在读取日志…</p>
      <template v-else-if="detail">
        <dl class="admin-small-details task-statistics">
          <div><dt>状态</dt><dd>{{statusLabel(detail.status)}}</dd></div><div><dt>开始时间</dt><dd>{{formatDateTime(detail.startedAt)||'等待开始'}}</dd></div><div><dt>结束时间</dt><dd>{{formatDateTime(detail.finishedAt)||'—'}}</dd></div>
          <template v-if="selected.type==='COLLECTION'"><div><dt>执行方式</dt><dd>{{executionLabel(detail)}}</dd></div><div><dt>读取条数</dt><dd>{{detail.fetchedCount??0}}</dd></div><div><dt>新增文章</dt><dd>{{detail.insertedCount??0}}</dd></div><div><dt>已存在</dt><dd>{{detail.skippedCount??0}}</dd></div><div><dt>错误数</dt><dd>{{detail.errorCount??0}}</dd></div></template>
          <template v-else-if="selected.type==='EXTRACTION'"><div><dt>范围文章</dt><dd>{{detail.articleCount??'—'}}</dd></div><div><dt>已处理</dt><dd>{{detail.processedCount??0}}</dd></div><div><dt>未变化跳过</dt><dd>{{detail.skippedCount??0}}</dd></div><div><dt>提取到字段</dt><dd>{{detail.extractedCount??0}}</dd></div><div><dt>未识别到字段</dt><dd>{{detail.emptyCount??0}}</dd></div><div><dt>仅处理正文前段</dt><dd>{{detail.truncatedCount??0}}</dd></div></template>
          <template v-else><div><dt>扫描文章</dt><dd>{{detail.articleCount??'—'}}</dd></div><div><dt>当前事件</dt><dd>{{detail.currentEventCount??'—'}}</dd></div><div><dt>预计事件</dt><dd>{{detail.projectedEventCount??detail.groupCount??'—'}}</dd></div><div><dt>减少事件</dt><dd>{{detail.mergeCount??'—'}}</dd></div></template>
        </dl>
        <h3>执行记录</h3><pre class="task-log">{{detail.messages||detail.message||'暂无执行日志'}}</pre>
        <details v-if="detail.groups?.length"><summary>查看分组与判定说明</summary><div v-for="group in detail.groups" :key="group.representativeArticleId" class="task-group"><strong>事件 #{{group.canonicalEventId}}</strong><ul><li v-for="article in group.articles" :key="article.articleId??article.id">{{article.title}} · {{article.sourceName}}</li></ul><p v-if="group.reviewRequired" class="admin-error">需要复核：{{group.reviewReasons?.join('；')}}</p></div><ul class="task-decisions"><li v-for="decision in detail.decisions||[]" :key="decision.articleId">文章 #{{decision.articleId}}：{{decision.reason}}<span v-if="decision.score>0">（{{decision.score}}）</span></li></ul></details>
      </template>
    </section>
    <ClusteringPanel v-if="clusterMode" :mode="clusterMode" :request="apiRequest" @close="closePanel" @applied="load()" @auth-expired="clusterMode=null"/>
  </section>
</template>
