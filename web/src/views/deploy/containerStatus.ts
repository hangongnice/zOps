function formatDockerDuration(text: string): string {
  const s = text.trim()
  if (!s) return ''
  if (/^less than a second$/i.test(s)) return '不足 1 秒'
  if (/^about a minute$/i.test(s)) return '约 1 分钟'
  if (/^about an hour$/i.test(s)) return '约 1 小时'
  const m = s.match(/^(?:about\s+)?(\d+)\s+(second|minute|hour|day|week|month|year)s?$/i)
  if (!m) return s
  const unitMap: Record<string, string> = {
    second: '秒', minute: '分钟', hour: '小时', day: '天', week: '周', month: '个月', year: '年',
  }
  const unit = unitMap[m[2]!.toLowerCase()] || m[2]
  return `${s.toLowerCase().startsWith('about') ? '约 ' : ''}${m[1]} ${unit}`
}
export function formatContainerStatus(raw: string | null | undefined): string {
  const text = (raw || '').trim()
  if (!text) return '—'
  if (/^created$/i.test(text)) return '已创建'
  const healthMap: Record<string, string> = {
    healthy: '健康', unhealthy: '异常', 'health: starting': '健康检查中', paused: '已暂停',
  }
  let suffix = ''
  const clean = text.replace(/\s*\(([^)]+)\)\s*$/i, (_, tag: string) => {
    const mapped = healthMap[tag.trim().toLowerCase()]
    suffix = mapped ? `（${mapped}）` : `（${tag.trim()}）`
    return ''
  }).trim()
  const upMatch = clean.match(/^Up\s+(.+)$/i)
  if (upMatch) return `已运行 ${formatDockerDuration(upMatch[1]!)}${suffix}`
  const exitMatch = clean.match(/^Exited\s+\((\d+)\)\s+(.+?)\s+ago$/i)
  if (exitMatch) return `已退出 (${exitMatch[1]}) · ${formatDockerDuration(exitMatch[2]!)}前`
  const restartMatch = clean.match(/^Restarting\s+\((\d+)\)\s+(.+?)\s+ago$/i)
  if (restartMatch) return `重启中 (${restartMatch[1]}) · ${formatDockerDuration(restartMatch[2]!)}前`
  return text
}
export function formatDockerAgo(raw: string | null | undefined): string {
  const text = (raw || '').trim()
  if (!text) return '未知'
  const m = text.match(/^(.+?)\s+ago$/i)
  return m ? `${formatDockerDuration(m[1]!)}前` : text
}
export function formatComposeStatus(raw: string | null | undefined): string {
  const text = (raw || '').trim()
  if (!text) return '—'
  return text
    .replace(/\brunning\s*\((\d+)\)/gi, '运行中 ($1)')
    .replace(/\bexited\s*\((\d+)\)/gi, '已停止 ($1)')
    .replace(/\brestarting\s*\((\d+)\)/gi, '重启中 ($1)')
    .replace(/\bpaused\s*\((\d+)\)/gi, '已暂停 ($1)')
    .replace(/\bcreated\s*\((\d+)\)/gi, '已创建 ($1)')
    .replace(/\bdead\s*\((\d+)\)/gi, '异常终止 ($1)')
}
