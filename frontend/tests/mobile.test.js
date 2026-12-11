import test from 'node:test'
import assert from 'node:assert/strict'
import { appliedFilterSummary,appliedFilterCount } from '../src/utils/mobile.js'
import { beginFeedRender,waitForFeedRender } from '../src/utils/feedReady.js'
import { lockPageScroll,trapDialogTab } from '../src/utils/dialog.js'

test('collapsed filters describe the applied range, source, category and trimmed search',()=>{
  assert.equal(appliedFilterSummary(),'全部时间 · 全部来源')
  assert.equal(appliedFilterCount(),0)
  const applied={category:'paper',categoryLabel:'论文',source:'arXiv',search:'  多模态  ',date:'custom',dateFrom:'2026-11-01',dateTo:'2026-11-25'}
  assert.equal(appliedFilterSummary(applied),'论文 · 2026-11-01 至 2026-11-25 · arXiv · 搜索：多模态')
  assert.equal(appliedFilterCount(applied),4)
  assert.equal(appliedFilterSummary({date:'week',search:'  '}),'最近7天 · 全部来源')
  assert.equal(appliedFilterCount({date:'week',search:'  '}),1)
})

test('history restoration waits for the latest actual feed render, ignoring stale completion',async()=>{
  const oldReady=beginFeedRender()
  const latestReady=beginFeedRender()
  let restored=false
  const waiting=waitForFeedRender().then(()=>{restored=true})
  oldReady()
  await Promise.resolve()
  assert.equal(restored,false)
  latestReady()
  await waiting
  assert.equal(restored,true)
  await waitForFeedRender()
})

test('a failed or abandoned feed does not leave history restoration waiting forever',async()=>{
  const renderDone=beginFeedRender()
  await waitForFeedRender(0)
  renderDone()
  await waitForFeedRender()
})

test('overlapping dialogs retain scroll lock until the last release and restore prior body style',()=>{
  const doc={body:{style:{overflowY:'scroll'}}}
  const first=lockPageScroll(doc),second=lockPageScroll(doc)
  assert.equal(doc.body.style.overflowY,'hidden')
  first();first()
  assert.equal(doc.body.style.overflowY,'hidden')
  second()
  assert.equal(doc.body.style.overflowY,'scroll')
  lockPageScroll({})()
})

function focusFixture(){
  const doc={activeElement:null}
  const control=(name,visible=true)=>({name,disabled:false,getClientRects:()=>visible?[{}]:[],closest:()=>null,focus(){doc.activeElement=this}})
  const first=control('close'),invisible=control('hidden',false),disabled=control('disabled'),last=control('submit')
  disabled.disabled=true
  const dialog={querySelectorAll:()=>[first,invisible,disabled,last],contains:node=>[first,last,dialog].includes(node),focus(){doc.activeElement=this}}
  return {doc,first,last,dialog}
}

test('dialog keyboard focus wraps visible enabled controls and contains external focus',()=>{
  const {doc,first,last,dialog}=focusFixture()
  let prevented=0
  const tab={key:'Tab',preventDefault(){prevented++}}
  doc.activeElement=last
  trapDialogTab(dialog,tab,doc)
  assert.equal(doc.activeElement,first)
  trapDialogTab(dialog,{...tab,shiftKey:true},doc)
  assert.equal(doc.activeElement,last)
  doc.activeElement={}
  trapDialogTab(dialog,tab,doc)
  assert.equal(doc.activeElement,first)
  assert.equal(prevented,3)
})

test('dialog without focusable controls retains its own focus and ignores other keys',()=>{
  let focused=0,prevented=0
  const dialog={querySelectorAll:()=>[],focus(){focused++}}
  trapDialogTab(dialog,{key:'Enter',preventDefault(){prevented++}})
  trapDialogTab(dialog,{key:'Tab',preventDefault(){prevented++}})
  assert.equal(focused,1)
  assert.equal(prevented,1)
})
