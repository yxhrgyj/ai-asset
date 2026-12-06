<template>
  <MainLayout>
    <div class="tokens-page">
      <header class="tokens-head">
        <div>
          <h1>个人访问令牌</h1>
          <p class="tokens-sub">用于 TRAE MCP 直连与 `ai-asset` CLI 同步、发版鉴权，支持随时单独吊销。</p>
        </div>
      </header>
      <p v-if="message" class="trae-message" role="status">{{ message }}</p>
      <p v-if="error" class="trae-error" role="alert">{{ error }}</p>

      <section class="trae-panel">
        <h2>新建令牌</h2>
        <form @submit.prevent="create">
          <div class="trae-grid">
            <label>令牌名称<input v-model.trim="name" required maxlength="80" placeholder="例如：TRAE 本机开发" autocomplete="off"></label>
            <label>有效期
              <select v-model="days"><option :value="30">30 天</option><option :value="90">90 天</option>
                <option :value="365">365 天</option><option :value="null">永不过期</option></select>
            </label>
          </div>
          <fieldset class="token-scopes">
            <legend>权限范围</legend>
            <label v-for="scope in options" :key="scope.id" class="scope-option">
              <input type="checkbox" v-model="scopes" :value="scope.id">
              <span>{{ scope.label }}</span>
            </label>
          </fieldset>
          <button class="btn-primary" :disabled="busy || !name || !scopes.length">创建令牌</button>
        </form>
      </section>

      <section v-if="secret" class="trae-panel trae-scan-card is-pass">
        <div class="trae-scan-head">
          <h2>新令牌已生成（仅展示一次）</h2>
          <button class="btn-secondary" @click="secret = ''">隐藏明文</button>
        </div>
        <p class="tokens-hint">请立即复制并妥善保存，离开本页后系统不再展示明文。</p>
        <div class="trae-terminal">
          <div class="trae-terminal-bar">
            <span class="trae-terminal-dots" aria-hidden="true"><i></i><i></i><i></i></span>
            <span class="trae-terminal-title">Personal Access Token</span>
            <button type="button" class="trae-terminal-copy" @click="copy(secret)">复制明文</button>
          </div>
          <pre>{{ secret }}</pre>
        </div>
      </section>

      <section class="trae-panel">
        <div class="tokens-guide-head">
          <div>
            <h2>30 秒接入 TRAE</h2>
            <p class="tokens-hint">将配置保存到项目 <code>.trae/mcp.json</code>，或在终端通过 CLI 一键同步项目规则与技能。</p>
          </div>
          <div class="trae-tabs" role="tablist" aria-label="接入方式">
            <button type="button" role="tab" :aria-selected="activeTab === 'mcp'" class="trae-tab" :class="{ 'is-active': activeTab === 'mcp' }" @click="activeTab = 'mcp'">TRAE MCP 配置</button>
            <button type="button" role="tab" :aria-selected="activeTab === 'login'" class="trae-tab" :class="{ 'is-active': activeTab === 'login' }" @click="activeTab = 'login'">CLI 登录</button>
            <button type="button" role="tab" :aria-selected="activeTab === 'sync'" class="trae-tab" :class="{ 'is-active': activeTab === 'sync' }" @click="activeTab = 'sync'">项目同步</button>
          </div>
        </div>
        <div class="trae-terminal">
          <div class="trae-terminal-bar">
            <span class="trae-terminal-dots" aria-hidden="true"><i></i><i></i><i></i></span>
            <span class="trae-terminal-title">{{ activeMeta.filename }}</span>
            <button type="button" class="trae-terminal-copy" @click="copy(activeMeta.copyValue)">一键复制</button>
          </div>
          <pre>{{ activeMeta.displayValue }}</pre>
        </div>
      </section>

      <section class="trae-panel">
        <h2>我的令牌</h2>
        <p v-if="loading" class="tokens-hint">正在加载令牌…</p>
        <p v-else-if="!tokens.length" class="tokens-hint">暂无令牌，请在上方创建第一枚个人访问令牌。</p>
        <ul v-else class="trae-list">
          <li v-for="token in tokens" :key="token.id" class="token-row">
            <div class="token-row-top">
              <div class="trae-actions">
                <strong>{{ token.name }}</strong>
                <code class="token-prefix">{{ token.tokenPrefix }}…</code>
                <span class="trae-status-pill" :class="`is-${token.status.toLowerCase()}`">{{ labels[token.status] }}</span>
              </div>
              <button v-if="token.status !== 'REVOKED'" class="btn-secondary" :disabled="busy" @click="revoke(token)">吊销</button>
            </div>
            <div class="token-row-meta">
              <div>
                <span v-for="scope in token.scopes" :key="scope" class="trae-chip">{{ scope }}</span>
              </div>
              <small>到期 {{ formatDate(token.expiresAt, '不限') }} · 最后使用 {{ formatDate(token.lastUsedAt, '尚未使用') }}</small>
            </div>
          </li>
        </ul>
      </section>
    </div>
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
const activeTab = ref<'mcp' | 'login' | 'sync'>('mcp')

const config = computed(() => mcpConfig(window.location.origin, secret.value || 'YOUR_PAT'))
const visibleConfig = computed(() => mcpConfig(window.location.origin, 'YOUR_PAT'))
const login = computed(() => 'ai-asset login --url ' + shellArg(window.location.origin) + ' --token ' + shellArg(secret.value || 'YOUR_PAT'))
const visibleLogin = computed(() => 'ai-asset login --url ' + shellArg(window.location.origin) + ' --token YOUR_PAT')
const syncCmd = 'ai-asset sync --project PROJECT_SLUG --target trae'

const activeMeta = computed(() => {
  if (activeTab.value === 'login') {
    return { filename: 'terminal · login', displayValue: visibleLogin.value, copyValue: login.value }
  }
  if (activeTab.value === 'sync') {
    return { filename: 'terminal · project sync', displayValue: syncCmd, copyValue: syncCmd }
  }
  return { filename: '.trae/mcp.json', displayValue: visibleConfig.value, copyValue: config.value }
})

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
.tokens-page { max-width: 1020px; }
.tokens-head h1 { margin: 0 0 6px; font-size: 24px; font-weight: 700; letter-spacing: -0.02em; }
.tokens-sub, .tokens-hint { margin: 0; color: #64748b; font-size: 13.5px; }
.tokens-guide-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.token-scopes { border: 0; padding: 0; margin-block: 16px; display: flex; flex-wrap: wrap; gap: 10px 14px; }
.token-scopes legend { margin-bottom: 8px; font-size: 13px; font-weight: 500; color: #334155; }
.scope-option { display: inline-flex !important; align-items: center; gap: 8px; padding: 7px 12px; border: 1px solid #e2e8f0; border-radius: 8px; background: #f8fafc; cursor: pointer; }
.scope-option:has(input:checked) { border-color: #6ee7b7; background: #ecfdf5; color: #065f46; }
.token-row { display: flex; flex-direction: column; gap: 10px; }
.token-row-top { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.token-prefix { padding: 2px 8px; border-radius: 6px; background: #f1f5f9; border: 1px solid #e2e8f0; font-size: 12px; color: #334155; }
.token-row-meta { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; color: #64748b; font-size: 12.5px; }
</style>
