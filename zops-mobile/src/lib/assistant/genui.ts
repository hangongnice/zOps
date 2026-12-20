/**
 * GenUI：让模型在回答里用一段 JSON 描述「可点击的选项卡片」，前端渲染成真实按钮。
 *
 * 协议（写在 ```genui 围栏里，模型只写 JSON）：
 *   {"type":"choice","title":"...","options":[{"label":"...","desc":"..."}]}
 *   {"type":"multi","title":"...","options":["A","B"],"submitLabel":"提交"}
 *   {"type":"form","title":"...","fields":[{"label":"版本","required":true}]}
 *
 * 设计原则：
 * · 支持用户回复和在对话中显式保存巡检策略；
 * · 白名单字段 + 长度上限，模型写错的部分静默丢弃，绝不让坏 JSON 把界面搞崩；
 * · 所有文本都走 Vue 插值渲染，不拼接 HTML、不执行脚本。
 */

export type GenUiTone = 'primary' | 'danger' | 'success' | 'ghost'

export interface GenUiOption {
  label: string
  /** 点击后实际发回去的文字；不写就用 label */
  value?: string
  desc?: string
  recommended?: boolean
  tone?: GenUiTone
}

export interface GenUiField {
  label: string
  placeholder?: string
  required?: boolean
  multiline?: boolean
}

export interface InspectionDraft {
  type: 'inspection'
  name: string
  hostIds: number[]
  focus: string
  cronExpr: string
  scheduleText: string
  mailNotify: boolean
}

export type GenUiSpec = InspectionDraft | GenUiChoice

export type GenUiChoice =
  | {
      type: 'choice' | 'actions'
      title?: string
      description?: string
      options: GenUiOption[]
      allowCustom?: boolean
      customPlaceholder?: string
    }
  | {
      type: 'multi'
      title?: string
      description?: string
      options: GenUiOption[]
      submitLabel?: string
    }
  | {
      type: 'form'
      title?: string
      description?: string
      fields: GenUiField[]
      submitLabel?: string
    }

const MAX_OPTIONS = 8
const MAX_FIELDS = 6
const MAX_LABEL = 200
const MAX_DESC = 300
const TONES: GenUiTone[] = ['primary', 'danger', 'success', 'ghost']

function str(v: unknown, max: number): string {
  if (typeof v !== 'string') return ''
  const s = v.trim()
  return s.length > max ? s.slice(0, max) : s
}

function bool(v: unknown): boolean {
  return v === true
}

function normalizeOption(raw: unknown): GenUiOption | null {
  if (typeof raw === 'string') {
    const label = str(raw, MAX_LABEL)
    return label ? { label } : null
  }
  if (!raw || typeof raw !== 'object') return null
  const o = raw as Record<string, unknown>
  const label = str(o.label ?? o.title ?? o.text, MAX_LABEL)
  if (!label) return null
  const tone = TONES.includes(o.tone as GenUiTone) ? (o.tone as GenUiTone) : undefined
  return {
    label,
    value: str(o.value, MAX_LABEL) || undefined,
    desc: str(o.desc ?? o.description, MAX_DESC) || undefined,
    recommended: bool(o.recommended),
    tone
  }
}

function normalizeField(raw: unknown): GenUiField | null {
  if (typeof raw === 'string') {
    const label = str(raw, MAX_LABEL)
    return label ? { label } : null
  }
  if (!raw || typeof raw !== 'object') return null
  const f = raw as Record<string, unknown>
  const label = str(f.label ?? f.name ?? f.title, MAX_LABEL)
  if (!label) return null
  return {
    label,
    placeholder: str(f.placeholder, MAX_DESC) || undefined,
    required: bool(f.required),
    multiline: bool(f.multiline)
  }
}

/**
 * 把围栏正文解析成规范化的 spec。
 * 结构不对就返回 null，由调用方决定回退成普通代码块。
 */
export function parseGenUiSpec(src: string): GenUiSpec | null {
  if (!src) return null
  let raw: unknown
  try {
    raw = JSON.parse(src.trim())
  } catch {
    return null
  }
  // 模型偶尔把根节点包成数组：第一个元素当主体
  if (Array.isArray(raw)) raw = raw[0]
  if (!raw || typeof raw !== 'object') return null
  const o = raw as Record<string, unknown>
  const type = String(o.type || '').toLowerCase()
  if (type === 'inspection') {
    const name = typeof o.name === 'string' ? o.name.trim() : ''
    const focus = typeof o.focus === 'string' ? o.focus.trim() : ''
    const cronExpr = typeof o.cronExpr === 'string' ? o.cronExpr.trim().replace(/\s+/g, ' ') : ''
    const hostIds = o.hostIds
    if (
      !name ||
      name.length > 120 ||
      !focus ||
      focus.length > 4000 ||
      cronExpr.length > 64 ||
      ![5, 6].includes(cronExpr.split(' ').length) ||
      !Array.isArray(hostIds) ||
      !hostIds.length ||
      !hostIds.every((id) => Number.isSafeInteger(id) && id > 0) ||
      (o.mailNotify !== undefined && typeof o.mailNotify !== 'boolean')
    )
      return null
    return {
      type,
      name,
      hostIds: [...new Set<number>(hostIds)].sort((a, b) => a - b),
      focus,
      cronExpr,
      scheduleText: str(o.scheduleText, 120),
      mailNotify: o.mailNotify !== false
    }
  }

  const options = Array.isArray(o.options)
    ? o.options
        .map(normalizeOption)
        .filter((x): x is GenUiOption => !!x)
        .slice(0, MAX_OPTIONS)
    : []
  const fields = Array.isArray(o.fields)
    ? o.fields
        .map(normalizeField)
        .filter((x): x is GenUiField => !!x)
        .slice(0, MAX_FIELDS)
    : []

  const common = {
    title: str(o.title, MAX_LABEL) || undefined,
    description: str(o.description ?? o.desc, MAX_DESC) || undefined
  }

  const resolved = type || (fields.length ? 'form' : options.length ? 'choice' : '')

  if (resolved === 'form') {
    if (!fields.length) return null
    return {
      type: 'form',
      ...common,
      fields,
      submitLabel: str(o.submitLabel, 40) || '提交'
    }
  }
  if (!options.length) return null
  if (resolved === 'multi' || resolved === 'checkbox') {
    return {
      type: 'multi',
      ...common,
      options,
      submitLabel: str(o.submitLabel, 40) || '提交'
    }
  }
  if (resolved === 'choice' || resolved === 'actions' || resolved === 'button') {
    return {
      type: resolved === 'actions' ? 'actions' : 'choice',
      ...common,
      options,
      allowCustom: bool(o.allowCustom),
      customPlaceholder: str(o.customPlaceholder, MAX_DESC) || undefined
    }
  }
  return null
}

/** 单选项点中后要发回模型的话。 */
export function choiceReply(option: GenUiOption): string {
  return option.value || option.label
}

/** 多选提交后要发回模型的话。 */
export function multiReply(options: GenUiOption[]): string {
  return `我选择：${options.map((o) => o.label).join('、')}`
}

/** 表单提交后要发回模型的话。 */
export function formReply(pairs: Array<{ label: string; value: string }>): string {
  return '提交信息：\n' + pairs.map((p) => `${p.label}：${p.value}`).join('\n')
}
