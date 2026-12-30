import { watch } from 'vue'
import { epoch } from '../state'

// 运维问题可能含敏感日志，草稿只在当前登录的内存中保存。
export const drafts = new Map<string, { text: string; uncertain: boolean }>()
watch(epoch, () => drafts.clear(), { flush: 'sync' })
