export const fmt = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})
export const time = (ms: number | null) => (ms == null ? '—' : fmt.format(ms))

export function durationText(startMs: number | null, endMs: number | null): string {
  if (startMs == null || endMs == null || endMs < startMs) return ''
  const sec = Math.max(0, Math.round((endMs - startMs) / 1000))
  if (sec < 60) return `${sec} 秒`
  const min = Math.floor(sec / 60)
  const rem = sec % 60
  return rem ? `${min} 分 ${rem} 秒` : `${min} 分钟`
}

export function shortDigest(digest: string | undefined): string {
  if (!digest) return '—'
  if (digest.length <= 18) return digest
  return `${digest.slice(0, 12)}…${digest.slice(-6)}`
}

type StatusTone = 'success' | 'danger' | 'warning' | 'running' | 'info' | 'neutral'
export function runTone(status: string): StatusTone {
  switch (status) {
    case 'SUCCESS':
      return 'success'
    case 'RUNNING':
      return 'running'
    case 'REVIEW':
    case 'ROLLED_BACK':
    case 'UNKNOWN':
      return 'warning'
    case 'PENDING':
      return 'info'
    case 'FAILED':
    case 'ROLLBACK_ERR':
    case 'INTERRUPTED':
    case 'REJECTED':
      return 'danger'
    default:
      return 'neutral'
  }
}

export function avatarChar(actor: string | null | undefined): string {
  const s = (actor || '').trim()
  return s ? s.slice(0, 1).toUpperCase() : '?'
}
