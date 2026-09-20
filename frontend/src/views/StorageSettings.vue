<template>
  <div class="storage-page">
    <header class="storage-header">
      <h1>附件存储</h1>
      <p>配置 NAS 目录，让新上传的附件直接保存到共享存储。</p>
    </header>

    <p v-if="loading" class="storage-card" role="status">正在读取存储配置…</p>
    <div v-else-if="loadError" class="storage-card storage-load-error" role="alert">
      <p>{{ loadError }}</p>
      <button type="button" class="storage-button secondary" @click="loadSettings">重新加载</button>
    </div>

    <template v-else-if="settings">
      <section class="storage-card current-storage" aria-labelledby="current-storage-title">
        <div class="current-heading">
          <h2 id="current-storage-title"><HardDrive :size="18" aria-hidden="true" />当前存储位置</h2>
          <span class="storage-badge" :class="{ configured: settings.configured }">
            {{ settings.configured ? '自定义目录已启用' : '使用默认目录' }}
          </span>
        </div>
        <code class="current-path" data-testid="current-storage-path">{{ settings.path }}</code>
        <p v-if="settings.updatedAt" class="storage-muted">上次保存：{{ formatTime(settings.updatedAt) }}</p>
        <p v-else class="storage-muted">保存 NAS 路径后立即生效，无需重启服务。</p>
      </section>

      <div class="storage-grid">
        <section class="storage-card" aria-labelledby="storage-form-title">
          <h2 id="storage-form-title">配置 NAS 路径</h2>
          <p class="section-description">填写后端服务器能够访问的目录，保存时会再次验证读写权限。</p>
          <form @submit.prevent="saveSettings" :aria-busy="busy">
            <fieldset :disabled="busy">
              <label for="nas-path">NAS 路径</label>
              <input
                id="nas-path"
                v-model="path"
                type="text"
                :placeholder="pathExample"
                maxlength="2048"
                autocomplete="off"
                spellcheck="false"
                required
                aria-describedby="nas-path-hint"
                @input="clearFeedback"
              />
              <p id="nas-path-hint" class="field-hint">目录需提前创建，并授予后端运行账号读写权限。</p>
              <div class="storage-actions">
                <button type="button" class="storage-button secondary" :disabled="!path.trim()" @click="testPath">
                  <FolderCheck :size="16" aria-hidden="true" />{{ testing ? '正在测试…' : '测试读写' }}
                </button>
                <button type="submit" class="storage-button primary" :disabled="!path.trim()">
                  {{ saving ? '验证并保存中…' : '保存并启用' }}
                </button>
              </div>
            </fieldset>
            <p v-if="error" class="storage-feedback error" role="alert">{{ error }}</p>
            <div v-if="success" class="storage-feedback success" role="status">
              <p>{{ success }}</p>
              <p v-if="testedPath" class="tested-path">已测试目录：<code>{{ testedPath }}</code></p>
            </div>
          </form>
          <div class="history-note">
            <h3>已有附件继续可用</h3>
            <p>切换仅影响新上传的附件。历史附件仍从原目录读取，请保持原目录可访问；系统不会自动搬移文件。</p>
          </div>
          <details v-if="settings.historicalPaths.length" class="storage-history">
            <summary>查看历史存储目录（{{ settings.historicalPaths.length }}）</summary>
            <ul>
              <li v-for="historicalPath in settings.historicalPaths" :key="historicalPath"><code>{{ historicalPath }}</code></li>
            </ul>
          </details>
        </section>

        <aside class="storage-card storage-help" aria-labelledby="storage-help-title">
          <h2 id="storage-help-title">路径怎么填</h2>
          <p>填写的是后端服务器上的路径。共享账号和挂载权限在服务器上配置。</p>
          <h3>Windows 共享目录</h3>
          <code>{{ windowsExample }}</code>
          <p>推荐使用 UNC 共享路径。映射盘符只有在后端运行账号下可见时才能使用。</p>
          <h3>Linux / 容器挂载目录</h3>
          <code>/mnt/nas/ai-assets</code>
          <p>先把 NAS 挂载到服务器；使用 Docker 时，填写容器内的挂载路径。</p>
          <p class="storage-help-footer">NAS 中会生成存储标记文件，请一并保留。连接异常时，上传会报错，恢复挂载后可重试。</p>
        </aside>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { FolderCheck, HardDrive } from '@lucide/vue'
import { storageApi, type StorageSettings } from '../api/storage'

const settings = ref<StorageSettings | null>(null)
const loading = ref(true)
const loadError = ref('')
const path = ref('')
const testing = ref(false)
const saving = ref(false)
const error = ref('')
const success = ref('')
const testedPath = ref('')
const windowsExample = '\\\\NAS\\共享目录\\ai-assets'
const busy = computed(() => testing.value || saving.value)
const pathExample = computed(() => settings.value?.serverPlatform === 'WINDOWS' ? windowsExample : '/mnt/nas/ai-assets')

function message(cause: unknown, fallback: string) {
  return cause instanceof Error ? cause.message : fallback
}

function clearFeedback() {
  error.value = ''
  success.value = ''
  testedPath.value = ''
}

async function loadSettings() {
  loading.value = true
  loadError.value = ''
  try {
    settings.value = await storageApi.get()
    path.value = settings.value.path
  } catch (cause) {
    loadError.value = message(cause, '存储配置加载失败，请重试')
  } finally {
    loading.value = false
  }
}

