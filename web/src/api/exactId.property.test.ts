import { describe, expect, it, vi } from 'vitest'
import { http } from './http'
import { routeId, preserveIds } from '@/utils/entityId'
import { getNotificationPage, markNotificationsRead } from './notification'
import { tasks, respond } from './teamInbox'

vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ loggedIn: false }) }))

describe('大编号必须穿过实际 HTTP 转换链，且不改写普通指标和文本', () => {
  it('跨页面恢复团队时不把相邻大编号折叠到同一个团队', async () => {
    const { workspaceKey } = await import('@/utils/workspace')
    const key = workspaceKey('aiops.activeTeamId')
    const original = localStorage.getItem(key)
    try {
      for (const id of [42, '9007199254740992', '9007199254740993', '9223372036854775807']) {
        const { useActiveTeam } = await import('@/composables/useActiveTeam')
        useActiveTeam().setActiveTeam(id)
        vi.resetModules()
        const fresh = await import('@/composables/useActiveTeam')
        expect(fresh.useActiveTeam().activeTeamId.value).toBe(id)
      }
    } finally {
      if (original === null) localStorage.removeItem(key)
      else localStorage.setItem(key, original)
      vi.resetModules()
    }
  })

  it('所有位宽在 HTTP 和路由间往返，安全范围外无精度损失', () => {
    for (let bits = 1n; bits <= 63n; bits++) {
      for (const delta of [-1n, 0n, 1n]) {
        const raw = String(2n ** bits + delta)
        const id = routeId(raw)
        if (BigInt(raw) > 2n ** 63n - 1n) {
          expect(id).toBeNull()
          continue
        }
        expect(String(id)).toBe(raw)
        const input = '{"id":' + raw + ',"refId":' + raw + ',"teamId":' + raw + ',"ids":[' + raw + ']}'
        expect(JSON.parse(String(preserveIds(input)))).toEqual({ id, refId: id, teamId: id, ids: [id] })
      }
    }
    for (const invalid of [0, -1, NaN, Infinity, 2 ** 53, null, '1.2', '01', '1e3', '']) expect(routeId(invalid)).toBeNull()
  })

  it('相邻待办、公告详情和批量已读都保留同一编号', async () => {
    const saved = http.defaults.adapter
    let body = '', url = '', sent = ''
    http.defaults.adapter = async config => {
      url = config.url ?? ''
      sent = config.data
      return { data: body, headers: {}, status: 200, statusText: 'OK', config }
    }
    try {
      for (const n of [1n, 2n ** 53n - 2n, 2n ** 53n - 1n, 2n ** 53n, 2n ** 63n - 2n]) {
        const ids = [n, n + 1n]
        const encoded = ids.map(x => x <= BigInt(Number.MAX_SAFE_INTEGER) ? Number(x) : String(x))
        body = '{"code":0,"data":{"items":[' + ids.map(x => '{"kind":"POST","refId":' + x + ',"teamId":3}').join(',') + ']}}'
        const list = (await tasks()).data.items
        expect(list.map(t => t.refId)).toEqual(encoded)
        expect(new Set(list.map(t => t.refId)).size).toBe(2)
        for (let i = 0; i < 2; i++) {
          await respond(3, list[i].refId, 'open')
          expect(url).toBe('/teams/3/announcements/' + ids[i] + '/open')
        }
        body = '{"code":0,"data":{"items":[' + ids.map(x => '{"id":' + x + '}').join(',') + '],"throughId":' + n + '}}'
        const page = (await getNotificationPage()).data
        expect(page.throughId).toBe(encoded[0])
        await markNotificationsRead({ notificationIds: page.items.map(x => x.id) })
        expect(JSON.parse(sent).notificationIds.map(String)).toEqual(ids.map(String))
      }
    } finally { http.defaults.adapter = saved }
  })

  it('普通数值、数字文本、转义内容和数组类型保持原有含义', async () => {
    const text = '说明 "id":9007199254740993，\\路径'
    const body = '{"code":0,"data":{"name":' + JSON.stringify(text) + ',"small":99,"bytes":9007199254740992,"id":"007","refId":null,"hostIds":[1,9007199254740993],"samples":[9007199254740992],"detail":{"id":9223372036854775807}}}'
    const result = await http.get<never, { data: unknown }>('/fixture', {
      adapter: async config => ({ data: body, status: 200, statusText: 'OK', headers: {}, config })
    })
    expect(result.data).toEqual({ name: text, small: 99, bytes: 9007199254740992, id: '007',
      refId: null, hostIds: [1, '9007199254740993'], samples: [9007199254740992], detail: { id: '9223372036854775807' } })
  })
})
