import { defineStore } from 'pinia'
import { ref } from 'vue'
import {
  createHost,
  deleteHost,
  listHosts,
  updateHost,
  type Host,
  type HostForm,
} from '@/api/host'
import { toErrorText, type ApiResult } from '@/api/http'

/**
 * 主机列表的唯一数据源。
 *
 * 侧栏和主机管理页共用同一份数据：任何一处增删改后都会重新拉取，
 * 两边同时更新，不需要手动点侧栏的刷新按钮。
 */
export const useHostStore = defineStore('host', () => {
  const hosts = ref<Host[]>([])
  const loading = ref(false)
  const loadError = ref('')
  let sessionEpoch = 0
  /** 并发 reload 时的请求序号：只让最后一次发起的结果落地，避免旧响应覆盖新数据。 */
  let seq = 0

  async function reload() {
    const mine = ++seq
    loading.value = true
    loadError.value = ''
    try {
      const r = await listHosts()
      if (r.code !== 0) {
        throw new Error(r.message || '加载主机失败')
      }
      if (mine !== seq) {
        return // 已经有更新的请求在飞，这次结果作废
      }
      hosts.value = r.data || []
    } catch (e) {
      if (mine !== seq) return
      loadError.value = toErrorText(e, '主机列表读取失败')
      throw e
    } finally {
      if (mine === seq) {
        loading.value = false
      }
    }
  }

  async function refreshAfterWrite<T>(response: ApiResult<T>, epoch: number): Promise<ApiResult<T> & { refreshFailed?: boolean }> {
    if (response.code !== 0 || epoch !== sessionEpoch) return response
    try {
      await reload()
      return response
    } catch {
      return { ...response, refreshFailed: true }
    }
  }

  async function create(form: HostForm) {
    const epoch = sessionEpoch
    return refreshAfterWrite(await createHost(form), epoch)
  }

  async function update(id: number, form: HostForm) {
    const epoch = sessionEpoch
    return refreshAfterWrite(await updateHost(id, form), epoch)
  }

  async function remove(id: number) {
    const epoch = sessionEpoch
    return refreshAfterWrite(await deleteHost(id), epoch)
  }

  function clear() {
    sessionEpoch++
    seq++
    hosts.value = []
    loading.value = false
    loadError.value = ''
  }

  return { hosts, loading, loadError, reload, create, update, remove, clear }
})
