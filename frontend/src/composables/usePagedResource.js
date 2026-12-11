// 给多个后台列表复用的一套分页状态。
// 页面只提供如何拼接口地址，加载、错误和刷新由这里处理。
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { apiRequest } from '../state/session'
import { pageData, adminError } from '../utils/admin'
export function usePagedResource(urlForPage) {
  const items = ref([]), total = ref(0), page = ref(0), size = ref(20), loading = ref(false), error = ref('')
  let controller, version = 0, disposed = false
  // 开始新查询前取消旧请求，给每次加载编号。
  // 如果旧请求稍后才有结果，也不能覆盖新页。
  async function load(nextPage = page.value) {
    if (disposed) return
    controller?.abort(); controller = new AbortController(); const current = ++version
    loading.value = true; error.value = ''
    try {
      const payload = pageData(await apiRequest(urlForPage(Math.max(0, nextPage), size.value), { signal: controller.signal }))
      // 例如删掉最后一页的最后一条数据时，自动退回新范围内的最后一页。
      if (!disposed && current === version && nextPage > Math.max(0, Math.ceil(payload.total / size.value) - 1)) return await load(Math.max(0, Math.ceil(payload.total / size.value) - 1))
      if (!disposed && current === version) { items.value = payload.items; total.value = payload.total; page.value = Math.max(0, nextPage) }
    } catch (cause) { if (!disposed && current === version && cause.name !== 'AbortError') error.value = adminError(cause) }
    finally { if (!disposed && current === version) loading.value = false }
  }
  onMounted(() => load(0))
  onBeforeUnmount(() => { disposed = true; version += 1; controller?.abort() })
  return { items, total, page, size, loading, error, load }
}
