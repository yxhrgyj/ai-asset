<template>
  <dialog ref="drawer" class="trae-drawer" aria-labelledby="asset-diff-title">
    <section class="trae-panel">
      <div class="trae-actions"><h2 id="asset-diff-title">版本对比</h2><button class="btn-secondary" @click="drawer?.close()">关闭</button></div>
      <div class="trae-grid">
        <label>起始版本<select v-model.number="from" @change="load"><option v-for="v in versions" :key="v" :value="v">v{{ v }}</option></select></label>
        <label>目标版本<select v-model.number="to" @change="load"><option v-for="v in versions" :key="v" :value="v">v{{ v }}</option></select></label>
      </div>
      <p v-if="error" class="trae-error" role="alert">{{ error }}</p>
      <p v-else-if="busy" role="status">正在对比版本…</p>
      <template v-else-if="diff">
        <h3>正文变化</h3>
        <p v-if="!lines.length">正文一致。</p>
        <pre v-else><span v-for="(line, index) in lines" :key="index" :class="['trae-diff-line', line.kind]">{{ marks[line.kind] }} {{ line.text }}</span></pre>
        <div class="trae-grid">
          <section v-for="group in groups" :key="group.label"><h3>{{ group.label }}</h3>
            <p v-if="!group.items.length">无变化</p>
            <ul v-else class="trae-list"><li v-for="item in group.items" :key="item.key"><span class="trae-chip">{{ labels[item.change] }}</span>{{ item.key }}</li></ul>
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
  const sorted = [...props.versions].sort((a,b) => b-a)
  to.value = second ?? sorted[0] ?? 0
  from.value = first ?? sorted.find(v => v !== to.value) ?? to.value
  if (drawer.value && !drawer.value.open) drawer.value.showModal()
  await load()
}
defineExpose({ open })
</script>
