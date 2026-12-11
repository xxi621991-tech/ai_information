import test from 'node:test'
import assert from 'node:assert/strict'
const values=new Map()
globalThis.localStorage={getItem:key=>values.get(key)||null,setItem:(key,value)=>values.set(key,String(value)),removeItem:key=>values.delete(key)}
const { apiRequest, saveSession, clearSession, sessionUser, currentToken, refreshSession }=await import('../src/state/session.js')
function user(token,email){saveSession({token,email,role:'USER',id:token==='A'?1:2})}
test('late 401 for an old token does not clear a newer account',async()=>{
  clearSession();user('A','a@example.org');let finish
  globalThis.fetch=()=>new Promise(resolve=>{finish=resolve})
  const pending=apiRequest('/api/private')
  clearSession();user('B','b@example.org')
  finish(new Response(JSON.stringify({message:'expired'}),{status:401,headers:{'Content-Type':'application/json'}}))
  await assert.rejects(pending,e=>e.status===401)
  assert.equal(currentToken(),'B');assert.equal(sessionUser.value.email,'b@example.org')
})
test('late me response cannot overwrite a later session',async()=>{
  clearSession();user('A','a@example.org');let finish
  globalThis.fetch=()=>new Promise(resolve=>{finish=resolve})
  const pending=refreshSession()
  clearSession();user('B','b@example.org')
  finish(new Response(JSON.stringify({id:1,email:'a@example.org',role:'ADMIN',enabled:true}),{status:200,headers:{'Content-Type':'application/json'}}))
  await pending
  assert.equal(currentToken(),'B');assert.equal(sessionUser.value.role,'USER');assert.equal(sessionUser.value.email,'b@example.org')
})
test('204 mutations succeed and anonymous login failure keeps unrelated session',async()=>{
  user('B','b@example.org')
  globalThis.fetch=async()=>new Response(null,{status:204})
  assert.equal(await apiRequest('/api/subscriptions/events/1',{method:'DELETE'}),null)
  globalThis.fetch=async()=>new Response(JSON.stringify({message:'bad login'}),{status:401,headers:{'Content-Type':'application/json'}})
  await assert.rejects(apiRequest('/api/auth/login',{method:'POST',auth:false}),e=>e.status===401)
  assert.equal(currentToken(),'B')
})
