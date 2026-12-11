<script setup>
// 显示文章或事件的实际封面。
// 资源地址无效或图片请求出错时由组件切换展示状态。
import { computed, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { safeCoverUrl } from '../utils/news'

const props = defineProps({
  src: { type: String, default: '' },
  alt: { type: String, default: '' },
  large: { type: Boolean, default: false },
  to: { type: String, default: '' },
  linkLabel: { type: String, default: '' },
})
const imageUrl = computed(() => safeCoverUrl(props.src))
const failed = ref(false)
watch(imageUrl, () => { failed.value = false }, { flush: 'sync' })

function hideFailedImage(event) {
  if (event.currentTarget.getAttribute('src') === imageUrl.value) failed.value = true
}
</script>

<template>
  <component
    :is="to ? RouterLink : 'div'"
    v-if="imageUrl && !failed"
    :to="to || undefined"
    :aria-label="linkLabel || undefined"
    :class="[large ? 'detail-cover' : 'event-thumbnail', { 'event-thumbnail-link': to }]"
  >
    <img :key="imageUrl" :src="imageUrl" :alt="alt" loading="lazy" decoding="async"
      referrerpolicy="no-referrer" @error="hideFailedImage" />
  </component>
</template>