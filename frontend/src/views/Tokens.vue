<template>
  <MainLayout>
    <h1>个人访问令牌</h1>
    <p v-if="message" class="trae-message" role="status">{{ message }}</p>
    <p v-if="error" class="trae-error" role="alert">{{ error }}</p>
    <section class="trae-panel">
      <h2>新建令牌</h2>
      <form @submit.prevent="create">
        <div class="trae-grid">
          <label>令牌名称<input v-model.trim="name" required maxlength="80" autocomplete="off"></label>
          <label>有效期
            <select v-model="days"><option :value="30">30 天</option><option :value="90">90 天</option>
              <option :value="365">365 天</option><option :value="null">永不过期</option></select>
          </label>
        </div>
        <fieldset class="token-scopes">
          <legend>权限范围</legend>
          <label v-for="scope in options" :key="scope.id"><input type="checkbox" v-model="scopes" :value="scope.id">{{ scope.label }}</label>
        </fieldset>
        <button class="btn-primary" :disabled="busy || !name || !scopes.length">创建令牌</button>
      </form>
    </section>
    <section v-if="secret" class="trae-panel">
      <h2>复制新令牌</h2>
      <p>离开本页后将无法再次查看明文。</p>
      <pre>{{ secret }}</pre>
      <div class="trae-actions">
        <button class="btn-primary" @click="copy(secret)">复制令牌</button>
        <button class="btn-secondary" @click="secret = ''">隐藏明文</button>
      </div>
    </section>
    <section class="trae-panel">
      <h2>接入 TRAE</h2>
      <div class="trae-actions">
        <button class="btn-secondary" @click="copy(config)">复制 TRAE MCP 配置</button>
        <button class="btn-secondary" @click="copy(login)">复制 CLI 登录命令</button>
        <button class="btn-secondary" @click="copy('ai-asset sync --project PROJECT_SLUG')">复制项目同步命令</button>
      </div>
      <p>将配置保存到 <code>.trae/mcp.json</code>。MCP 调用需要选择 MCP 读取权限。</p>
      <pre>{{ visibleConfig }}</pre>
    </section>
    <section class="trae-panel">
      <h2>我的令牌</h2>
      <p v-if="loading">正在加载令牌…</p>
      <p v-else-if="!tokens.length">暂无令牌。</p>
      <ul v-else class="trae-list">
        <li v-for="token in tokens" :key="token.id">
          <div class="trae-actions"><strong>{{ token.name }}</strong><code>{{ token.tokenPrefix }}…</code>
            <span class="trae-chip">{{ labels[token.status] }}</span>
            <button v-if="token.status !== 'REVOKED'" class="btn-secondary" :disabled="busy" @click="revoke(token)">吊销</button>
          </div>
          <p>{{ token.scopes.join('、') }}</p>
          <small>到期 {{ formatDate(token.expiresAt, '不限') }} · 最后使用 {{ formatDate(token.lastUsedAt, '尚未使用') }}</small>
        </li>
      </ul>
    </section>
  </MainLayout>
</template>
<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import MainLayout from '../components/MainLayout.vue'
import { governanceApi, type Token } from '../api/governance'
import { copyText, mcpConfig, shellArg } from '../lib/trae'
import { useDialog } from '../composables/useDialog'

const { confirm } = useDialog()
const options = [{ id: 'assets:read', label: '资产读取' }, { id: 'projects:read', label: '项目读取' },
  { id: 'mcp:read', label: 'MCP 读取' }, { id: 'assets:publish', label: '资产发布' }]
const labels = { ACTIVE: '有效', EXPIRED: '已过期', REVOKED: '已吊销' }
const scopes = ref(options.slice(0, 3).map(item => item.id))
const days = ref<number | null>(90)
const name = ref('')
const secret = ref('')
const tokens = ref<Token[]>([])
const error = ref('')
const message = ref('')
const busy = ref(false)
const loading = ref(true)
const config = computed(() => mcpConfig(window.location.origin, secret.value || 'YOUR_PAT'))
const visibleConfig = computed(() => mcpConfig(window.location.origin, 'YOUR_PAT'))
const login = computed(() => 'ai-asset login --url ' + shellArg(window.location.origin) + ' --token ' + shellArg(secret.value || 'YOUR_PAT'))
const formatDate = (value: string | null, fallback: string) => value ? new Date(value).toLocaleString('zh-CN') : fallback

async function action(task: () => Promise<void>) {
  error.value = ''
  message.value = ''
  try { await task() } catch (err) { error.value = err instanceof Error ? err.message : '操作未完成' }
}
async function reload() {
  tokens.value = await governanceApi.tokens()
}
onMounted(async () => { await action(reload); loading.value = false })
async function create() {
  busy.value = true
  secret.value = ''
  await action(async () => {
    const token = await governanceApi.token({ name: name.value, scopes: scopes.value, expiresInDays: days.value })
    secret.value = token.plainTextToken || ''
    name.value = ''
    await reload()
    message.value = '令牌已创建'
  })
  busy.value = false
}
async function revoke(token: Token) {
  if (!await confirm({ message: '吊销后，仍在使用此令牌的 TRAE 和 CLI 将无法访问平台。' })) return
  busy.value = true
  await action(async () => { await governanceApi.revoke(token.id); secret.value = ''; await reload(); message.value = '令牌已吊销' })
  busy.value = false
}
async function copy(value: string) {
  await action(async () => { await copyText(value); message.value = '已复制到剪贴板' })
}
</script>
<style scoped>
.token-scopes { border: 0; padding: 0; margin-block: 16px; display: flex; flex-wrap: wrap; gap: 8px 18px; }
.token-scopes label { display: flex; align-items: center; }
.token-scopes legend { margin-bottom: 8px; }
</style>
