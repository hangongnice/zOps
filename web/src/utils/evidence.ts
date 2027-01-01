/**
 * 结论证据与原始命令的关联。
 *
 * <p>证据是模型自由文本，这里不做“精确解析”，只做尽力而为的匹配：
 * 某一行里出现了实际执行过的命令原文，就把这一行变成可点回工具卡的链接。
 * 匹配不到就保持纯文本 —— 宁可不显示链接，也不造假链接。
 */

export interface ToolRef {
  callId: string
  command: string
  /** 在哪台主机上执行的；用于区分跨主机的相同命令 */
  hostId?: number | null
}

export interface EvidenceLine {
  text: string
  callId: string | null
  /** 同一条命令执行过多次（跨主机或重复采集）：无法唯一定位，不默认关联第一条 */
  ambiguous?: boolean
}

export interface Coverage {
  commands: number
  hosts: number
  failures: number
}

export function splitEvidenceLines(evidence: string, tools: ToolRef[]): EvidenceLine[] {
  const lines = (evidence || '')
    .split(/\r?\n/)
    .map((s) => s.replace(/^\s*[-*·•]\s*/, '').trim())
    .filter(Boolean)

  if (!lines.length) return []
  // 稳定排序后再 trim，重复命令保留最优先的位置，但不能唯一定位。
  const commands = new Map<string, { rank: number; callId: string | null }>()
  const lengths = new Set<number>()
  for (const tool of tools.filter(t => t.command).sort((a, b) => b.command.length - a.command.length)) {
    const command = tool.command.trim()
    if (!command) continue
    const existing = commands.get(command)
    if (existing) existing.callId = null
    else {
      commands.set(command, { rank: commands.size, callId: tool.callId })
      lengths.add(command.length)
    }
  }
  const first = commands.keys().next().value
  return lines.map(text => {
    let best: ReturnType<typeof commands.get>
    // 长行上的逐窗切片会反复计算长字符串哈希，改用原生搜索并在首项命中时结束。
    if (text.length > 128 || 2 * text.length * lengths.size >= commands.size) {
      for (const [command, entry] of commands) {
        if (!text.includes(command)) continue
        best = entry
        break
      }
    } else if (first && text.includes(first)) {
      best = commands.get(first)
    } else {
      for (const length of lengths) {
        for (let i = 0; i + length <= text.length; i++) {
          const entry = commands.get(text.slice(i, i + length))
          if (entry && (!best || entry.rank < best.rank)) best = entry
        }
      }
    }
    if (!best) return { text, callId: null }
    return best.callId === null ? { text, callId: null, ambiguous: true } : { text, callId: best.callId }
  })
}

export function computeCoverage(
  tools: Array<{ ok?: boolean; done?: boolean; unconfirmed?: boolean; hostId?: number | null }>,
  fallbackHosts = 1,
): Coverage {
  const hostIds = new Set<number>()
  let commands = 0
  let failures = 0
  for (const tool of tools) {
    if (tool.done === false || tool.unconfirmed) continue
    commands++
    if (tool.ok === false) failures++
    if (tool.hostId != null) hostIds.add(tool.hostId)
  }
  return { commands, hosts: hostIds.size || (commands ? fallbackHosts : 0), failures }
}
