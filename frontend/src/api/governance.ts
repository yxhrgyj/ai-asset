import { apiClient } from './client'
import type { Asset, AssetScope } from './asset'

export interface Finding {
  severity: 'BLOCK' | 'WARN'
  ruleId: string
  filePath: string
  line: number
  message: string
}
export interface Scan { result: 'PASS' | 'WARN' | 'BLOCK'; findings: Finding[] }
export interface RuleItem {
  ruleKey: string
  title: string
  body: string
  level: 'REQUIRED' | 'RECOMMENDED'
  pathGlobs: string[]
  sortOrder: number
}
interface Change { key: string; change: 'ADDED' | 'REMOVED' | 'MODIFIED' }
export interface VersionDiff { fromBody: string | null; toBody: string | null; files: Change[]; ruleItems: Change[] }
export interface Feedback {
  id: string
  versionNo: number | null
  kind: 'COMMENT' | 'OUTDATED_REPORT'
  content: string
  status: 'OPEN' | 'RESOLVED'
  author: string
  createdAt: string
}
export interface Vote { upvotes: number; upvoted: boolean }
export interface FeedbackView extends Vote { items: Feedback[] }
export interface ProjectBinding {
  id: string
  assetId: string
  assetVersionId: string
  asset: Asset
  versionNo: number
  latestVersionNo: number | null
  outdated: boolean
  enabled: boolean
}
export interface ManifestRule {
  assetId: string
  slug: string
  scope: AssetScope
  versionNo: number
  latestVersionNo: number | null
  outdated: boolean
}
export interface Governance {
  channels: { channel: 'WEB' | 'CLI' | 'MCP'; count: number }[]
  projects: { linkedProjects: number; outdatedProjects: number }
  pendingCount: number
  reports: { id: string; assetId: string; assetName: string; content: string; createdAt: string }[]
}
export interface Token {
  id: string
  name: string
  tokenPrefix: string
  scopes: string[]
  expiresAt: string | null
  lastUsedAt: string | null
  status: 'ACTIVE' | 'EXPIRED' | 'REVOKED'
  plainTextToken?: string
}

export const governanceApi = {
  rules: (id: string, version: number) => apiClient.get<RuleItem[]>('/assets/' + id + '/rule-items?versionNo=' + version),
  saveRules: (id: string, items: RuleItem[]) => apiClient.put<RuleItem[]>('/assets/' + id + '/draft/rule-items', items),
  parse: (id: string) => apiClient.post<RuleItem[]>('/assets/' + id + '/draft/parse-rules'),
  scan: (id: string) => apiClient.post<Scan>('/assets/' + id + '/draft/scan'),
  report: (id: string, version: number) => apiClient.get<Scan | undefined>('/assets/' + id + '/security-scan?versionNo=' + version),
  diff: (id: string, from: number, to: number) => apiClient.get<VersionDiff>(
    '/assets/' + id + '/diff?fromVersion=' + from + '&toVersion=' + to),
  feedback: (id: string, page = 0) => apiClient.get<FeedbackView>('/assets/' + id + '/feedbacks?page=' + page),
  submit: (id: string, data: { kind: Feedback['kind']; content: string; versionNo: number }) =>
    apiClient.post<{ id: string }>('/assets/' + id + '/feedbacks', data),
  resolve: (id: string, feedbackId: string) => apiClient.post<void>('/assets/' + id + '/feedbacks/' + feedbackId + '/resolve'),
  vote: (id: string, upvoted: boolean) => apiClient.post<Vote>('/assets/' + id + '/upvote', { upvoted }),
  bindings: (id: string) => apiClient.get<ProjectBinding[]>('/projects/' + id + '/assets'),
  bind: (id: string, assetVersionId: string) => apiClient.post<ProjectBinding>('/projects/' + id + '/assets', { assetVersionId }),
  unbind: (id: string, versionId: string) => apiClient.delete('/projects/' + id + '/assets/' + versionId),
  upgrade: (id: string, assetId: string, kind: 'assets' | 'rules') =>
    apiClient.put('/projects/' + id + '/' + kind + '/' + assetId + '/upgrade', {}),
  manifest: (id: string) => apiClient.get<{ rules: ManifestRule[] }>('/projects/' + id + '/manifest'),
  stats: () => apiClient.get<Governance>('/statistics/governance'),
  tokens: () => apiClient.get<Token[]>('/tokens'),
  token: (body: { name: string; scopes: string[]; expiresInDays: number | null }) => apiClient.post<Token>('/tokens', body),
  revoke: (id: string) => apiClient.delete('/tokens/' + id)
}
