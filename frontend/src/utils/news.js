// 公开页面复用的链接、时间、语言与查询参数处理。
export function safeHttpUrl(value) {
  if (typeof value !== 'string' || !value.trim()) return ''
  try {
    const url = new URL(value)
    return ['http:', 'https:'].includes(url.protocol) && !url.username && !url.password ? url.href : ''
  } catch {
    return ''
  }
}

// 允许合规的外部封面和已约定的站内封面接口，其他值会走页面的无图处理。
export function safeCoverUrl(value) {
  // Only the two database-backed cover routes may use a same-origin relative URL.
  if (typeof value === 'string' && value === value.trim() &&
      /^\/api\/(articles|events)\/[1-9][0-9]*\/cover$/.test(value)) return value
  return safeHttpUrl(value)
}


function languageFromText(text) {
  if (typeof text !== 'string') return ''
  if (/[\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}]/u.test(text)) return 'und'
  if (/\p{Script=Han}/u.test(text)) return 'zh'
  if (/\p{Script=Latin}/u.test(text)) return 'en'
  return ''
}

// 通过标题与摘要的文本特征将事件粗略分到页面语言入口，供中文、英文切换使用。
export function eventLanguage({ title, summary } = {}) {
  const titleLanguage = languageFromText(title)
  // Short product names and acronyms often say little about the article language.
  if (titleLanguage === 'en' && (title.match(/\p{Script=Latin}{2,}/gu)?.length ?? 0) < 3) {
    return languageFromText(summary) || titleLanguage
  }
  return titleLanguage || languageFromText(summary) || 'und'
}

export function formatDateTime(value) {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', hour12: false,
  }).format(date)
}

export function articleTime(item) {
  const published = formatDateTime(item?.publishedAt)
  if (published) return '发布于 ' + published
  const collected = formatDateTime(item?.collectedAt)
  return collected ? '采集于 ' + collected + '（发布时间未知）' : '发布时间未知'
}

// 把已确认的筛选条件转成 URL 参数，未启用的条件省略，方便后端区分默认浏览与精确筛选。
export function buildEventQuery({ category = 'all', source = '', search = '', date = 'all', dateFrom = '', dateTo = '' } = {}) {
  const params = new URLSearchParams()
  if (category !== 'all') params.set('category', category)
  if (source.trim()) params.set('source', source.trim())
  if (search.trim()) params.set('search', search.trim())
  if (date === 'custom') {
    if (dateFrom) params.set('dateFrom', dateFrom)
    if (dateTo) params.set('dateTo', dateTo)
  } else if (date !== 'all') {
    params.set('date', date)
  }
  return params.toString()
}

export function readCurrentUser(storage) {
  try {
    const user = JSON.parse(storage.getItem('ai-event-user') || 'null')
    return user && typeof user.email === 'string' && typeof user.role === 'string' ? user : null
  } catch {
    return null
  }
}


