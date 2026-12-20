import { expect, it } from 'vitest'
import { workspaceKey } from './workspace'
import { clearDiagnoseHandoffs, libraryDraft, takeLibraryDraft, queryDraft, takeQueryDraft,
  releaseChat, releaseDraftFor, resourceChat, takeResourceChat } from './resourceChat'

const context = {hostId: 1, instanceId: 7, database: 'demo', engine: 'mysql'} as const
const actor = workspaceKey('aiops.username')
const gen = workspaceKey('aiops.authGen')

it.each(['sql','script'])('%s 草稿只允许同一登录领取一次，穷举长度 4 的操作序列', kind => {
  const original = [actor, gen].map(k => localStorage.getItem(k))
  const read = (id: string) => kind === 'sql' ? takeQueryDraft(id)?.text ?? null : takeLibraryDraft(id)
  const write = (text: string) => {
    const link = (kind === 'sql' ? queryDraft(context, text) : libraryDraft(text)) as {query: {draft: string}}
    expect(JSON.stringify(link)).not.toContain(text)
    return link.query.draft
  }
  try {
    for (let trace = 0; trace < 6 ** 4; trace++) {
      clearDiagnoseHandoffs()
      localStorage.setItem(actor, 'a')
      localStorage.setItem(gen, '0')
      let id = write('private-initial')
      let previous = 'wrong'
      let expected: string | null = 'private-initial'
      for (let i = 0; i < 4; i++) {
        const op = Math.floor(trace / 6 ** i) % 6
        switch (op) {
          case 0:
            previous = id
            expected = 'private-' + i
            id = write(expected)
            break
          case 1:
            expect(read(id), 'trace=' + trace + ', step=' + i).toBe(expected)
            expected = null
            break
          case 2:
            expect(read(previous)).toBeNull()
            break
          case 3:
            clearDiagnoseHandoffs()
            expected = null
            break
          default:
            localStorage.setItem(op === 4 ? gen : actor, 'new-' + i)
            expected = null
        }
      }
      expect(read(id), 'trace=' + trace).toBe(expected)
      expect(read(id)).toBeNull()
    }
  } finally {
    clearDiagnoseHandoffs()
    ;[actor, gen].forEach((k, i) => original[i] == null ? localStorage.removeItem(k) : localStorage.setItem(k, original[i]!))
  }
})

it('材料交接不自动执行，发布草稿可预览，消费后失效', () => {
  for (let hostId = 1; hostId <= 64; hostId++) {
    const draft = { hostId, projectId:'p', targetId:'t', packageId:'v', timed:false, recovery:false, date:'' }
    const link = releaseChat(draft, 'private') as {query: {resource: string}}
    const id = link.query.resource
    expect(takeResourceChat(id)).toMatchObject({start:false, target:{hostId}})
    expect(takeResourceChat(id)).toBeNull()
    expect(releaseDraftFor(id)).toEqual(draft)
    expect(releaseDraftFor(id, true)).toEqual(draft)
    expect(releaseDraftFor(id)).toBeNull()
    const material = resourceChat({hostId}, 'private', true, {...context,hostId}) as typeof link
    expect(takeResourceChat(material.query.resource)?.start).toBe(false)
  }
})
