// 把后端结构化信息整理成详情页可展示的数据，保留证据对应的来源与位置。
import { safeHttpUrl } from './news.js'

const modalities = new Set(['REPORTED', 'PLANNED', 'NEGATED', 'UNCERTAIN', 'COMPARISON'])
const freshStates = new Set(['READY', 'PARTIAL', 'EMPTY'])
const articleStates = new Set(['EXTRACTED', 'EMPTY', 'PENDING', 'STALE', 'FAILED'])
const eventTypes = {
  MODEL_RELEASE:'模型发布', OPEN_SOURCE:'开源发布', PAPER:'论文研究', PARTNERSHIP:'合作',
  FUNDING:'融资', ACQUISITION:'收购', PRICING:'价格调整', SECURITY:'安全事件',
  CONFERENCE:'会议活动', OTHER:'其他事件',
}
export const structureGroups = [
  { key:'organizations', label:'文中提及机构' }, { key:'products', label:'模型与产品' },
  { key:'eventTypes', label:'事件类型' }, { key:'eventTimes', label:'原文明示日期' },
  { key:'keyFacts', label:'关键原句' },
]
export function modalityLabel(value) {
  return ({ REPORTED:'原文陈述', PLANNED:'计划', NEGATED:'否认', UNCERTAIN:'推测或未确定', COMPARISON:'对比提及' })[value] || '待核对'
}
export function sourceStateLabel(value) {
  return ({ EXTRACTED:'已提取', EMPTY:'未识别到明确字段', PENDING:'尚未提取', STALE:'内容更新，待重新提取', FAILED:'提取未完成' })[value] || '尚未提取'
}
export function structureNotice(value) {
  switch (value?.status) {
    case 'READY': return '以下信息摘录自来源文章，可展开核对原句。文中提及不代表所属关系或独立事实核实。'
    case 'PARTIAL': return '目前仅展示已完成且仍有效的来源信息，部分文章尚待提取或已更新。'
    case 'STALE': return '来源内容已更新，旧提取结果已隐藏，等待重新提取。'
    case 'EMPTY': return '已检查当前来源，未识别到可明确提取的字段，请以原文为准。'
    case 'FAILED': return '结构化提取尚未完成，请继续阅读来源原文。'
    default: return '当前来源尚未完成结构化提取，可先阅读原文。'
  }
}
export function displayClaim(entry, group) {
  if (group === 'eventTypes') return eventTypes[entry.value] || '待核对事件'
  if (group === 'eventTimes') return entry.normalizedValue || entry.value
  return entry.value
}
export function evidenceFieldLabel(field) { return ({title:'标题', summary:'摘要', content:'正文'})[field] || '来源文章' }
function positiveId(value) { return Number.isSafeInteger(value) && value > 0 ? value : null }
function text(value, maximum=1000) { return typeof value === 'string' && value.trim() && value.length <= maximum ? value : '' }
function validDate(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) return false
  const date = new Date(value + 'T00:00:00Z')
  return !Number.isNaN(date.getTime()) && date.toISOString().slice(0,10) === value
}

// Only already-validated date claims enter this display grouping. Each source keeps
// its original wording, so normalization never substitutes one source's surface for another.
function groupDateDisplay(entries) {
  const dates=new Map()
  for(const entry of entries) {
    const key=entry.normalizedValue+':'+entry.modality
    let date=dates.get(key)
    if(!date) {
      date={...entry,evidence:[],relatedClaims:[]}
      dates.set(key,date)
    }
    date.relatedClaims.push(entry)
    date.evidence.push(...entry.evidence.map(item=>({...item,mention:entry.value})))
  }
  return [...dates.values()].map(date=>({...date,evidence:[...new Map(date.evidence.map(item=>[
    `${item.articleId}:${item.field}:${item.start}:${item.end}:${item.mention}`,item,
  ])).values()]}))
}

