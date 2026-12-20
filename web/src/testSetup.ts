import { afterEach, beforeEach, expect, vi } from 'vitest'
import { config } from '@vue/test-utils'
import { ElTable } from 'element-plus/es/components/table/index'
import { ElTableColumn } from 'element-plus/es/components/table/index'

// 单测不能连接开发服务器或真实模型。漏掉 mock 即失败，避免“绿灯但后台发请求”。
let requests: string[] = []
function installNetworkGuards() {
  vi.stubGlobal('fetch', vi.fn((input: RequestInfo | URL) => {
    requests.push(String(input))
    return Promise.reject(new Error('测试禁止未声明的网络请求'))
  }))
  vi.spyOn(XMLHttpRequest.prototype, 'open').mockImplementation((_method: string, url: string | URL) => {
    requests.push(String(url))
    throw new Error('测试禁止未声明的网络请求')
  })
}
// 同时覆盖模块初始化和各测试用例；restoreAllMocks 后也会重新安装。
installNetworkGuards()
beforeEach(() => { requests = []; installNetworkGuards() })
afterEach(() => { expect(requests, '补齐这些 API 的 mock，禁止单测访问真实网络').toEqual([]) })

// 真实应用在 main.ts 里把这些组件全局注册（见 plugins/element-plus.ts），
// 单测不走 main.ts，未注册的 el-table 会把列插槽当成原生标签渲染而崩溃。
// 这里按应用的注册方式补上表格组件，页面测试用的还是真实组件。
config.global.components = {
  ...config.global.components,
  ElTable,
  ElTableColumn,
}
