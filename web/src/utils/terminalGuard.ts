/**
 * 终端危险命令检测：只用于回车前提示，不是安全边界。
 * 复杂写法（变量拼接、脚本、别名）无法识别。
 */
const PATTERNS: RegExp[] = [
  /^(?:sudo\s+)?rm\s+(?:-[a-zA-Z]*[rRf][a-zA-Z]*\b|\/)/,
  /^(?:sudo\s+)?mkfs(?:\.[a-z0-9]+)?\b/i,
  /^(?:sudo\s+)?dd\s+.*\bof=\/dev\//i,
  /^(?:sudo\s+)?(?:shutdown|reboot|halt|poweroff)\b/i,
  /^(?:sudo\s+)?(?:fdisk|parted|wipefs)\b/i,
  /^(?:sudo\s+)?shred\b/i,
  /^(?:sudo\s+)?chmod\s+-R\s+777\s+\/\s*$/i,
  /^(?:sudo\s+)?chown\s+-R\s+\S+\s+\/\s*$/i,
  /^:\(\)\s*\{/,
]

export function isDangerousCommand(line: string): boolean {
  const text = line.trim()
  if (!text) {
    return false
  }
  return PATTERNS.some((p) => p.test(text))
}
