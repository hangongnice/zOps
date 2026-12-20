import { computed, type Ref } from 'vue'
import type { VmOverview, VmResources } from '@/api/vm'

export function useVmSummary(overview: Readonly<Ref<VmOverview | null>>, resources: Readonly<Ref<VmResources | null>>) {
  // ---- 概览统计 ----
  const items = computed(() => overview.value?.items ?? [])
  const runningCount = computed(() => items.value.filter((v) => v.state === 'running').length)
  const stoppedCount = computed(() => items.value.filter((v) => v.state === 'shut off').length)
  const pausedCount = computed(() => items.value.filter((v) => v.state === 'paused').length)
  const abnormalState = (state: string) => !['running', 'shut off', 'paused', 'in shutdown'].includes(state)
  const abnormalCount = computed(
    () => items.value.filter((v) => abnormalState(v.state)).length,
  )
  const totalVcpu = computed(() => items.value.reduce((n, v) => n + (v.vcpus || 0), 0))
  const totalMemKb = computed(() => items.value.reduce((n, v) => n + (v.memoryKb || 0), 0))
  /** 旧的 ISO 列表：从存储池卷里筛 .iso，仅用于新建虚拟机的镜像下拉。 */
  const isoVolumes = computed(() =>
    (resources.value?.volumes ?? []).filter((v) => v.name.toLowerCase().endsWith('.iso')),
  )

  /** 百分比夹在 0~100，保留两位小数；分母为 0 时给 0 而不是 NaN。 */
  function pct(used: number, total: number): number {
    if (!total) return 0
    const n = (used / total) * 100
    return Number(Math.min(Math.max(n, 0), 100).toFixed(2))
  }

  /** 概览顶部的四张状态卡，与列表页同一口径。 */
  const statusCards = computed(() => {
    const total = items.value.length
    return [
      { key: 'running', label: '运行中', value: runningCount.value, extra: `${pct(runningCount.value, total)}%` },
      { key: 'stopped', label: '已关闭', value: stoppedCount.value, extra: `${pct(stoppedCount.value, total)}%` },
      {
        key: 'paused',
        label: '已暂停',
        value: pausedCount.value,
        extra: pausedCount.value ? '需留意' : '无',
      },
      {
        key: 'abnormal',
        label: '异常',
        value: abnormalCount.value,
        extra: abnormalCount.value ? '需处理' : '正常',
      },
    ]
  })

  /**
   * 风险提醒全部由本地规则算出，不调模型：模型只负责「点进去之后怎么查」。
   * 规则只报确定的事实（崩溃/暂停/存储池未激活），不做猜测。
   */
  interface Risk {
    key: string
    title: string
    message: string
    tone: 'danger' | 'warn'
  }
  const risks = computed<Risk[]>(() => {
    const out: Risk[] = []
    const env = overview.value?.env
    if (env && !env.available) {
      out.push({ key: 'env', title: '虚拟化环境不可用', message: env.message || '目标主机未检测到可用的 libvirt 服务', tone: 'danger' })
    }
    for (const v of items.value) {
      if (v.state === 'crashed') {
        out.push({ key: `crash-${v.name}`, title: `${v.name} 已崩溃`, message: '进程异常退出，可用强制断电后重新开机恢复', tone: 'danger' })
      } else if (v.state === 'paused') {
        out.push({ key: `pause-${v.name}`, title: `${v.name} 处于暂停`, message: '暂停过久会占用内存，确认后可以恢复或强制断电', tone: 'warn' })
      }
    }
    for (const s of resources.value?.storages ?? []) {
      if (s.state !== 'active') {
        out.push({ key: `pool-${s.name}`, title: `存储池 ${s.name} 未激活`, message: '未激活的存储池无法创建或启动虚拟机', tone: 'warn' })
      }
    }
    return out
  })

  return { items, runningCount, stoppedCount, pausedCount, abnormalCount, abnormalState, totalVcpu, totalMemKb, isoVolumes, statusCards, risks, pct }
}
