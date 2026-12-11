<script setup>
// 展示单条结构化信息以及支持它的原句，点击来源时通知详情页切换报道。
import AppIcon from './AppIcon.vue'
import { displayClaim, modalityLabel, evidenceFieldLabel } from '../utils/structure'
defineProps({ entry:{type:Object,required:true}, group:{type:String,required:true} })
const emit=defineEmits(['select-source'])
</script>
<template>
  <div class="structure-claim">
    <div class="structure-claim-heading">
      <span :class="['structure-value',{'structure-fact':group==='keyFacts'}]">{{displayClaim(entry,group)}}</span>
      <span :class="['structure-modality','modality-'+entry.modality.toLowerCase()]">{{modalityLabel(entry.modality)}}</span>
    </div>
    <p v-if="group==='products'&&(entry.attributes?.version||entry.attributes?.variant)" class="structure-attributes"><span v-if="entry.attributes.version">版本 {{entry.attributes.version}}</span><span v-if="entry.attributes.variant">{{entry.attributes.variant}}</span></p>
    <p v-if="entry.normalizedValue&&entry.normalizedValue!==entry.value&&group!=='eventTimes'" class="structure-normalized">规范名称：{{entry.normalizedValue}}</p>
    <details class="structure-evidence">
      <summary>核对原文 · {{entry.evidence.length}}处</summary>
      <div v-for="item in entry.evidence" :key="item.articleId+':'+item.field+':'+item.start+':'+item.end+':'+(item.mention||'')" class="structure-quote">
        <p v-if="group==='eventTimes'&&item.mention" class="structure-date-surface">原文日期：{{item.mention}}</p>
        <blockquote>{{item.quote}}</blockquote>
        <div class="structure-evidence-footer"><span>{{item.sourceName}} · {{evidenceFieldLabel(item.field)}}</span><div><button type="button" class="text-button" @click="emit('select-source',item.articleId)">查看此来源</button><a v-if="item.url" class="icon-label" :href="item.url" target="_blank" rel="noopener noreferrer">原文<AppIcon name="export" /></a></div></div>
      </div>
    </details>
  </div>
</template>
