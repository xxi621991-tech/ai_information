// 键盘与滚动处理工具，供筛选和认证等弹窗共用。
let locks=0,lockedBody,previousOverflowY
export function lockPageScroll(doc=globalThis.document) {
  if(!doc?.body)return ()=>{}
  if(locks===0){lockedBody=doc.body;previousOverflowY=lockedBody.style.overflowY;lockedBody.style.overflowY='hidden'}
  locks++
  let released=false
  return ()=>{
    if(released)return
    released=true;locks--
    if(locks===0&&lockedBody){lockedBody.style.overflowY=previousOverflowY;lockedBody=null}
  }
}
export function trapDialogTab(element,event,doc=globalThis.document) {
  if(event.key!=='Tab'||!element)return
  const controls=[...element.querySelectorAll('a[href],button:not(:disabled),input:not(:disabled),select:not(:disabled),textarea:not(:disabled),summary,[tabindex]:not([tabindex="-1"])')]
    .filter(node=>!node.disabled&&!node.closest?.('[hidden],[inert],[aria-hidden="true"]')&&node.getClientRects().length)
  if(!controls.length){event.preventDefault();element.focus();return}
  const first=controls[0],last=controls[controls.length-1],current=doc?.activeElement
  if(event.shiftKey&&(current===first||current===element||!element.contains(current))){event.preventDefault();last.focus()}
  else if(!event.shiftKey&&(current===last||current===element||!element.contains(current))){event.preventDefault();first.focus()}
}
