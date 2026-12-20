
export interface AuditFilterState {
  result: 'all' | 'allowed' | 'blocked'
  source: 'all' | 'AGENT' | 'MANUAL' | 'SCHEDULE' | 'INSPECT' | 'SYSTEM' | 'CONTAINER' | 'DATABASE' | 'HOSTINFO' | 'VM' | 'TOOLBOX'
  hostId: number | null
  /** 企业版：只看某个团队名下主机上的操作。 */
  teamId: number | null
  operator: string
  keyword: string

  from: string
  to: string
}

export function emptyFilters(): AuditFilterState {
  return {
    result: 'all',
    source: 'all',
    hostId: null,
    teamId: null,
    operator: '',
    keyword: '',
    from: '',
    to: ''
  }
}

function toIso(local: string): string {
  if (!local) return ''
  const d = new Date(local)
  return Number.isNaN(d.getTime()) ? '' : d.toISOString()
}

export function buildAuditQuery(
  f: AuditFilterState,
  isAdmin: boolean,
  page: number,
  size: number
): string {
  const p = new URLSearchParams()
  p.set('page', String(page))
  p.set('size', String(size))

  if (f.result !== 'all') p.set('result', f.result)
  if (f.source !== 'all') p.set('source', f.source)
  // 只认真正的数字：el-select 清空时发出的是 undefined（部分版本是空串），
  // 而 `!== null` 对它们都为真，会拼出 hostId=undefined 这种后端解析不了的参数。
  if (typeof f.hostId === 'number') p.set('hostId', String(f.hostId))
  if (typeof f.teamId === 'number') p.set('teamId', String(f.teamId))

  if (isAdmin && f.operator.trim()) p.set('operator', f.operator.trim())
  if (f.keyword.trim()) p.set('keyword', f.keyword.trim())

  const from = toIso(f.from)
  const to = toIso(f.to)
  if (from) p.set('from', from)
  if (to) p.set('to', to)

  return p.toString()
}
