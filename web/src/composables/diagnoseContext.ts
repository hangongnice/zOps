import type { ComputedRef, InjectionKey, Ref } from 'vue'
import type { ApprovalModeOption, FullAutoAccessSummary } from '@/api/setting'
import type { UsageStat } from '@/api/agent'
import type { PanelRole } from '@/api/panel'
import type { ComposerAttachment } from '@/composables/useAttachments'
import type { DisplayMode } from '@/composables/useDiagnosePreferences'

/**
 * 诊断台页面上下文：输入区组件需要读写大量页面级状态（主机、模型、模式、专家等）。
 * 逐个传 props 会超过 40 个，因此用 provide/inject 传递同一个页面上下文。
 * 键集合与 DiagnoseView 的 provide 一一对应，类型以页面实际声明为准。
 */
export interface DiagnoseContext {
  input: Ref<string>
  attachments: Ref<ComposerAttachment[]>
  hasTarget: ComputedRef<boolean>
  slashOpen: Ref<boolean>
  slashItems: ComputedRef<Array<{ label: string; prompt: string; deploy?: boolean }>>
  displayMode: Ref<DisplayMode>
  /** 当前场景：诊断会话固定只读，部署会话才允许改主机 */
  currentScene: ComputedRef<'DIAGNOSE' | 'DEPLOY'>
  pickScene: (scene: 'DIAGNOSE' | 'DEPLOY') => void
  approvalMode: Ref<string>
  permissionModes: Ref<ApprovalModeOption[]>
  fullAutoAccess?: Ref<FullAutoAccessSummary | null>
  currentModel: Ref<string>
  modelList: Ref<string[]>
  modelListLoading: Ref<boolean>
  modelLoadError: Ref<string>
  modelIssue: Ref<string>
  loadModelSettings: () => Promise<void>
  speechEnabled: Ref<boolean>
  searchEnabled: Ref<boolean>
  searchSaving: Ref<boolean>
  searchBlockedReason: ComputedRef<string>
  toggleSearch: () => void
  speechScope: ComputedRef<string>
  showPlusMenu: Ref<boolean>
  menuSection: Ref<'expert' | null>
  expertQuery: Ref<string>
  expertResults: ComputedRef<PanelRole[]>
  summonedExpert: Ref<string>
  collabMode: Ref<'SOLO' | 'PANEL'>
  collaborationChanging: Ref<boolean>
  setCollaboration: (enabled: boolean) => void
  liveUsage: Ref<UsageStat | null>
  enhancing: Ref<boolean>
  enhancedOriginal: Ref<string | null>
  running: Ref<boolean>
  sessionLoading: Ref<boolean>
  sendBusy: ComputedRef<boolean>
  stopping: Ref<boolean>
  inputRef: Ref<HTMLTextAreaElement | null>
  thinkingIndex: Ref<number>
  thinkingOptions: ReadonlyArray<{ value: string; label: string }>
  /** Composer 不解构也必须保留：页面其它位置仍可能读取 */
  thinkingLabel: ComputedRef<string>
  setThinkingIndex: (index: number) => void
  removeAttachment: (index: number) => void
  onComposerInput: () => void
  onComposerKeydown: (event: KeyboardEvent) => void
  pickSlash: (item: { prompt: string; deploy?: boolean }) => void
  setDisplayMode: (mode: DisplayMode) => void
  pickPermissionMode: (mode: string) => void
  pickModel: (model: string) => void
  pickFile: () => void
  addFiles: (files: FileList | File[]) => Promise<void>
  summonExpert: (role: PanelRole) => void
  goExperts: () => void
  clearSummon: () => void
  enhance: () => void
  undoEnhance: () => void
  send: (text?: string) => void
  stopRun: () => void
}

export const DIAGNOSE_CTX: InjectionKey<DiagnoseContext> = Symbol('diagnose-ctx')