async function testPath() {
  if (busy.value || !path.value.trim()) return
  clearFeedback()
  testing.value = true
  try {
    const result = await storageApi.test(path.value.trim())
    testedPath.value = result.path
    success.value = `${result.message}。测试不会修改当前配置。`
  } catch (cause) {
    error.value = message(cause, '读写测试失败，请检查 NAS 路径和权限')
  } finally {
    testing.value = false
  }
}

async function saveSettings() {
  if (busy.value || !path.value.trim()) return
  clearFeedback()
  saving.value = true
  try {
    settings.value = await storageApi.save(path.value.trim())
    path.value = settings.value.path
    success.value = '配置已保存并立即生效，新上传的附件将写入此目录。'
  } catch (cause) {
    error.value = message(cause, '保存失败，请检查 NAS 路径和权限后重试')
  } finally {
    saving.value = false
  }
}

function formatTime(value: string) {
  return new Date(value).toLocaleString('zh-CN')
}

onMounted(loadSettings)
</script>

<style scoped>
.storage-page { max-width: 1160px; }
.storage-header { margin-bottom: 24px; }
.storage-header h1 { font-size: 24px; font-weight: 600; margin-bottom: 4px; }
.storage-header p, .section-description, .storage-help p, .history-note p { color: var(--color-text-secondary); }
.storage-card { min-width: 0; padding: 24px; border: 1px solid var(--color-border); border-radius: 8px; background: var(--color-bg-1); }
.storage-card h2 { display: flex; align-items: center; gap: 8px; font-size: 16px; font-weight: 600; }
.current-storage { margin-bottom: 20px; }
.current-heading { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex-wrap: wrap; }
.storage-badge { padding: 3px 10px; border-radius: 4px; font-size: 12px; color: var(--color-text-secondary); background: var(--color-bg-3); }
.storage-badge.configured { background: #e8f7f0; color: #086b50; }
.current-path { display: block; margin: 16px 0 8px; font-size: 14px; }
code { font-family: Consolas, 'Microsoft YaHei', monospace; overflow-wrap: anywhere; }
.storage-muted, .field-hint { font-size: 12px; color: var(--color-text-secondary); }
.storage-grid { display: grid; grid-template-columns: minmax(0, 2fr) minmax(240px, 1fr); gap: 20px; align-items: start; }
.section-description { margin: 8px 0 24px; }
fieldset { border: 0; padding: 0; min-width: 0; }
label { display: block; font-weight: 500; margin-bottom: 8px; }
input { width: 100%; min-width: 0; height: 44px; padding: 10px 12px; border: 1px solid #c9cdd4; border-radius: 4px; font-family: Consolas, 'Microsoft YaHei', monospace; }
input:focus-visible { outline: 2px solid #086b50; outline-offset: 2px; }
.field-hint { margin-top: 8px; }
.storage-actions { display: flex; flex-wrap: wrap; gap: 12px; margin-top: 24px; }
.storage-button { display: inline-flex; justify-content: center; align-items: center; gap: 8px; min-height: 40px; padding: 9px 18px; border-radius: 4px; border: 1px solid transparent; font-size: 14px; line-height: 20px; }
.storage-button.primary { color: white; background: #086b50; }
.storage-button.primary:hover { background: #074d3d; }
.storage-button.secondary { color: var(--color-text-primary); border-color: #c9cdd4; background: white; }
.storage-button.secondary:hover { background: var(--color-bg-2); }
.storage-button:disabled, fieldset:disabled .storage-button { opacity: .55; cursor: wait; }
.storage-button:disabled { cursor: not-allowed; }
input:disabled { background: var(--color-bg-2); }
.storage-feedback { padding: 12px; margin-top: 16px; border-radius: 4px; overflow-wrap: anywhere; }
.storage-feedback.error { background: #fff0f0; color: #b42318; }
.storage-feedback.success { background: #e8f7f0; color: #086b50; }
.tested-path { font-size: 12px; margin-top: 4px; }
.history-note { margin-top: 28px; padding-top: 20px; border-top: 1px solid var(--color-border); }
.history-note h3, .storage-help h3 { font-size: 14px; font-weight: 600; margin-bottom: 6px; }
.history-note p { font-size: 13px; }
.storage-history { margin-top: 16px; font-size: 13px; }
.storage-history summary { color: #086b50; cursor: pointer; }
.storage-history ul { padding-left: 18px; margin-top: 8px; }
.storage-history li { margin-top: 6px; }
.storage-help > p { font-size: 13px; margin-top: 10px; }
.storage-help h3 { margin-top: 24px; }
.storage-help > code { display: block; padding: 10px 12px; background: var(--color-bg-2); border-radius: 4px; font-size: 12px; }
.storage-help .storage-help-footer { padding-top: 16px; margin-top: 20px; border-top: 1px solid var(--color-border); }
.storage-load-error p { margin-bottom: 16px; color: #b42318; }
@media (max-width: 960px) {
  .storage-grid { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 540px) {
  .storage-header h1 { font-size: 22px; }
  .storage-card { padding: 16px; }
  .storage-actions { flex-direction: column; }
  .storage-button { width: 100%; }
}
</style>
