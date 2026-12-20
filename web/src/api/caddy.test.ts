import { afterEach, expect, it } from 'vitest'
import { http } from './http'
import { caddyState, saveCaddy } from './caddy'

const adapter = http.defaults.adapter
afterEach(() => {
  http.defaults.adapter = adapter
})
const state = {
  installed: true,
  version: 'v2',
  active: 'active',
  ready: true,
  sites: [],
  unknownFiles: 0,
  canWrite: true,
  reason: '',
}
function reply(body: unknown) {
  http.defaults.adapter = async (config) => ({ config, status: 200, statusText: 'OK', headers: {}, data: body })
}
it('使用 HTTP 拦截器返回的业务对象读取和保存站点', async () => {
  reply({ code: 0, data: state })
  expect(await caddyState(3)).toEqual(state)
  expect(
    await saveCaddy(3, { name: 'app', domain: 'app.example.test', scheme: 'https', upstream: 'http://127.0.0.1:8080' }),
  ).toEqual(state)
})
it('将服务端授权错误传递给站点页', async () => {
  reply({ code: 403, message: '请核对主机访问权限', data: null })
  await expect(caddyState(3)).rejects.toThrow('请核对主机访问权限')
})
