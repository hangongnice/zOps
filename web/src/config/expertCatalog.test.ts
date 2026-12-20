import { describe, expect, it } from 'vitest'
import { readFileSync, readdirSync } from 'node:fs'
import { join, resolve } from 'node:path'
import type { PanelRole } from '@/api/panel'
import { availableExpertTeams, EXPERT_TEAMS, orderedExperts, PRIMARY_EXPERT_KEYS } from './expertCatalog'
import { EXPERT_GLYPHS } from '@/components/expertGlyphs'

// Read the actual backend profiles to catch frontend presets pointing at missing
// experts, mixed task modes, or teams that would be silently truncated.
const directory = resolve(process.cwd(), '../server/src/main/resources/agents')
const roles: PanelRole[] = readdirSync(directory).filter((f) => f.endsWith('.yaml')).map((file) => {
  const yaml = readFileSync(join(directory, file), 'utf8')
  const value = (key: string) => yaml.match(new RegExp(`^${key}:\\s*(.+)$`, 'm'))?.[1]?.trim() ?? ''
  return { key: value('key'), name: value('name'), description: value('description'),
    taskMode: value('appliesTo') as PanelRole['taskMode'], color: value('color'),
    model: '', maxTurns: 2, tools: ['check'], disallowedTools: [], prompt: '' }
})

describe('专家目录与实际后端名片的契约', () => {
  it('所有专家和预设团队都具有正式图形，不会退回默认头像', () => {
    for (const role of roles) expect(EXPERT_GLYPHS[role.key], role.key).toBeDefined()
    for (const team of EXPERT_TEAMS) expect(EXPERT_GLYPHS[team.key], team.key).toBeDefined()
  })
  it('默认十二个方向都存在，完整列表仍可展开且不修改原数组', () => {
    const before = roles.map((r) => r.key)
    expect(orderedExperts(roles).map((r) => r.key)).toEqual([...PRIMARY_EXPERT_KEYS])
    expect(orderedExperts(roles, true)).toHaveLength(roles.length)
    expect(roles.map((r) => r.key)).toEqual(before)
  })

  it('每个预设团的真实成员完整、唯一、同一模式且不超过后端上限', () => {
    const teams = availableExpertTeams(roles)
    expect(teams).toHaveLength(EXPERT_TEAMS.length)
    for (const team of teams) {
      expect(team.members.map((m) => m.key)).toEqual(team.memberKeys)
      expect(team.members.length).toBeGreaterThanOrEqual(2)
      expect(team.members.length).toBeLessThanOrEqual(4)
      expect(new Set(team.memberKeys).size).toBe(team.members.length)
      expect(team.members.every((m) => m.taskMode === team.taskMode)).toBe(true)
    }
  })

  it('缺成员时不展示一个名不副实的残缺团队', () => {
    const withoutSystem = roles.filter((r) => r.key !== 'system')
    expect(availableExpertTeams(withoutSystem).some((t) => t.memberKeys.includes('system'))).toBe(false)
  })

  it('部署团的首位成员就是该任务的交付执行者', () => {
    const teams = availableExpertTeams(roles)
    expect(teams.find((t) => t.key === 'release-team')?.members[0]?.key).toBe('deploy-ops')
    expect(teams.find((t) => t.key === 'deploy-team')?.members[0]?.key).toBe('deploy-container')
  })
})
