<script setup>
// 事件详情中的结构化字段面板。
// 根据报道覆盖情况展示汇总与各来源的证据。
import { computed } from 'vue'
import StructureClaim from './StructureClaim.vue'
import { prepareStructure, sourceStateLabel, structureNotice } from '../utils/structure'
const props=defineProps({ structure:{type:Object,default:null}, articles:{type:Array,default:()=>[]} })
const emit=defineEmits(['select-source'])
const prepared=computed(()=>prepareStructure(props.structure,props.articles))
const coverage=computed(()=>{
  const total=props.articles.length
  const count=prepared.value.sources.length ? prepared.value.sources.filter(source=>['EXTRACTED','EMPTY'].includes(source.status)).length : Number.isSafeInteger(props.structure?.extractedArticles)?props.structure.extractedArticles:0
  return total ? `已检查 ${Math.min(count,total)} / ${total} 篇来源` : ''
})
</script>
<template>
  <section class="event-structure" aria-labelledby="event-structure-title">
    <div class="structure-heading"><h2 id="event-structure-title">事件结构化信息</h2><span v-if="coverage">{{coverage}}</span></div>
    <p class="structure-notice" role="status">{{structureNotice(structure)}}</p>
    <p v-if="prepared.summaryOnly" class="structure-limitation">部分来源仅获取摘要，以下字段可能不完整。</p>
    <p v-if="prepared.truncated" class="structure-limitation">部分来源仅处理了可获取内容的前段，以下字段可能不完整。</p>
    <div v-if="prepared.hasFields" class="structure-grid">
      <section v-for="group in prepared.groups" :key="group.key" :class="['structure-group',{'structure-wide':group.key==='keyFacts'}]">
        <h3>{{group.label}}</h3>
        <div v-if="group.entries.length" class="structure-entries"><StructureClaim v-for="(entry,index) in group.entries" :key="index" :entry="entry" :group="group.key" @select-source="emit('select-source',$event)"/></div>
        <p v-else class="structure-empty">原文未明确提及或尚未识别。</p>
      </section>
    </div>
    <ul v-if="prepared.warnings.length" class="structure-warnings"><li v-for="warning in prepared.warnings" :key="warning">{{warning}}</li></ul>
    <details v-if="prepared.sources.length" class="structure-sources">
      <summary>查看各来源的提取情况与补充表述</summary>
      <section v-for="source in prepared.sources" :key="source.articleId" class="structure-source">
        <div class="structure-source-heading"><span>{{source.sourceName}} · {{sourceStateLabel(source.status)}}<template v-if="source.summaryOnly"> · 仅有摘要</template></span><button type="button" class="text-button" @click="emit('select-source',source.articleId)">查看此来源</button></div>
        <p>{{source.title}}</p>
        <p v-if="source.truncated" class="structure-empty">该来源只处理了内容前段。</p>
        <ul v-if="source.warnings.length" class="structure-warnings"><li v-for="warning in source.warnings" :key="warning">{{warning}}</li></ul>
        <div v-if="source.caveats.length" class="structure-caveats"><h4>来源中的否认、推测与对比</h4><StructureClaim v-for="(claim,index) in source.caveats" :key="index" :entry="claim" group="eventTypes" @select-source="emit('select-source',$event)"/></div>
      </section>
    </details>
  </section>
</template>
