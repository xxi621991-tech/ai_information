// 后台界面共用的分页、任务状态和错误显示转换，减少各页面对接口格式的重复判断。
export function pageData(payload) {
  if (!payload || !Array.isArray(payload.items) || !Number.isInteger(payload.total) || payload.total < 0) throw new Error('列表数据格式异常')
  return { items: payload.items, total: payload.total }
}
export function pageCount(total, size) { return Math.max(1, Math.ceil(Math.max(0, total) / Math.max(1, size))) }
// 拼接查询时省略空条件。
// false 等有效筛选值仍须保留。
export function buildQuery(values) {
  const query = new URLSearchParams()
  for (const [key, value] of Object.entries(values)) if (value !== null && value !== undefined && String(value).trim() !== '') query.set(key, String(value).trim())
  return query.toString()
}
export function taskType(run, collection = false) { return collection ? 'COLLECTION' : run.mode === 'EXACT' ? 'EXACT' : 'SEMANTIC' }
export const taskLabels = { COLLECTION: '采集', EXACT: '精确去重', SEMANTIC: '语义聚类', EXTRACTION: '结构化提取' }
export function taskEndpoint(type) {
  if (type === 'COLLECTION') return '/api/admin/collection-runs/'
  if (type === 'EXTRACTION') return '/api/admin/extraction-runs/'
  if (type === 'EXACT' || type === 'SEMANTIC') return '/api/admin/clustering-runs/'
  throw new Error('未知任务类型')
}
export function extractionEventId(value) {
  if (value === '' || value === null || value === undefined) return null
  const id = Number(value)
  if (!Number.isSafeInteger(id) || id <= 0) throw new Error('事件 ID 需为正整数')
  return id
}
export function statusLabel(status) { return ({ QUEUED:'等待执行', RUNNING:'执行中', SUCCESS:'成功', PARTIAL:'部分成功', FAILED:'失败', SKIPPED:'已跳过', success:'成功', partial:'部分成功', failed:'失败' })[status] || status || '尚未采集' }
export function isRunning(status) { return status === 'QUEUED' || status === 'RUNNING' }
export function adminError(error) {
  if (error?.status === 401) return '登录已失效或账号已停用，请重新登录。'
  if (error?.status === 403) return '当前账号没有执行此操作的权限。'
  if (error?.status === 409) return error.message || '后台任务正在运行或数据已变化，请刷新后重试。'
  return error?.message || '操作失败，请稍后重试。'
}
