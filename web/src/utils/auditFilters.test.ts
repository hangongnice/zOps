import { describe, expect, it } from 'vitest'
import { buildAuditQuery, emptyFilters } from './auditFilters'

/**
 * 审计筛选参数构建。
 *
 * <p>这段逻辑抽成纯函数便于单测；它也是最容易出错、又最难肉眼发现的一处 ——
 * 参数拼错了页面只是"少几条数据"，不报错也不崩。
 *
 * <p>断言尽量走"拼出来再解析回去"而不是比对字面量：编码细节（比如空格到底
 * 编码成 + 还是 %20）属于实现细节，写死字面量只会让测试变脆。
 */
describe('buildAuditQuery', () => {
  it('空筛选只带分页', () => {
    expect(buildAuditQuery(emptyFilters(), false, 0, 20)).toBe('page=0&size=20')
  })

  /** 非管理员不能把 operator 拼进 URL */
  it('非管理员：即便表单里填了 operator 也不拼进去', () => {
    const f = { ...emptyFilters(), operator: 'bob' }
    expect(buildAuditQuery(f, false, 0, 20)).not.toContain('operator=')
  })

  it('管理员：operator 正常拼进去', () => {
    const f = { ...emptyFilters(), operator: 'bob' }
    const q = buildAuditQuery(f, true, 0, 20)
    expect(new URLSearchParams(q).get('operator')).toBe('bob')
  })

  it('result/source 为 all 时不拼（等于不限）', () => {
    const q = buildAuditQuery({ ...emptyFilters(), result: 'blocked' }, false, 0, 20)
    const p = new URLSearchParams(q)
    expect(p.get('result')).toBe('blocked')
    expect(p.get('source')).toBeNull()
  })

  it('hostId 与关键词会被拼进去（关键词含空格与斜杠，解析回来必须一致）', () => {
    const f = { ...emptyFilters(), hostId: 3, keyword: 'rm -rf /' }
    const p = new URLSearchParams(buildAuditQuery(f, false, 1, 50))
    expect(p.get('hostId')).toBe('3')
    expect(p.get('keyword')).toBe('rm -rf /')
    expect(p.get('page')).toBe('1')
    expect(p.get('size')).toBe('50')
  })

  it('时间被转成 ISO-8601', () => {
    const f = { ...emptyFilters(), from: '2026-10-15T10:00' }
    const p = new URLSearchParams(buildAuditQuery(f, false, 0, 20))
    expect(p.get('from')).toMatch(/^2026-10-15T\d{2}:00:00\.000Z$/)
  })

  it('空白关键词不拼（避免拼出一个"搜空字符串"的条件）', () => {
    const f = { ...emptyFilters(), keyword: '   ' }
    expect(new URLSearchParams(buildAuditQuery(f, false, 0, 20)).get('keyword')).toBeNull()
  })
})