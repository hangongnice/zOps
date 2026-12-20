import { workspaceBase, workspaceKey } from './workspace'

export interface ScheduleDraftFields {
  name: string
  groupName: string
  cronExpr: string
  hostId: number | null
  enabled: number
  templateKey: string | null
  customCommand: boolean
}

interface ScheduleDraft extends ScheduleDraftFields {
  id: string
  owner: string
  stage: 'editing' | 'host'
  returned: 'added' | 'cancelled' | null
}

const key = (scope = workspaceBase) => workspaceKey('aiops.schedule.draft.v1', scope)
// Commands can contain credentials. Only checked-in template identifiers survive a full reload.
let commandInTab: { id: string; value: string } | null = null

function owner() {
  const read = (name: string) => localStorage.getItem(workspaceKey(name))
  const username = read('aiops.username')
  if (!username || read('aiops.session') !== '1') return ''
  return JSON.stringify([workspaceBase, username, read('aiops.authGen'), read('aiops.mode'), read('aiops.activeTeamId')])
}

export function clearScheduleDraft(scope = workspaceBase) {
  if (scope === workspaceBase) commandInTab = null
  try { sessionStorage.removeItem(key(scope)) } catch { /* storage can be disabled */ }
}

export function readScheduleDraft(id?: unknown): ScheduleDraft | null {
  try {
    const raw = sessionStorage.getItem(key())
    if (!raw) return null
    const d: ScheduleDraft = JSON.parse(raw)
    if (!d.owner || d.owner !== owner() || typeof d.id !== 'string' ||
        !['editing', 'host'].includes(d.stage) || typeof d.name !== 'string' ||
        typeof d.groupName !== 'string' || typeof d.cronExpr !== 'string' ||
        (d.hostId !== null && (!Number.isSafeInteger(d.hostId) || d.hostId < 1))) {
      clearScheduleDraft()
      return null
    }
    return id === undefined || id === d.id ? d : null
  } catch {
    clearScheduleDraft()
    return null
  }
}

function persist(draft: ScheduleDraft) {
  sessionStorage.setItem(key(), JSON.stringify(draft))
  return draft
}

export function writeScheduleDraft(fields: ScheduleDraftFields, command: string, id?: string) {
  try {
    const current = id ? readScheduleDraft(id) : null
    if ((id && (!current || current.stage !== 'editing')) || !owner()) return null
    // Explicit field list keeps the host editor's password, login and fingerprint out of storage.
    const draft = persist({
      id: current?.id ?? (crypto.randomUUID?.() ?? Date.now().toString(36) + Math.random().toString(36).slice(2)),
      owner: owner(), stage: 'editing', returned: current?.returned ?? null,
      name: fields.name, groupName: fields.groupName, cronExpr: fields.cronExpr,
      hostId: fields.hostId, enabled: fields.enabled, templateKey: fields.templateKey, customCommand: fields.customCommand,
    })
    commandInTab = { id: draft.id, value: command }
    return draft
  } catch { return null }
}

export function draftCommand(id: string) {
  return commandInTab?.id === id ? commandInTab.value : undefined
}

export function visitHostEditor(id: string) {
  const d = readScheduleDraft(id)
  if (!d || d.stage !== 'editing') return null
  try { return persist({ ...d, stage: 'host', returned: null }) } catch { return null }
}

export function returnToSchedule(id: string, hostId?: number) {
  const d = readScheduleDraft(id)
  if (!d || d.stage !== 'host') return null
  if (hostId !== undefined && (!Number.isSafeInteger(hostId) || hostId <= 0)) return null
  try {
    return persist({ ...d, stage: 'editing', returned: hostId === undefined ? 'cancelled' : 'added', hostId: hostId ?? d.hostId })
  } catch { return null }
}
