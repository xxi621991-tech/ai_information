// 集中整理移动端筛选摘要和筛选项数，窄屏折叠面板时也能看见已选条件。
const dates={all:'全部时间',day:'最近24小时','three-days':'最近3天',week:'最近7天',month:'最近30天'}
export function appliedFilterSummary({category='all',categoryLabel='',source='',search='',date='all',dateFrom='',dateTo=''}={}) {
  const labels=[]
  if(category!=='all'&&categoryLabel)labels.push(categoryLabel)
  labels.push(date==='custom'&&dateFrom&&dateTo?`${dateFrom} 至 ${dateTo}`:dates[date]||'全部时间')
  labels.push(source||'全部来源')
  if(search.trim())labels.push('搜索：'+search.trim())
  return labels.join(' · ')
}
export function appliedFilterCount({category='all',source='',search='',date='all'}={}) {
  return Number(category!=='all')+Number(Boolean(source))+Number(Boolean(search.trim()))+Number(date!=='all')
}
