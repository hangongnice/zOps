import { workspacePath } from './workspace'

export interface DownloadedFile { blob: Blob; filename: string }

/** 下载接口保留 Cookie；错误响应必须显示错误，不能另存成一个假文件。 */
export async function requestDownload(path: string, params: Record<string, string | number | string[]> = {}, signal?: AbortSignal): Promise<DownloadedFile> {
  const query = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    for (const item of Array.isArray(value) ? value : [String(value)]) query.append(key, item)
  }
  const response = await fetch(`${workspacePath(`/api${path}`)}${query.size ? `?${query}` : ''}`, { credentials: 'include', signal })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    throw new Error(body?.message || `下载失败（${response.status}）`)
  }
  const blob = await response.blob()
  if (blob.type.startsWith('application/json') && blob.size < 65536) {
    const body = await blob.text().then((text) => JSON.parse(text)).catch(() => null)
    if (typeof body?.code === 'number' && body.code !== 0) throw new Error(body.message || '下载失败')
  }
  const disposition = response.headers.get('Content-Disposition') || ''
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition)?.[1]
  const plain = /filename="?([^";]+)/i.exec(disposition)?.[1]
  let filename = plain || 'download'
  if (encoded) {
    try { filename = decodeURIComponent(encoded) } catch { /* 使用普通文件名 */ }
  }
  return { blob, filename: filename.split(/[\\/]/).pop() || 'download' }
}

export function saveDownload(file: DownloadedFile) {
  const url = URL.createObjectURL(file.blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = file.filename
  document.body.append(anchor)
  anchor.click()
  anchor.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}
