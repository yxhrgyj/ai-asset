import { apiClient } from './client.ts'

export interface StorageSettings {
  path: string
  configured: boolean
  serverPlatform: 'WINDOWS' | 'POSIX'
  historicalPaths: string[]
  updatedAt: string | null
}

export interface StorageProbe {
  path: string
  message: string
  checkedAt: string
}

export const storageApi = {
  get: () => apiClient.get<StorageSettings>('/admin/storage'),
  test: (path: string) => apiClient.post<StorageProbe>('/admin/storage/test', { path }),
  save: (path: string) => apiClient.put<StorageSettings>('/admin/storage', { path })
}
