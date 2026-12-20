import { describe, it, expect, vi, beforeEach } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'

const listHosts = vi.fn()
const createHost = vi.fn()
const updateHost = vi.fn()
const deleteHost = vi.fn()

vi.mock('@/api/host', () => ({
  listHosts: () => listHosts(),
  createHost: (form: unknown) => createHost(form),
  updateHost: (id: number, form: unknown) => updateHost(id, form),
  deleteHost: (id: number) => deleteHost(id),
}))

import { useHostStore } from './host'

const HOST = {
  id: 1,
  name: '本地主机',
  host: '127.0.0.1',
  port: 22,
  username: 'root',
  osDesc: null,
  hostKeyType: null,
  hostKeyFp: null,
  note: null,
  createdBy: 'alice',
  createdAt: '2026-10-19T10:00:00',
  updatedAt: '2026-10-19T10:00:00',
}

describe('主机列表 store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    listHosts.mockReset()
    createHost.mockReset()
    updateHost.mockReset()
    deleteHost.mockReset()
  })

  it('reload 拉取当前用户可见的主机', async () => {
    listHosts.mockResolvedValue({ code: 0, data: [HOST] })

    const store = useHostStore()
    await store.reload()

    expect(store.hosts).toEqual([HOST])
  })

  it('添加主机后，共享的列表立即包含新主机', async () => {
    listHosts.mockResolvedValueOnce({ code: 0, data: [] })
    const store = useHostStore()
    await store.reload()
    expect(store.hosts).toHaveLength(0)

    createHost.mockResolvedValue({ code: 0, data: HOST })
    listHosts.mockResolvedValueOnce({ code: 0, data: [HOST] })

    const resp = await store.create({
      name: HOST.name,
      host: HOST.host,
      port: HOST.port,
      username: HOST.username,
      password: 'secret',
    })

    expect(resp.code).toBe(0)
    expect(store.hosts).toEqual([HOST])
  })

  it('编辑主机后，列表同步新名称', async () => {
    listHosts.mockResolvedValueOnce({ code: 0, data: [HOST] })
    const store = useHostStore()
    await store.reload()

    const renamed = { ...HOST, name: '改名后的主机' }
    updateHost.mockResolvedValue({ code: 0, data: renamed })
    listHosts.mockResolvedValueOnce({ code: 0, data: [renamed] })

    await store.update(HOST.id, { name: renamed.name, host: HOST.host, port: HOST.port, username: HOST.username })

    expect(store.hosts[0].name).toBe('改名后的主机')
  })

  it('删除主机后，列表移除该主机', async () => {
    listHosts.mockResolvedValueOnce({ code: 0, data: [HOST] })
    const store = useHostStore()
    await store.reload()

    deleteHost.mockResolvedValue({ code: 0, data: null })
    listHosts.mockResolvedValueOnce({ code: 0, data: [] })

    await store.remove(HOST.id)

    expect(store.hosts).toHaveLength(0)
  })

  it('接口返回错误时不会用空列表覆盖已有数据', async () => {
    listHosts.mockResolvedValueOnce({ code: 0, data: [HOST] })
    const store = useHostStore()
    await store.reload()

    listHosts.mockRejectedValueOnce(new Error('网络错误'))

    await expect(store.reload()).rejects.toThrow('网络错误')
    expect(store.hosts).toEqual([HOST])
  })

  it('退出后旧读取响应不能写回列表', async () => {
    let resolve!: (value: unknown) => void
    listHosts.mockReturnValueOnce(new Promise(r => { resolve = r }))
    const store = useHostStore()
    const pending = store.reload()
    store.clear()
    resolve({ code: 0, data: [HOST] })
    await pending
    expect(store.hosts).toEqual([])
    expect(store.loading).toBe(false)
  })

  it('写入成功但读取失败时返回明确状态，重试只读取', async () => {
    const store = useHostStore()
    createHost.mockResolvedValueOnce({ code: 0, data: HOST })
    listHosts.mockRejectedValueOnce(new Error('网络错误')).mockResolvedValueOnce({ code: 0, data: [HOST] })
    const result = await store.create({ name: HOST.name, host: HOST.host, port: HOST.port, username: HOST.username })
    expect(result.code).toBe(0)
    expect(result.refreshFailed).toBe(true)
    expect(store.loadError).toContain('网络错误')
    await store.reload()
    expect(createHost).toHaveBeenCalledTimes(1)
    expect(store.hosts).toEqual([HOST])
    expect(store.loadError).toBe('')
  })

  it('旧账号写请求完成后不会为新会话启动读取', async () => {
    let resolve!: (value: unknown) => void
    createHost.mockReturnValueOnce(new Promise(r => { resolve = r }))
    const store = useHostStore()
    const pending = store.create({ name: HOST.name, host: HOST.host, port: HOST.port, username: HOST.username })
    store.clear()
    resolve({ code: 0, data: HOST })
    await pending
    expect(listHosts).not.toHaveBeenCalled()
    expect(store.hosts).toEqual([])
  })

  it('退出登录时清空列表，避免下一个账号看到上一个账号的主机', async () => {
    listHosts.mockResolvedValueOnce({ code: 0, data: [HOST] })
    const store = useHostStore()
    await store.reload()

    store.clear()

    expect(store.hosts).toHaveLength(0)
  })
})
