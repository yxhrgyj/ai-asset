<template>
  <section class="trae-panel">
    <h2>项目套件</h2>
    <div class="trae-actions">
      <button class="btn-secondary" @click="copySync">复制 TRAE 同步命令</button>
      <button class="btn-primary" :disabled="busy" @click="download">导出 TRAE Bundle</button>
    </div>
    <p v-if="message" class="trae-message" role="status">{{ message }}</p>
    <p v-if="error" class="trae-error" role="alert">{{ error }}</p>
    <form v-if="owner" @submit.prevent="bind">
      <div class="trae-grid">
        <label>关联技能或配置<select v-model="chosenAsset" @change="loadVersions">
          <option value="">选择资产</option>
          <option v-for="asset in options" :key="asset.id" :value="asset.id">{{ asset.name }} · {{ asset.type }}</option>
        </select></label>
        <label>发布版本<select v-model="chosenVersion"><option value="">选择版本</option>
          <option v-for="version in versions" :key="version.id" :value="version.id">v{{ version.versionNo }}</option>
        </select></label>
      </div>
      <button class="btn-secondary" :disabled="busy || !chosenVersion">绑定版本</button>
    </form>
    <ul class="trae-list">
      <li v-for="binding in bindings" :key="binding.id">
        <div class="trae-actions"><strong>{{ binding.asset.name }}</strong><span class="trae-chip">{{ binding.asset.type }}</span>
          <code>v{{ binding.versionNo }}</code><span v-if="binding.outdated" class="trae-chip">有新版 v{{ binding.latestVersionNo }} 可升级</span>
          <button v-if="binding.outdated" class="btn-secondary" @click="compare(binding.assetId, binding.versionNo, binding.latestVersionNo!)">查看 Diff</button>
          <button v-if="owner && binding.outdated" class="btn-primary" :disabled="busy"
            @click="upgrade(binding.assetId, 'assets')">升级套件资产</button>
          <button v-if="owner" class="btn-secondary" :disabled="busy" @click="unbind(binding.assetVersionId)">解绑</button>
        </div>
      </li>
      <li v-for="rule in outdatedRules" :key="rule.assetId">
        <div class="trae-actions"><strong>{{ rule.slug }}</strong><span class="trae-chip">项目规则</span>
          <code>v{{ rule.versionNo }} → v{{ rule.latestVersionNo }}</code>
          <button class="btn-secondary" @click="compare(rule.assetId, rule.versionNo, rule.latestVersionNo!)">查看规则 Diff</button>
          <button v-if="owner" class="btn-primary" :disabled="busy" @click="upgrade(rule.assetId, 'rules')">升级规则</button>
        </div>
      </li>
    </ul>
    <p v-if="!bindings.length">暂无绑定的技能、文档或 MCP 配置。</p>
    <AssetDiffDrawer v-if="comparison" ref="drawer" :asset-id="comparison.id" :versions="comparison.versions" />
  </section>
</template>
<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { assetApi, type Asset, type AssetVersion } from '../api/asset'
import { governanceApi, type ProjectBinding, type ManifestRule } from '../api/governance'
import { copyText, downloadFile, shellArg } from '../lib/trae'
import AssetDiffDrawer from './AssetDiffDrawer.vue'
const props = defineProps<{ projectId: string; slug: string; owner: boolean }>()
const emit = defineEmits<{ upgraded: [] }>()
const bindings = ref<ProjectBinding[]>([])
const rules = ref<ManifestRule[]>([])
const outdatedRules = computed(() => rules.value.filter(rule => rule.outdated && rule.scope === 'PROJECT'))
const options = ref<Asset[]>([])
const versions = ref<AssetVersion[]>([])
const chosenAsset = ref(''), chosenVersion = ref('')
const busy = ref(false), error = ref(''), message = ref('')
const comparison = ref<{ id: string; versions: number[] }>()
const drawer = ref<InstanceType<typeof AssetDiffDrawer>>()
const path = '/api/projects/' + props.projectId
async function action(task: () => Promise<void>) {
  busy.value = true; error.value = ''; message.value = ''
  try { await task() } catch (err) { error.value = err instanceof Error ? err.message : '项目操作失败' }
  finally { busy.value = false }
}
async function reload() {
  const [assets, manifest] = await Promise.all([governanceApi.bindings(props.projectId), governanceApi.manifest(props.projectId)])
  bindings.value = assets; rules.value = manifest.rules
}
onMounted(() => action(async () => {
  await reload()
  if (props.owner) {
    const available: Asset[] = []
    for (let page = 0; ; page++) {
      const result = await assetApi.list({ page, size: 100, publishedOnly: true })
      available.push(...result.items.filter(asset => asset.type !== 'RULE'))
      if (!result.items.length || (page + 1) * result.size >= result.total) break
    }
    options.value = available
  }
}))
async function loadVersions() {
  const id = chosenAsset.value
  chosenVersion.value = ''; versions.value = []
  if (id) await action(async () => {
    const detail = await assetApi.get(id)
    if (chosenAsset.value === id) versions.value = detail.versions.filter(v => v.status === 'PUBLISHED')
  })
}
async function bind() {
  await action(async () => { await governanceApi.bind(props.projectId, chosenVersion.value); chosenVersion.value = ''; await reload(); message.value = '已绑定项目版本' })
}
async function unbind(id: string) {
  await action(async () => { await governanceApi.unbind(props.projectId, id); await reload(); message.value = '已解除绑定' })
}
async function upgrade(id: string, kind: 'assets' | 'rules') {
  await action(async () => { await governanceApi.upgrade(props.projectId, id, kind); await reload(); emit('upgraded'); message.value = '已升级到最新发布版本' })
}
async function compare(id: string, from: number, to: number) {
  comparison.value = { id, versions: [from, to] }
  await nextTick()
  await drawer.value?.open(from, to)
}
async function copySync() {
  await action(async () => { await copyText('ai-asset sync --project ' + shellArg(props.slug)); message.value = '已复制同步命令' })
}
async function download() {
  await action(async () => {
    const warning = await downloadFile(path + '/bundle?target=trae', props.slug + '-trae.zip')
    message.value = warning ? '已导出。合并规则接近或超过建议体积，请酌情拆分。' : 'TRAE Bundle 已导出'
  })
}
</script>
