<script setup>
// 各列表共用的翻页组件，只发出页码变化，由父页面决定从哪里加载数据。
import { computed } from 'vue'
import { pageCount } from '../utils/admin'
const props = defineProps({ page:Number, size:Number, total:Number, busy:Boolean })
const emit = defineEmits(['change'])
const pages = computed(() => pageCount(props.total, props.size))
</script>
<template><nav class="pagination-bar" aria-label="分页"><span>共 {{ total }} 条 · 第 {{ page + 1 }} / {{ pages }} 页</span><div><button class="login-btn" :disabled="busy || page <= 0" @click="emit('change', page - 1)">上一页</button><button class="login-btn" :disabled="busy || page + 1 >= pages" @click="emit('change', page + 1)">下一页</button></div></nav></template>
