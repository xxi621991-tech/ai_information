// 封装弹窗打开、关闭的副作用，让弹窗统一处理键盘、焦点和页面滚动。
import { nextTick,onBeforeUnmount,unref,watch } from 'vue'
import { lockPageScroll,trapDialogTab } from '../utils/dialog'
export function useDialog(element,active,requestClose) {
  let release,previousFocus,version=0
  function restore(){release?.();release=null;if(previousFocus?.isConnected)previousFocus.focus({preventScroll:true});previousFocus=null}
  watch(()=>Boolean(unref(active)),async open=>{
    const current=++version
    if(!open){restore();return}
    previousFocus=globalThis.document?.activeElement
    release=lockPageScroll()
    await nextTick()
    if(current!==version||!unref(active))return
    const initial=element.value?.querySelector('[data-dialog-initial-focus]')||element.value
    initial?.focus({preventScroll:true})
  },{immediate:true,flush:'post'})
  onBeforeUnmount(()=>{version++;restore()})
  function onDialogKeydown(event){
    if(event.key==='Escape'){event.preventDefault();requestClose();return}
    trapDialogTab(element.value,event)
  }
  return {onDialogKeydown}
}
