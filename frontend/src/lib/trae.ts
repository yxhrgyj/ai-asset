export async function copyText(value: string) {
  if (navigator.clipboard && window.isSecureContext) {
    await navigator.clipboard.writeText(value)
    return
  }
  const field = document.createElement('textarea')
  const focused = document.activeElement as HTMLElement | null
  field.value = value
  field.readOnly = true
  field.style.position = 'fixed'
  field.style.opacity = '0'
  document.body.append(field)
  field.select()
  try {
    if (!document.execCommand('copy')) throw new Error('浏览器未允许复制，请手动选择并复制')
  } finally {
    field.remove()
    focused?.focus()
  }
}

export function shellArg(value: string) {
  if (value && !/[^A-Za-z0-9_.:/@-]/u.test(value)) return value
  return "'" + value.replace(/'/g, "'\\''") + "'"
}

export function mcpConfig(url: string, token: string) {
  return JSON.stringify({ mcpServers: { 'company-ai-assets': {
    command: 'ai-asset', args: ['mcp-stdio'], env: { AI_ASSET_URL: url, AI_ASSET_TOKEN: token }
  } } }, null, 2)
}

export function showDownload(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  a.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export async function downloadFile(url: string, filename: string) {
  const response = await fetch(url, { credentials: 'include' })
  if (!response.ok) {
    const error = await response.json().catch(() => ({}))
    throw new Error(error.message || '下载失败，请稍后重试')
  }
  showDownload(await response.blob(), filename)
  return response.headers.get('X-Asset-Warning')
}
