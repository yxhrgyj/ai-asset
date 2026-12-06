<template>
  <div v-if="scan" class="trae-panel trae-scan-card" :class="`is-${scan.result.toLowerCase()}`" role="status">
    <div class="trae-scan-head">
      <h3>安全扫描诊断</h3>
      <span class="trae-scan-badge" :class="`is-${scan.result.toLowerCase()}`">{{ labels[scan.result] }}</span>
    </div>
    <p v-if="!scan.findings.length" class="scan-ok-note">未发现敏感凭据、高危命令或外部地址告警。</p>
    <ul v-else class="trae-list">
      <li v-for="(finding, index) in scan.findings" :key="index" class="scan-finding">
        <div class="trae-actions">
          <span class="trae-scan-badge" :class="`is-${finding.severity.toLowerCase()}`">{{ labels[finding.severity] }}</span>
          <code class="scan-loc">{{ finding.filePath }}:{{ finding.line }}</code>
          <span class="trae-chip">{{ finding.ruleId }}</span>
        </div>
        <p class="scan-msg">{{ finding.message }}</p>
      </li>
    </ul>
  </div>
</template>
<script setup lang="ts">
import type { Scan } from '../api/governance'
defineProps<{ scan?: Scan }>()
const labels = { PASS: '扫描通过', WARN: '存在提醒', BLOCK: '已阻断发布' }
</script>
<style scoped>
.scan-ok-note { margin: 6px 0 0; color: #047857; font-size: 13px; }
.scan-finding { display: flex; flex-direction: column; gap: 6px; }
.scan-loc { padding: 2px 7px; border-radius: 5px; background: #f1f5f9; color: #0f172a; font-size: 12px; }
.scan-msg { margin: 0; color: #334155; font-size: 13.5px; }
</style>
