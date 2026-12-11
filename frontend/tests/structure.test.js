import test from 'node:test'
import assert from 'node:assert/strict'
import { prepareStructure, structureNotice, modalityLabel, displayClaim } from '../src/utils/structure.js'
import { taskEndpoint, taskLabels, extractionEventId } from '../src/utils/admin.js'
const title='🤖OpenAI计划于2027年1月14日发布GPT-4o mini。'
const article={id:1,title,summary:'',content:'',sourceName:'来源甲',url:'https://example.org/article'}
function claim(value,start,end,modality='PLANNED',extra={}) {
  return {value,normalizedValue:null,modality,evidence:[{articleId:1,field:'title',start,end,quote:Array.from(title).slice(start,end).join(''),modality}],...extra}
}
function structure(extra={}) { return {status:'READY',organizations:[],products:[],eventTypes:[],eventTimes:[],keyFacts:[],articleResults:[],...extra} }
function entries(value,key='organizations') { return prepareStructure(value,[article]).groups.find(group=>group.key===key).entries }

test('evidence uses Unicode code points including emoji and verifies exact source text',()=>{
  const correct=claim('OpenAI',1,7)
  assert.equal(entries(structure({organizations:[correct]})).length,1)
  assert.equal(entries(structure({organizations:[{...correct,evidence:[{...correct.evidence[0],start:2,end:8}]}]})).length,0)
  assert.equal(entries(structure({organizations:[{...correct,evidence:[{...correct.evidence[0],end:999}]}]})).length,0)
})

test('foreign article ids and invented quotes cannot become actionable evidence',()=>{
  const valid=claim('OpenAI',1,7)
  for(const modified of [{articleId:99},{quote:'Not in source'},{field:'url'},{start:-1},{start:1.5}]) {
    assert.equal(entries(structure({organizations:[{...valid,evidence:[{...valid.evidence[0],...modified}]}]})).length,0)
  }
  const result=entries(structure({organizations:[{...valid,evidence:[{...valid.evidence[0],url:'https://untrusted.invalid/changed',sourceName:'冒充来源'}]}]}))[0]
  assert.equal(result.evidence[0].url,article.url)
  assert.equal(result.evidence[0].sourceName,'来源甲')
  const unsafe=prepareStructure(structure({organizations:[valid]}),[{...article,url:'javascript:alert(1)'}])
  assert.equal(unsafe.groups[0].entries[0].evidence[0].url,'')
})

test('stale and failed structures never display old fields or old source caveats',()=>{
  const negative=claim('MODEL_RELEASE',0,34,'NEGATED')
  for(const status of ['STALE','PENDING','FAILED']) {
    const result=prepareStructure(structure({status,organizations:[claim('OpenAI',1,7)],articleResults:[{articleId:1,status:'EXTRACTED',eventTypes:[negative]}]}),[article])
    assert.equal(result.hasFields,false)
    assert.equal(result.sources[0].caveats.length,0)
  }
  assert.match(structureNotice({status:'STALE'}),/旧提取结果已隐藏/)
  assert.match(structureNotice({status:'EMPTY'}),/未识别/)
})

test('negative and speculative event statements are separated from reported event types',()=>{
  const negative=claim('MODEL_RELEASE',0,34,'NEGATED')
  const uncertain=claim('MODEL_RELEASE',0,34,'UNCERTAIN')
  const planned=claim('MODEL_RELEASE',0,34)
  const result=prepareStructure(structure({eventTypes:[negative,uncertain,planned],articleResults:[{articleId:1,status:'EXTRACTED',eventTypes:[negative,uncertain]}]}),[article])
  assert.deepEqual(result.groups.find(group=>group.key==='eventTypes').entries.map(item=>item.modality),['PLANNED'])
  assert.deepEqual(result.sources[0].caveats.map(item=>item.modality),['NEGATED','UNCERTAIN'])
  assert.equal(modalityLabel('UNKNOWN'),'待核对')
  assert.equal(displayClaim(planned,'eventTypes'),'模型发布')
  assert.equal(entries(structure({organizations:[{...claim('OpenAI',1,7),evidence:[{...claim('OpenAI',1,7).evidence[0],modality:'REPORTED'}]}]})).length,0)
})

test('facts remain verbatim, dates must be valid and product versions stay in their own mention',()=>{
  const product=claim('GPT-4o mini',22,33,'PLANNED',{attributes:{family:'GPT',version:'4o',variant:'mini'}})
  assert.equal(entries(structure({products:[product]}),'products')[0].attributes.version,'4o')
  const wrong={...product,attributes:{family:'GPT',version:'4.5',variant:'pro'}}
  assert.equal(entries(structure({products:[wrong]}),'products')[0].attributes.version,null)
  assert.equal(entries(structure({products:[wrong]}),'products')[0].attributes.variant,null)
  assert.equal(entries(structure({keyFacts:[claim(title,0,34)]}),'keyFacts').length,1)
  assert.equal(entries(structure({keyFacts:[claim('OpenAI已发布模型',0,34)]}),'keyFacts').length,0)
  const date=claim('2027年1月14日',0,34,'PLANNED',{normalizedValue:'2027-01-14'})
  assert.equal(entries(structure({eventTimes:[date]}),'eventTimes').length,1)
  assert.equal(entries(structure({eventTimes:[{...date,normalizedValue:'2027-02-30'}]}),'eventTimes').length,0)
})

