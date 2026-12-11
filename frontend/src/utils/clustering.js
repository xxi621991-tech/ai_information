// 整理事件合并预览的展示数据，判断当前预览何时允许应用并将错误转成页面提示。
export function eventCoverage(event) {
  const articleCount = Number.isInteger(event?.articleCount) && event.articleCount >= 0
    ? event.articleCount : Array.isArray(event?.articles) ? event.articles.length : '—'
  const sourceCount = Number.isInteger(event?.sources) && event.sources >= 0 ? event.sources : '—'
  return articleCount + '篇报道 · ' + sourceCount + '个来源'
}

export function mergeGroups(run) {
  if (!Array.isArray(run?.groups)) return []
  return run.groups.filter((group) => {
    if (!Array.isArray(group?.articles)) return false
    const eventIds = new Set(group.articles.map((article) => article?.currentEventId ?? article?.eventId).filter((id) => id !== null && id !== undefined).map(String))
    return eventIds.size > 1
  })
}

export function canApplyPreview(run) {
  return Boolean(run?.id && run.dryRun === true && run.status === 'SUCCESS' &&
    typeof run.snapshotHash === 'string' && run.snapshotHash.trim() && mergeGroups(run).length > 0)
}

export function clusteringErrorMessage(status, message = '') {
  if (status === 401) return '登录已过期，请重新登录后再进行事件聚合。'
  if (status === 403) return '当前账号没有事件聚合权限，请使用管理员账号。'
  if (status === 409) return /过期|变化|变动|stale|snapshot/i.test(message)
    ? '资讯已变化，本次预览已过期，请重新预览。' : '后台已有任务正在运行，请稍后重新预览。'
  if (/model.*(missing|not found|unavailable)|no such file|模型.*(不存在|未配置|缺失|找不到)|MODEL_NOT_FOUND/i.test(message)) {
    return '语义聚合模型暂不可用，请准备模型后重试。'
  }
  if (status === 408 || status === 504 || /timeout|timed out|超时/i.test(message)) return '事件聚合等待超时，请稍后重新预览并查看任务状态。'
  return /[\u3400-\u9fff]/.test(message) ? message.slice(0, 300) : '事件聚合失败，请稍后重试。'
}


