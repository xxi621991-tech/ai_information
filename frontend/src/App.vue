<script setup>
// 最外层组件。
// 路由切换时 Web 页面外壳仍在，只替换 RouterView 显示的内容。
import { RouterView } from 'vue-router'
</script>

<template>
  <RouterView />
</template>
