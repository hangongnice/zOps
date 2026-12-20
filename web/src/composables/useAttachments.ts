import { workspacePath } from '@/utils/workspace'
import { ref, watch, reactive, onScopeDispose, getCurrentScope } from 'vue'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { useChunkedUpload, formatBytes } from '@/composables/useChunkedUpload'
import { getAttachment } from '@/api/attachment'
import { imagePreview } from '@/utils/imagePreview'
import { toErrorText } from '@/api/http'

/** 附件：图片转 data URL 走多模态；其余文件分片上传，AI 需要时按需读取。 */
export interface ComposerAttachment {
  /** 本次选择的稳定标识，同名文件也可以单独取消。 */
  localId: number
  name: string
  kind: 'image' | 'document'
  /** 图片的 data URL。 */
  image?: string
  /** 上传完成后的附件 ID；没有它表示还在上传或上传失败。 */
  attachmentId?: number
  /** 上传进度 0-100。 */
  progress?: number
  uploading?: boolean
  /** 解析状态：OK / UNSUPPORTED / FAILED。 */
  parseStatus?: string
  /** 给用户看的一句话状态。 */
  note?: string
}

/** 一条消息最多带几个附件（与后端图片上限保持一致）。 */
const MAX_ATTACHMENTS = 4
export const MAX_ATTACHMENT_BYTES = 1024 * 1024 * 1024

/**
 * 单次发送的正文上限（字符数），**与后端 `ChatRequest.message` 的 @Size 完全一致**。
 *
 * <p>附件正文不再拼进消息：文档由附件工具按需读取，这里只限制用户手打的文字。
 */
export const MAX_MESSAGE_CHARS = 20000
/** 图片 data URL 合计上限：数据库会话字段是 MEDIUMTEXT（16MB），留足余量。 */
const MAX_IMAGE_CHARS_TOTAL = 12 * 1024 * 1024