// Evidence offsets count Unicode code points, not UTF-16 JavaScript string units.
// A quote is only actionable when it belongs to a current article and matches its raw text.
export function prepareStructure(structure, articles = []) {
  const members = new Map((Array.isArray(articles) ? articles : []).filter(a=>positiveId(a?.id)).map(a=>[a.id,a]))
  const pointCache = new Map()
  function evidence(raw, modality) {
    const article = members.get(positiveId(raw?.articleId))
    if (!article || !['title','summary','content'].includes(raw.field) || !Number.isSafeInteger(raw.start) ||
        !Number.isSafeInteger(raw.end) || raw.start < 0 || raw.end <= raw.start || !text(raw.quote, 5000)) return null
    const cacheKey = article.id + ':' + raw.field
    if (!pointCache.has(cacheKey)) pointCache.set(cacheKey, Array.from(typeof article[raw.field] === 'string' ? article[raw.field] : ''))
    const points = pointCache.get(cacheKey)
    if (raw.end > points.length || points.slice(raw.start,raw.end).join('') !== raw.quote) return null
    if (raw.modality !== undefined && raw.modality !== modality) return null
    const kind = modality
    return { articleId:article.id, articleTitle:article.title || '来源文章', sourceName:article.sourceName || '来源未提供',
      url:safeHttpUrl(article.url), field:raw.field, start:raw.start, end:raw.end, quote:raw.quote, modality:kind }
  }
  function fields(value, group) {
    if (!Array.isArray(value)) return []
    return value.flatMap(raw=>{
      if (!text(raw?.value) || !modalities.has(raw.modality) || !Array.isArray(raw.evidence)) return []
      if (group === 'eventTypes' && !Object.hasOwn(eventTypes,raw.value)) return []
      if (group === 'eventTimes' && !validDate(raw.normalizedValue)) return []
      const matches = raw.evidence.map(item=>evidence(item,raw.modality)).filter(Boolean)
        .filter(item=>group === 'eventTypes' || (group === 'keyFacts' ? item.quote === raw.value : item.quote.includes(raw.value)))
      if (!matches.length) return []
      const unique = [...new Map(matches.map(item=>[`${item.articleId}:${item.field}:${item.start}:${item.end}`,item])).values()]
      const attributes = raw.attributes && typeof raw.attributes === 'object' ? {
        family:text(raw.attributes.family,100) || null,
        version:text(raw.attributes.version,100) && raw.value.normalize('NFKC').toLowerCase().includes(raw.attributes.version.normalize('NFKC').toLowerCase()) ? raw.attributes.version : null,
        variant:text(raw.attributes.variant,100) && raw.value.normalize('NFKC').toLowerCase().includes(raw.attributes.variant.normalize('NFKC').toLowerCase()) ? raw.attributes.variant : null,
      } : null
      return [{ value:raw.value, normalizedValue:text(raw.normalizedValue,500) || null, modality:raw.modality, attributes,
        evidence:unique }]
    })
  }
  const show = freshStates.has(structure?.status)
  const groups = structureGroups.map(group=>({ ...group, entries:show ? fields(structure?.[group.key],group.key) : [] }))
  const dateGroup = groups.find(group=>group.key === 'eventTimes')
  dateGroup.entries = groupDateDisplay(dateGroup.entries)
  const typeGroup = groups.find(group=>group.key === 'eventTypes')
  typeGroup.entries = typeGroup.entries.filter(item=>['REPORTED','PLANNED'].includes(item.modality))
  const articleResults = Array.isArray(structure?.articleResults) ? structure.articleResults : []
  const sources = articleResults.filter(result=>members.has(positiveId(result?.articleId))).map(result=>{
    const article = members.get(result.articleId)
    const state = articleStates.has(result.status) ? result.status : 'PENDING'
    const caveats = show && ['EXTRACTED','EMPTY'].includes(state) ? fields(result.eventTypes,'eventTypes')
      .filter(item=>!['REPORTED','PLANNED'].includes(item.modality) && item.evidence.every(match=>match.articleId===article.id)) : []
    return { articleId:article.id, title:article.title || '来源文章', sourceName:article.sourceName || '来源未提供',
      status:state, truncated:result.truncated === true, summaryOnly:article.contentStatus === 'summary_only',
      warnings:['EXTRACTED','EMPTY'].includes(state) && Array.isArray(result.warnings) ? [...new Set(result.warnings.filter(w=>text(w,1000)))] : [], caveats }
  })
  return { groups, sources, hasFields:groups.some(group=>group.entries.length),
    truncated:structure?.truncated === true || sources.some(source=>source.truncated),
    summaryOnly:[...members.values()].some(article=>article.contentStatus === 'summary_only'),
    warnings:Array.isArray(structure?.warnings) ? [...new Set(structure.warnings.filter(w=>text(w,1000)))] : [] }
}
