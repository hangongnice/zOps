/** 与后端 ContentFingerprint v1 一致，峰值只读取一个 8MiB 块。 */
export async function contentFingerprint(file: File, signal?: AbortSignal): Promise<string> {
  const hashes: Uint8Array[] = []
  for (let from = 0; from < file.size; from += 8 * 1024 * 1024) {
    if (signal?.aborted) throw new Error('已取消上传')
    const blob = file.slice(from, Math.min(file.size, from + 8 * 1024 * 1024))
    const bytes = await new Promise<ArrayBuffer>((resolve, reject) => {
      const reader = new FileReader()
      reader.onload = () => resolve(reader.result as ArrayBuffer)
      reader.onerror = () => reject(new Error('读取文件摘要失败'))
      reader.readAsArrayBuffer(blob)
    })
    hashes.push(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)))
  }
  if (signal?.aborted) throw new Error('已取消上传')
  const combined = new Uint8Array(hashes.length * 32)
  hashes.forEach((hash, index) => combined.set(hash, index * 32))
  const digest = await crypto.subtle.digest('SHA-256', combined)
  return [...new Uint8Array(digest)].map((v) => v.toString(16).padStart(2, '0')).join('')
}
