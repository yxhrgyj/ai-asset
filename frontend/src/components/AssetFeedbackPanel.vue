<template>
  <section class="trae-panel">
    <h2>资产反馈</h2>
    <div class="trae-actions">
      <button class="btn-secondary" :aria-pressed="feed?.upvoted || false" :disabled="busy || !feed"
        @click="vote">{{ feed?.upvoted ? '取消有用' : '有用' }} · {{ feed?.upvotes ?? 0 }}</button>
      <button class="btn-secondary" @click="open('COMMENT')">发表评论</button>
      <button class="btn-secondary" @click="open('OUTDATED_REPORT')">报告已失效</button>
    </div>
    <p v-if="error" class="trae-error" role="alert">{{ error }}</p>
    <p v-if="message" class="trae-message" role="status">{{ message }}</p>
    <form v-if="kind" @submit.prevent="submit">
      <label>{{ kind === 'COMMENT' ? '评论内容' : '失效原因' }}<textarea v-model.trim="content" required maxlength="4000" rows="3"></textarea></label>
      <div class="trae-actions"><button class="btn-primary" :disabled="busy || !content">提交反馈</button>
        <button type="button" class="btn-secondary" @click="kind = undefined">取消</button></div>
    </form>
    <ul v-if="feed?.items.length" class="trae-list">
      <li v-for="entry in feed.items" :key="entry.id">
        <div class="trae-actions"><strong>{{ entry.author }}</strong><small>{{ new Date(entry.createdAt).toLocaleDateString('zh-CN') }}</small>
          <span v-if="entry.versionNo" class="trae-chip">v{{ entry.versionNo }}</span>
          <span v-if="entry.kind === 'OUTDATED_REPORT'" class="trae-chip">{{ entry.status === 'OPEN' ? '失效待处理' : '失效已处理' }}</span>
        </div>
        <p class="feedback-content">{{ entry.content }}</p>
        <button v-if="canResolve && entry.kind === 'OUTDATED_REPORT' && entry.status === 'OPEN'"
          class="btn-secondary" :disabled="busy" @click="resolve(entry.id)">标记已处理</button>
      </li>
    </ul>
    <p v-else-if="feed">暂无评论或失效上报。</p>
    <button v-if="hasMore" class="btn-secondary" :disabled="busy" @click="more">加载更多反馈</button>
  </section>
</template>
<script setup lang="ts">
import { ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { governanceApi, type FeedbackView, type Feedback } from '../api/governance'
import { useAuthStore } from '../stores/auth'
const props = defineProps<{ assetId: string; version: number; canResolve?: boolean }>()
const auth = useAuthStore(), route = useRoute(), router = useRouter()
const feed = ref<FeedbackView>()
const content = ref('')
const kind = ref<Feedback['kind']>()
const busy = ref(false), hasMore = ref(false), error = ref(''), message = ref('')
let page = 0
let sequence = 0
async function action(task: () => Promise<void>) {
  busy.value = true; error.value = ''; message.value = ''
  try { await task() } catch (err) { error.value = err instanceof Error ? err.message : '反馈操作失败' }
  finally { busy.value = false }
}
async function reload() {
  const revision = ++sequence
  const next = await governanceApi.feedback(props.assetId)
  if (revision !== sequence) return
  page = 0
  feed.value = next
  hasMore.value = next.items.length === 50
}
watch(() => [props.assetId, props.version, auth.user?.id], () => {
  kind.value = undefined; content.value = ''; feed.value = undefined
  void action(reload)
}, { immediate: true })
async function loggedIn() {
  if (auth.user) return true
  await router.push({ path: '/login', query: { returnUrl: route.fullPath } })
  return false
}
async function open(selected: Feedback['kind']) { if (await loggedIn()) kind.value = selected }
async function vote() {
  if (!await loggedIn() || !feed.value) return
  const desired = !feed.value.upvoted
  await action(async () => {
    const voted = await governanceApi.vote(props.assetId, desired)
    if (feed.value) feed.value = { ...feed.value, ...voted }
  })
}
async function more() {
  await action(async () => {
    const next = await governanceApi.feedback(props.assetId, page + 1)
    page++
    if (feed.value) feed.value.items.push(...next.items)
    hasMore.value = next.items.length === 50
  })
}
async function submit() {
  if (!kind.value) return
  const selected = kind.value
  await action(async () => {
    await governanceApi.submit(props.assetId, { kind: selected, content: content.value, versionNo: props.version })
    content.value = ''; kind.value = undefined; await reload()
    message.value = '反馈已提交'
  })
}
async function resolve(id: string) {
  await action(async () => { await governanceApi.resolve(props.assetId, id); await reload(); message.value = '已标记处理' })
}
</script>
<style scoped>
.feedback-content { white-space: pre-wrap; }
</style>
