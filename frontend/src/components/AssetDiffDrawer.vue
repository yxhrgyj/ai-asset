<template>
  <dialog ref="drawer" class="trae-drawer" aria-labelledby="asset-diff-title">
    <section class="trae-panel">
      <div class="diff-head">
        <div>
          <h2 id="asset-diff-title">版本对比</h2>
          <div v-if="diff && !busy" class="diff-summary">
            <span class="trae-change-badge is-added">+{{ addedCount }} 新增行</span>
            <span class="trae-change-badge is-removed">-{{ removedCount }} 删除行</span>
          </div>
        </div>
        <button class="btn-secondary" @click="drawer?.close()">关闭</button>
      </div>
      <div class="trae-grid">
        <label>起始版本<select v-model.number="from" @change="load"><option v-for="v in versions" :key="v" :value="v">v{{ v }}</option></select></label>
        <label>目标版本<select v-model.number="to" @change="load"><option v-for="v in versions" :key="v" :value="v">v{{ v }}</option></select></label>
      </div>
      <p v-if="error" class="trae-error" role="alert">{{ error }}</p>
      <p v-else-if="busy" role="status">正在对比版本…</p>
      <template v-else-if="diff">
        <h3 class="diff-section-title">正文变化</h3>
        <p v-if="!lines.length" class="diff-empty">两个版本的正文完全一致。</p>
        <div v-else class="trae-diff-box">
          <div v-for="(line, index) in lines" :key="index" :class="['trae-diff-line', line.kind]">
            <span class="trae-diff-num">{{ index + 1 }}</span>
            <span class="trae-diff-mark">{{ marks[line.kind] }}</span>
            <span>{{ line.text }}</span>
          </div>
        </div>
        <div class="trae-grid">
          <section v-for="group in groups" :key="group.label">
            <h3>{{ group.label }}</h3>
            <p v-if="!group.items.length" class="diff-empty">无变化</p>
            <ul v-else class="trae-list">
              <li v-for="item in group.items" :key="item.key">
                <span class="trae-change-badge" :class="`is-${item.change.toLowerCase()}`">{{ labels[item.change] }}</span>
                <code>{{ item.key }}</code>
              </li>
            </ul>
          </section>
        </div>
      </template>
    </section>
  </dialog>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import { governanceApi, type VersionDiff } from '../api/governance'
import { diffLines } from '../lib/line-diff'
const props = defineProps<{ assetId: string; versions: number[] }>()
const drawer = ref<HTMLDialogElement>()
const from = ref(0)
const to = ref(0)
const diff = ref<VersionDiff>()
const busy = ref(false)
const error = ref('')
const labels = { ADDED: '新增', REMOVED: '删除', MODIFIED: '修改' }
const marks = { same: ' ', add: '+', remove: '−' }
const lines = computed(() => diff.value ? diffLines(diff.value.fromBody || '', diff.value.toBody || '') : [])
const addedCount = computed(() => lines.value.filter(line => line.kind === 'add').length)
const removedCount = computed(() => lines.value.filter(line => line.kind === 'remove').length)
const groups = computed(() => [{ label: '附件变化', items: diff.value?.files || [] }, { label: '规则条目变化', items: diff.value?.ruleItems || [] }])
let sequence = 0
async function load() {
  const generation = ++sequence
  busy.value = true
  error.value = ''
  try {
    const result = await governanceApi.diff(props.assetId, from.value, to.value)
    if (generation === sequence) diff.value = result
  } catch (err) {
    if (generation === sequence) error.value = err instanceof Error ? err.message : '无法对比版本'
  } finally {
    if (generation === sequence) busy.value = false
  }
}
async function open(first?: number, second?: number) {
  const sorted = [...props.versions].sort((a, b) => b - a)
  to.value = second ?? sorted[0] ?? 0
  from.value = first ?? sorted.find(v => v !== to.value) ?? to.value
  if (drawer.value && !drawer.value.open) drawer.value.showModal()
  await load()
}
defineExpose({ open })
</script>
<style scoped>
.diff-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 16px; }
.diff-summary { display: flex; flex-wrap: wrap; gap: 4px; margin-top: 6px; }
.diff-section-title { margin-top: 20px !important; }
.diff-empty { color: #64748b; font-size: 13px; margin: 6px 0 14px; }
</style>
