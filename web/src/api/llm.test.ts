import { expect, it, vi } from 'vitest'
import { clearMyLlmKey, testFreeLlmConfig, testMyLlm } from './llm'

const { post } = vi.hoisted(() => ({ post: vi.fn() }))
vi.mock('./http', () => ({ http: { post } }))

it('清除个人密钥时提交用户确认的厂商', async () => {
  await clearMyLlmKey('deepseek')
  expect(post).toHaveBeenCalledWith('/llm/my/clear-key', undefined, { params: { provider: 'deepseek' } })
})

it('管理员和个人测试连接均等待完整的模型列表与对话探测', async () => {
  await testMyLlm()
  await testFreeLlmConfig({})
  expect(post).toHaveBeenCalledWith('/llm/my/test', null, { timeout: 70_000 })
  expect(post).toHaveBeenCalledWith('/llm/free/test', {}, { timeout: 70_000 })
})
