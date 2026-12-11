// 在首页和路由之间传递「列表何时渲染完成」。
// 路由据此等待恢复用户的阅读位置。
// Returning from a deep feed must wait for real rendered content, not an arbitrary sleep.
let generation=0,ready=true
const waiters=new Set()
export function beginFeedRender() {
  const current=++generation
  ready=false
  return ()=>{
    if(current!==generation)return
    ready=true
    for(const finish of [...waiters])finish()
  }
}
export function waitForFeedRender(timeout=10000) {
  if(ready)return Promise.resolve()
  return new Promise(resolve=>{
    let timer
    const finish=()=>{clearTimeout(timer);waiters.delete(finish);resolve()}
    waiters.add(finish)
    timer=setTimeout(finish,timeout)
  })
}
