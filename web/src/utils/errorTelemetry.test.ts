import type { App } from 'vue'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { version } from '../../package.json'
import { installErrorTelemetry } from './errorTelemetry'

const instances: App[] = []
let send: ReturnType<typeof vi.fn>

beforeEach(() => {
  send = vi.fn().mockResolvedValue({ ok: true })
  vi.stubGlobal('fetch', send)
  window.history.replaceState({}, '', '/settings?token=private-value')
})

afterEach(() => {
  instances.splice(0).forEach((app) => app.unmount())
  window.history.replaceState({}, '', '/')
  vi.unstubAllGlobals()
  vi.unstubAllEnvs()
})

function reportError() {
  const app = { config: {}, unmount: vi.fn() } as unknown as App
  instances.push(app)
  installErrorTelemetry(app)
  app.config.errorHandler!(new Error('不能上传的异常正文'), null, 'render')
  return JSON.parse(send.mock.calls[0]![1].body as string)
}

it('构建注入的版本用于遥测，并且不上传查询参数或错误正文', () => {
  vi.stubEnv('VITE_RELEASE', 'release-qa-123')
  expect(reportError()).toEqual({ kind: 'vue', route: '/settings', release: 'release-qa-123' })
})

it('没有构建标识时使用包版本', () => {
  vi.stubEnv('VITE_RELEASE', '')
  expect(reportError().release).toBe(version)
})
