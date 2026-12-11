import test from 'node:test'
import assert from 'node:assert/strict'
import { pageData, pageCount, buildQuery, taskType, isRunning, adminError } from '../src/utils/admin.js'
test('pagination validates server totals and handles empty and last page', () => {
  assert.deepEqual(pageData({items:[],total:0}),{items:[],total:0})
  assert.equal(pageCount(0,20),1); assert.equal(pageCount(21,20),2)
  for(const payload of [{items:[],total:-1},{items:{},total:1},{items:[],total:NaN}]) assert.throws(()=>pageData(payload))
})
test('query preserves false filters and safely encodes search email',()=>{
  const query=new URLSearchParams(buildQuery({email:'reader+one@example.org',enabled:false,page:0,size:20,eventId:'',unused:null}))
  assert.equal(query.get('email'),'reader+one@example.org');assert.equal(query.get('enabled'),'false');assert.equal(query.get('page'),'0');assert.equal(query.has('eventId'),false)
})
test('exact tasks remain distinct from semantic and collection',()=>{
  assert.equal(taskType({mode:'EXACT'}),'EXACT');assert.equal(taskType({mode:'SEMANTIC'}),'SEMANTIC');assert.equal(taskType({mode:'EXACT'},true),'COLLECTION')
  assert.equal(isRunning('RUNNING'),true);assert.equal(isRunning('PARTIAL'),false)
})
test('authentication, permission and stale-task failures are actionable',()=>{
  assert.match(adminError({status:401}),/失效|停用/);assert.match(adminError({status:403}),/权限/);assert.match(adminError({status:409,message:'预览已过期，请重新预览'}),/重新预览/)
})
