import { beforeEach, describe, expect, it, vi } from 'vitest'
import { requestDownload } from './apiDownload'

const network = vi.fn()
beforeEach(() => { network.mockReset(); vi.stubGlobal('fetch', network) })
describe('有权限的接口下载', () => {
  it('发送Cookie并保持重复指标参数和服务器ZIP文件名', async () => {
    network.mockResolvedValue(new Response(new Blob(['zip']), { headers: { 'Content-Disposition': 'attachment; filename="host-2-metrics.zip"', 'Content-Type': 'application/zip' } }))
    const file = await requestDownload('/hosts/2/metrics/export', { metrics: ['cpu', 'network'] })
    expect(network).toHaveBeenCalledWith('/api/hosts/2/metrics/export?metrics=cpu&metrics=network', expect.objectContaining({ credentials: 'include' }))
    expect(file.filename).toBe('host-2-metrics.zip')
    expect(file.blob.type).toBe('application/zip')
  })
  it('把权限拒绝显示成错误，不保存成文件', async () => {
    network.mockResolvedValue(new Response(JSON.stringify({ code: 403, message: '没有下载这段录像的权限' }), { status: 403, headers: { 'Content-Type': 'application/json' } }))
    await expect(requestDownload('/admin/terminal/recordings/2/download')).rejects.toThrow('没有下载这段录像的权限')
  })
  it.each(['/', '/team-edition/'])('按 %s 入口隔离下载路径并传递取消信号', async (entry) => {
    const original = location.pathname
    try {
      history.replaceState(null, '', entry)
      vi.resetModules()
      const { requestDownload } = await import('./apiDownload')
      const signal = new AbortController().signal
      network.mockResolvedValue(new Response('zip'))
      await requestDownload('/hosts/2/metrics/export', { metrics: ['cpu', 'network'] }, signal)
      const prefix = entry.slice(0, -1)
      expect(network).toHaveBeenCalledWith(`${prefix}/api/hosts/2/metrics/export?metrics=cpu&metrics=network`, {
        credentials: 'include', signal,
      })
    } finally {
      history.replaceState(null, '', original)
      vi.resetModules()
    }
  })
  it('识别200里包装的业务错误，但允许真正的JSON监控导出', async () => {
    network.mockResolvedValueOnce(new Response(JSON.stringify({ code: 400, message: '时间范围最多7天' }), { headers: { 'Content-Type': 'application/json' } }))
    await expect(requestDownload('/hosts/2/metrics/export')).rejects.toThrow('时间范围最多7天')
    network.mockResolvedValueOnce(new Response(JSON.stringify({ hostId: 2, points: [] }), { headers: { 'Content-Type': 'application/json' } }))
    const file = await requestDownload('/hosts/2/metrics/export')
    expect(await file.blob.text()).toContain('"hostId":2')
  })
})
