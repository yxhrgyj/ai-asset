<template>
  <section class="trae-panel">
    <h2>结构化规则条目</h2>
    <div v-if="editable" class="trae-actions">
      <button class="btn-secondary" :disabled="busy" @click="parse">从 Markdown 正文解析</button>
      <button class="btn-secondary" :disabled="busy" @click="append">添加条目</button>
      <button class="btn-primary" :disabled="busy" @click="save">保存规则条目</button>
    </div>
    <p v-if="error" class="trae-error" role="alert">{{ error }}</p>
    <p v-if="message" class="trae-message" role="status">{{ message }}</p>
    <p v-if="!items.length && !busy">当前版本没有结构化规则条目。</p>
    <ol class="trae-list">
      <li v-for="(item, index) in items" :key="item.id">
        <template v-if="editable">
          <div class="trae-actions">
            <button class="btn-secondary" :disabled="busy || index === 0" @click="move(index, -1)">上移</button>
            <button class="btn-secondary" :disabled="busy || index === items.length - 1" @click="move(index, 1)">下移</button>
            <button class="btn-secondary" :disabled="busy" @click="items.splice(index, 1)">删除条目</button>
          </div>
          <div class="trae-grid">
            <label>规则键<input v-model="item.ruleKey" placeholder="java.logging"></label>
            <label>标题<input v-model="item.title"></label>
            <label>级别<select v-model="item.level"><option value="REQUIRED">强制</option><option value="RECOMMENDED">建议</option></select></label>
            <label>适用路径（每行一个）<textarea v-model="item.paths" rows="2"></textarea></label>
          </div>
          <label>规则正文<textarea v-model="item.body" rows="4"></textarea></label>
        </template>
        <template v-else><strong>{{ item.title }}</strong><p><code>{{ item.ruleKey }}</code> · {{ item.level }}</p><p>{{ item.body }}</p><code>{{ item.paths }}</code></template>
      </li>
    </ol>
  </section>
</template>
<script setup lang="ts">
import { ref, watch } from 'vue'
import { governanceApi, type RuleItem } from '../api/governance'
import { useDialog } from '../composables/useDialog'
const props = defineProps<{ assetId: string; version: number; editable: boolean }>()
const emit = defineEmits<{ saved: [count: number] }>()
const { confirm } = useDialog()
type EditorItem = RuleItem & { paths: string; id: number }
const items = ref<EditorItem[]>([])
const busy = ref(false), error = ref(''), message = ref('')
let key = 0
function populate(rules: RuleItem[]) {
  items.value = rules.map(rule => ({ ...rule, paths: rule.pathGlobs.join('\n'), id: ++key }))
}
function append() {
  items.value.push({ id: ++key, ruleKey: '', title: '', level: 'REQUIRED', paths: '', body: '', pathGlobs: [], sortOrder: items.value.length })
}
function move(index: number, offset: number) {
  const [item] = items.value.splice(index, 1)
  if (item) items.value.splice(index + offset, 0, item)
}
async function action(task: () => Promise<void>) {
  busy.value = true; error.value = ''; message.value = ''
  try { await task() } catch (err) { error.value = err instanceof Error ? err.message : '规则操作失败' }
  finally { busy.value = false }
}
watch(() => [props.assetId, props.version], () => action(async () => {
  const rules = await governanceApi.rules(props.assetId, props.version)
  populate(rules); emit('saved', rules.length)
}), { immediate: true })
async function parse() {
  if (items.value.length && !await confirm({ message: '从已保存的 Markdown 正文重新生成编辑列表？' })) return
  await action(async () => {
    const parsed = await governanceApi.parse(props.assetId)
    if (!parsed.length) { message.value = '未识别到结构化条目，请检查标题格式。'; return }
    populate(parsed)
    message.value = '已解析 ' + parsed.length + ' 条。确认后保存规则条目。'
  })
}
async function save() {
  await action(async () => {
    populate(await governanceApi.saveRules(props.assetId, items.value.map((item, index) => ({
      ruleKey: item.ruleKey.trim(), title: item.title.trim(), body: item.body, level: item.level,
      pathGlobs: item.paths.split(/\r?\n/).map(path => path.trim()).filter(Boolean), sortOrder: index
    }))))
    emit('saved', items.value.length)
    message.value = '规则条目已保存'
  })
}
</script>
