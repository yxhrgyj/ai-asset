<template>
  <div v-if="scan" class="trae-panel" role="status">
    <h3>安全扫描 · {{ labels[scan.result] }}</h3>
    <ul v-if="scan.findings.length" class="trae-list">
      <li v-for="(finding, index) in scan.findings" :key="index">
        <span :class="finding.severity === 'BLOCK' ? 'trae-error' : 'trae-chip'">{{ labels[finding.severity] }}</span>
        <code>{{ finding.filePath }} · 第 {{ finding.line }} 行</code>
        <p>{{ finding.message }}</p>
      </li>
    </ul>
  </div>
</template>
<script setup lang="ts">
import type { Scan } from '../api/governance'
defineProps<{ scan?: Scan }>()
const labels = { PASS: '通过', WARN: '提醒', BLOCK: '阻断' }
</script>