test('extraction tasks use their own endpoint and optional event ids are bounded integers',()=>{
  assert.equal(taskLabels.EXTRACTION,'结构化提取')
  assert.equal(taskEndpoint('EXTRACTION'),'/api/admin/extraction-runs/')
  assert.equal(taskEndpoint('SEMANTIC'),'/api/admin/clustering-runs/')
  assert.equal(taskEndpoint('COLLECTION'),'/api/admin/collection-runs/')
  assert.throws(()=>taskEndpoint('UNKNOWN'))
  assert.equal(extractionEventId(''),null)
  assert.equal(extractionEventId('12'),12)
  for(const value of ['0','-1','1.5','not-id',Number.MAX_SAFE_INTEGER+1]) assert.throws(()=>extractionEventId(value))
})


test('canonical aliases with different original wording retain each original source evidence',()=>{
  const chinese={id:2,title:'谷歌发布Gemini。',summary:'',content:'',sourceName:'中文来源',url:'https://example.org/cn'}
  const english={id:3,title:'Google releases Gemini.',summary:'',content:'',sourceName:'英文来源',url:'https://example.org/en'}
  const values=[{value:'谷歌',normalizedValue:'Google',modality:'REPORTED',evidence:[{articleId:2,field:'title',start:0,end:2,quote:'谷歌',modality:'REPORTED'}]},
    {value:'Google',normalizedValue:'Google',modality:'REPORTED',evidence:[{articleId:3,field:'title',start:0,end:6,quote:'Google',modality:'REPORTED'}]}]
  const result=prepareStructure(structure({organizations:values}),[chinese,english]).groups[0].entries
  assert.deepEqual(result.map(item=>item.value),['谷歌','Google'])
  assert.deepEqual(result.map(item=>item.evidence[0].sourceName),['中文来源','英文来源'])
  assert.equal(result.every(item=>item.normalizedValue==='Google'),true)
})


test('summary-only coverage and current per-source warnings remain visible beside structure fields',()=>{
  const summaryArticle={...article,contentStatus:'summary_only'}
  const payload=structure({articleResults:[{articleId:1,status:'EXTRACTED',warnings:['当前来源仅有摘要，字段可能不完整']}],organizations:[claim('OpenAI',1,7)]})
  const result=prepareStructure(payload,[summaryArticle])
  assert.equal(result.summaryOnly,true)
  assert.equal(result.sources[0].summaryOnly,true)
  assert.deepEqual(result.sources[0].warnings,['当前来源仅有摘要，字段可能不完整'])
  const stale=prepareStructure({...payload,status:'STALE',articleResults:[{...payload.articleResults[0],status:'STALE'}]},[{...article,contentStatus:'full'}])
  assert.equal(stale.summaryOnly,false)
  assert.equal(stale.sources[0].summaryOnly,false)
  assert.deepEqual(stale.sources[0].warnings,[])
})


const dateChinese={id:2,title:'OpenAI计划于2027年1月14日发布GPT-4o。',summary:'',content:'',sourceName:'中文来源',url:'https://example.org/cn'}
const dateEnglish={id:3,title:'OpenAI plans to release GPT-4o on January 14, 2027.',summary:'',content:'',sourceName:'英文来源',url:'https://example.org/en'}
function dateClaim(article,value,modality='PLANNED') {
  return {value,normalizedValue:'2027-01-14',modality,evidence:[{articleId:article.id,field:'title',start:0,end:Array.from(article.title).length,quote:article.title,modality}]}
}
function dateEntries(claims) {
  return prepareStructure(structure({eventTimes:claims}),[dateChinese,dateEnglish]).groups.find(group=>group.key==='eventTimes').entries
}

test('one normalized date displays once while each language keeps its original validated surface and source',()=>{
  const result=dateEntries([dateClaim(dateChinese,'2027年1月14日'),dateClaim(dateEnglish,'January 14, 2027')])
  assert.equal(result.length,1)
  assert.equal(displayClaim(result[0],'eventTimes'),'2027-01-14')
  assert.deepEqual(result[0].relatedClaims.map(claim=>claim.value),['2027年1月14日','January 14, 2027'])
  assert.deepEqual(result[0].evidence.map(item=>item.articleId),[2,3])
  assert.deepEqual(result[0].evidence.map(item=>item.mention),['2027年1月14日','January 14, 2027'])
  assert.equal(result[0].evidence.every(item=>item.quote.includes(item.mention)),true)
  assert.equal(result[0].evidence[1].quote.includes(result[0].relatedClaims[0].value),false)
})

test('same calendar day with different assertion modalities remains separate',()=>{
  const result=dateEntries([dateClaim(dateChinese,'2027年1月14日','PLANNED'),dateClaim(dateEnglish,'January 14, 2027','REPORTED')])
  assert.equal(result.length,2)
  assert.deepEqual(result.map(entry=>entry.modality),['PLANNED','REPORTED'])
  assert.equal(result.every(entry=>entry.evidence.length===1&&entry.relatedClaims.length===1),true)
})

test('date display grouping never imports a source that fails its own raw mention or code-point quote validation',()=>{
  const wrongMention=dateClaim(dateEnglish,'2027年1月14日')
  const wrongOffset=dateClaim(dateEnglish,'January 14, 2027')
  wrongOffset.evidence[0].start=1
  const result=dateEntries([dateClaim(dateChinese,'2027年1月14日'),wrongMention,wrongOffset])
  assert.equal(result.length,1)
  assert.equal(result[0].relatedClaims.length,1)
  assert.equal(result[0].evidence.length,1)
  assert.equal(result[0].evidence[0].sourceName,'中文来源')
})
