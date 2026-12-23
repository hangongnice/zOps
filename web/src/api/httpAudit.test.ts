import { expect, it, vi } from 'vitest'
import { ElMessage } from 'element-plus'
import { http } from './http'

vi.mock('element-plus', () => ({ ElMessage: { warning: vi.fn() } }))

it.each([200, 502])('保留 HTTP %i 执行结果并单独提醒审计未确认，不重放操作', async status => {
  vi.clearAllMocks()
  const body = { code: status === 200 ? 0 : status, message: '测试回执', data: 'original' }
  const adapter = vi.fn(async config => {
    const response = { config, status, statusText: '', headers: { 'x-zops-audit': 'unconfirmed' }, data: body }
    if (status !== 200) throw { response, config }
    return response
  })
  expect(await http.post('/fixture', null, { adapter })).toEqual(body)
  expect(adapter).toHaveBeenCalledOnce()
  expect(ElMessage.warning).toHaveBeenCalledWith(expect.objectContaining({ message: expect.stringContaining('避免重复操作') }))
})
