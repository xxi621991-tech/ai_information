<script setup>
// 将页面中使用的图标名称映射为统一的图形组件。
import { antDesignIconPaths } from '../assets/ant-design-icons'

defineProps({
  name: { type: String, required: true },
})
</script>

<template>
  <svg v-if="antDesignIconPaths[name]" class="site-icon" width="1em" height="1em"
    viewBox="0 0 1024 1024" fill="currentColor" aria-hidden="true" focusable="false">
    <path v-bind="antDesignIconPaths[name]" />
  </svg>
</template>
