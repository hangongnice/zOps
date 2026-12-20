import { ref, onScopeDispose, computed } from 'vue'
import { api, tell } from '../state'
import { ask } from '../ui'
import { routeId } from '../entityId'
import { imagePreview } from './imagePreview'
import { contentFingerprint } from '../contentFingerprint'
import { message } from '../api'
import type { Attachment } from './runtime'

export function useFiles() {
  const files = ref<Attachment[]>([]),
    progress = ref(''),
    picker = ref<HTMLInputElement>()
  const processing = computed(() => files.value.some((a) => a.parseStatus !== 'OK'))
  let stopped = false,
    timer = 0
  function schedule() {
    clearTimeout(timer)
    if (!stopped && files.value.some((f) => ['PARSING', 'STAGING'].includes(f.parseStatus)))
      timer = window.setTimeout(poll, 2500)
  }
  async function poll() {
    for (const file of files.value.filter((a) => ['PARSING', 'STAGING'].includes(a.parseStatus))) {
      if (stopped) return
      try {
        const fresh = await api().get<Attachment>('/attachments/' + file.id)
        file.parseStatus = fresh.parseStatus
      } catch {
        file.parseStatus = 'UNKNOWN'
      }
    }
    schedule()
  }
  function attach(file: Attachment) {
    if (!routeId(file.id) || files.value.length >= 4) {
      tell('每条消息最多添加 4 个有效附件')
      return
    }
    if (files.value.some((f) => String(f.id) === String(file.id))) {
      tell('已添加此附件')
      return
    }
    files.value.push(file)
    schedule()
  }
  const abort = new AbortController()
  onScopeDispose(() => {
    stopped = true
    abort.abort()
    clearTimeout(timer)
  })
  async function choose(e: Event) {
    const el = e.target as HTMLInputElement,
      list = Array.from(el.files || [])
    el.value = ''
    if (!list.length || progress.value) return
    if (files.value.length + list.length > 4) return tell('单次最多 4 个附件')
    if (list.some((f) => f.size <= 0 || f.size > 1024 ** 3)) return tell('请选择非空且不超过 1 GB 的附件')
    if (
      !(await ask(
        '上传到个人附件库？',
        list.map((f) => f.name).join('\n') +
          '\n请检查是否含密钥或其他敏感信息。移除草稿附件不会删除已上传的原件。',
        '上传'
      ))
    )
      return
    const c = api()
    for (const file of list) {
      if (stopped) return
      let id = '',
        committing = false
      try {
        progress.value = '检查 ' + file.name
        const image = /^image\/(png|jpe?g|webp|gif)$/i.test(file.type) ? await imagePreview(file) : undefined
        if (
          image &&
          image.length + files.value.reduce((s, f) => s + (f.image?.length || 0), 0) > 12 * 1024 ** 2
        )
          throw Error('图片预览合计过大，请减少图片数量')
        const contentHash = await contentFingerprint(file, abort.signal)
        if (stopped) return
        const r = await c.post<{ uploadId: string; totalChunks: number; chunkSize: number }>('/upload/init', {
          purpose: 'ATTACHMENT',
          fileName: file.name,
          fileSize: file.size,
          contentHash
        })
        if (!/^[0-9a-f-]{36}$/i.test(r.uploadId)) throw Error('上传标识无效')
        id = r.uploadId
        if (
          !Number.isSafeInteger(r.chunkSize) ||
          r.chunkSize < 1 ||
          r.totalChunks !== Math.ceil(file.size / r.chunkSize)
        )
          throw Error('无效的分片信息')
        for (let i = 0; i < r.totalChunks && !stopped; i++) {
          progress.value = '上传 ' + file.name + ' · ' + (i + 1) + '/' + r.totalChunks
          await c.chunk(id, i, file.slice(i * r.chunkSize, (i + 1) * r.chunkSize))
        }
        if (stopped) return
        progress.value = '正在处理 ' + file.name
        committing = true
        const result = await c.post<{ attachmentId: number; parseStatus: string }>(
          '/upload/' + id + '/complete',
          {},
          120000
        )
        if (!stopped)
          attach({
            id: result.attachmentId,
            fileName: file.name,
            size: file.size,
            parseStatus: image ? 'OK' : result.parseStatus,
            image
          })
      } catch (e) {
        if (!stopped) tell(message(e) + (committing ? '，请核对附件库' : ''))
        break
      } finally {
        progress.value = ''
        if (id && !committing && c.active)
          try {
            await c.remove('/upload/' + id)
          } catch {
            if (!stopped) tell('上传缓存状态待核对')
          }
      }
    }
  }
  return { files, progress, processing, picker, attach, choose }
}
