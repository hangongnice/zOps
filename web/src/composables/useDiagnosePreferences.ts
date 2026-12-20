import { workspaceKey } from '@/utils/workspace'
import { ref, computed } from 'vue'
export type DisplayMode = 'compact' | 'standard' | 'detailed'
/**
 * 思考强度四档：低 / 中 / 高 / 最高。
 *
 * <p>不再提供「默认」这一档：以前的「默认」等于「什么都不传」，由各厂商自己决定，
 * 同一个问题在不同厂商上思考深度差异很大。现在默认落在「中」，显式可预期。
 * 顺序也是滑块与快捷键的推进方向。
 */
export const THINK_OPTIONS = [
  { value: 'low', label: '低' }, { value: 'medium', label: '中' },
  { value: 'high', label: '高' }, { value: 'max', label: '最高' },
] as const
const DEFAULT_THINK_INDEX = 1 // 中
const get = (key: string) => { try { return localStorage.getItem(workspaceKey(key)) || '' } catch { return '' } }
const save = (key: string, value: string) => { try { localStorage.setItem(workspaceKey(key), value) } catch { /* 隐私模式 */ } }

/** 只负责个人显示与思考偏好，不持有会话、网络连接或诊断业务状态。 */
export function useDiagnosePreferences() {
  const saved = get('aiops.displayMode')
  const displayMode = ref<DisplayMode>(saved === 'compact' || saved === 'detailed' ? saved : 'standard')
  const setDisplayMode = (value: DisplayMode) => { displayMode.value = value; save('aiops.displayMode', value) }
  const showProcess = computed(() => displayMode.value !== 'compact')
  const isDetailed = computed(() => displayMode.value === 'detailed')
  // 没存过、或存的是已废弃的「默认」档，都落到「中」
  const savedThink = THINK_OPTIONS.findIndex(option => option.value === get('aiops.thinkingLevel'))
  const thinkingIndex = ref(savedThink >= 0 ? savedThink : DEFAULT_THINK_INDEX)
  const thinkingValue = computed(() => THINK_OPTIONS[thinkingIndex.value]?.value || 'medium')
  const thinkingLabel = computed(() => THINK_OPTIONS[thinkingIndex.value]?.label || '中')
  function setThinkingIndex(index: number) {
    const next = Number.isFinite(index)
      ? Math.max(0, Math.min(THINK_OPTIONS.length - 1, Math.round(index)))
      : DEFAULT_THINK_INDEX
    thinkingIndex.value = next; save('aiops.thinkingLevel', THINK_OPTIONS[next].value)
  }
  function onThinkingHotkey(event: KeyboardEvent) {
    if (event.ctrlKey && !event.shiftKey && !event.altKey && (event.key === '.' || event.code === 'Period')) {
      event.preventDefault(); setThinkingIndex((thinkingIndex.value + 1) % THINK_OPTIONS.length)
    }
  }
  return { displayMode, setDisplayMode, showProcess, isDetailed, thinkingIndex, thinkingValue, thinkingLabel, setThinkingIndex, onThinkingHotkey }
}
