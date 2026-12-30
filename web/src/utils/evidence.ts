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

  // 按原始长度稳定排序，保留等长命令的调用顺序。相同命令只查一次。
  const lookup = new Map<string, string | null>()
  for (const tool of tools.filter(t => t.command).sort((a, b) => b.command.length - a.command.length)) {
    const command = tool.command.trim()
    if (command) lookup.set(command, lookup.has(command) ? null : tool.callId)
  }
  return lines.map(text => {
    for (const [command, callId] of lookup) {
      if (text.includes(command)) return callId === null ? { text, callId, ambiguous: true } : { text, callId }
    }
    return { text, callId: null }
  })
}

export function computeCoverage(
  tools: Array<{ ok?: boolean; done?: boolean; unconfirmed?: boolean; hostId?: number | null }>,
  fallbackHosts = 1,
): Coverage {
  const finished = tools.filter((t) => t.done !== false && !t.unconfirmed)
  const hostIds = new Set<number>()
  for (const t of finished) {
    if (t.hostId != null) {
      hostIds.add(t.hostId)
    }
  }

  return {
    commands: finished.length,
    hosts: hostIds.size > 0 ? hostIds.size : (finished.length > 0 ? fallbackHosts : 0),
    failures: finished.filter((t) => t.ok === false).length,
  }
}