/** 文件名只作为展示与标记用：去掉路径分隔符、换行、方括号，防止伪造附件标记。 */
export function safeFileName(name: string): string {
  return name.replace(/[\\/:*?"<>|\r\n[\]]/g, '_').slice(0, 80) || '附件'
}

function noteOf(status?: string): string {
  if (status === 'OK') return '已就绪'
  if (status === 'UNSUPPORTED') return '已保存（暂不支持解析）'
  if (status === 'FAILED') return '解析失败'
  if (status === 'PARSING' || status === 'STAGING') return '解析中…'
  return '已上传'
}

export function useAttachments() {
  let nextId = 0
  const tasks = new Map<ComposerAttachment, () => void>()
  let stopped = false
  const timers = new Map<ComposerAttachment, ReturnType<typeof setTimeout>>()
  if (getCurrentScope()) onScopeDispose(() => { stopped = true; for (const timer of timers.values()) clearTimeout(timer); timers.clear() })
  if (getCurrentScope()) onScopeDispose(() => { for (const cancel of tasks.values()) cancel(); tasks.clear() })
  const attachments = ref<ComposerAttachment[]>([])
  const fileInput = ref<HTMLInputElement | null>(null)

  async function addFiles(files: FileList | File[] | null | undefined) {
    if (!files || !files.length) return
    const list = Array.from(files)
    for (const f of list) {
      if (attachments.value.length >= MAX_ATTACHMENTS) {
        ElMessage.warning(`单次最多上传 ${MAX_ATTACHMENTS} 个附件`)
        return
      }
      if (/\.(png|jpe?g|webp|gif)$/i.test(f.name) || /^image\/(png|jpe?g|webp|gif)$/i.test(f.type)) {
        await pickImage(f)
      } else {
        await pickDocument(f)
      }
    }
  }

  async function onFilePicked(e: Event) {
    const el = e.target as HTMLInputElement
    const files = el.files ? Array.from(el.files) : []
    el.value = ''
    await addFiles(files)
  }

  async function pickImage(f: File) {
    // MIME 也验一道：扩展名可以随便改，浏览器给出的 type 至少能挡住明显不符的
    if (f.type && !/^image\/(png|jpe?g|webp|gif)$/i.test(f.type)) {
      ElMessage.warning('图片格式无效，请上传 PNG、JPG、GIF 或 WebP 格式的文件')
      return
    }
    const item = await pickDocument(f, 'image')
    if (!item) return
    try {
      const image = await imagePreview(f)
      const used = attachments.value.reduce((n, a) => n + (a.image?.length || 0), 0)
      if (used + image.length > MAX_IMAGE_CHARS_TOTAL) {
        item.kind = 'document'; item.note = '原图已保存（预览超出配额）'
        pollParse(item)
        return
      }
      item.image = image; item.parseStatus = 'OK'; item.note = '图片已就绪'
    } catch {
      item.kind = 'document'; item.note = '原图已保存（无法预览）'; pollParse(item)
    }
  }

  async function pickDocument(f: File, kind: 'image' | 'document' = 'document') {
    if (f.size > MAX_ATTACHMENT_BYTES) {
      // 超过 1GB 不在对话里传：分片上传再合并会长时间占用页面
      try {
        await ElMessageBox.confirm(
          `对话附件上限为 ${formatBytes(MAX_ATTACHMENT_BYTES)}，大文件请前往「文件管理」上传。`,
          '文件超出限制',
          { confirmButtonText: '前往文件管理', cancelButtonText: '取消', type: 'info' },
        )
        window.location.href = workspacePath('/host-exec')
      } catch {
        // 用户取消，留在当前页
      }
      return
    }

    const item = reactive<ComposerAttachment>({
      localId: ++nextId,
      name: safeFileName(f.name),
      kind,
      uploading: true,
      progress: 0,
    })
    attachments.value.push(item)

    const up = useChunkedUpload({ purpose: 'ATTACHMENT', maxBytes: MAX_ATTACHMENT_BYTES })
    tasks.set(item, up.cancel)
    const stop = watch(up.progress, (v) => {
      item.progress = v
    })
    try {
      const done = await up.start(f)
      if (stopped || !attachments.value.includes(item)) return
      if (!done?.attachmentId) {
        item.note = '上传失败'
        ElMessage.error(`${f.name} 上传失败`)
        return
      }
      item.attachmentId = done.attachmentId
      item.parseStatus = done.parseStatus
      item.note = noteOf(done.parseStatus)
      if (kind === 'document' && (done.parseStatus === 'PARSING' || done.parseStatus === 'STAGING')) pollParse(item)
      ElMessage.success(`已添加 ${f.name}`)
      return item
    } catch (e) {
      if (stopped || !attachments.value.includes(item)) return
      item.note = toErrorText(e, '上传中断，重新选择同一文件可续传')
      ElMessage.error(item.note)
    } finally {
      stop()
      tasks.delete(item)
      item.uploading = false
    }
  }

  function removeAttachment(index: number) {
    const item = attachments.value[index]
    if (item) { tasks.get(item)?.(); tasks.delete(item) }
    if (item) { clearTimeout(timers.get(item)); timers.delete(item) }
    attachments.value.splice(index, 1)
  }

  function pollParse(item: ComposerAttachment, attempts = 0) {
    if (stopped || attempts >= 120 || !attachments.value.includes(item)) return
    timers.set(item, setTimeout(async () => {
      timers.delete(item)
      if (stopped || !item.attachmentId) return
      try {
        const r = await getAttachment(item.attachmentId)
        if (r.code === 0) {
          item.parseStatus = r.data.parseStatus
          item.note = noteOf(item.parseStatus)
        }
      } catch { /* 瞬时断网不影响已经保存的附件 */ }
      if (item.parseStatus === 'PARSING' || item.parseStatus === 'STAGING') pollParse(item, attempts + 1)
    }, 3000))
  }

  return { attachments, fileInput, addFiles, onFilePicked, removeAttachment }
}
