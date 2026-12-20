import type { VmIso } from '@/api/vm'
import { formatBytes } from '@/composables/useChunkedUpload'

/** 发行版选项：与常见 ISO 下载源的命名一致，只作为展示标签。 */
export const ISO_TYPES = [
  { label: 'Debian', value: 'debian' },
  { label: 'Ubuntu', value: 'ubuntu' },
  { label: 'CentOS', value: 'centos' },
  { label: 'Rocky Linux', value: 'rocky' },
  { label: 'AlmaLinux', value: 'almalinux' },
  { label: 'Fedora', value: 'fedora' },
  { label: 'openSUSE', value: 'opensuse' },
  { label: 'RHEL', value: 'rhel' },
  { label: 'Oracle Linux', value: 'oraclelinux' },
  { label: 'Arch Linux', value: 'archlinux' },
  { label: 'Windows', value: 'windows' },
  { label: 'FreeBSD', value: 'freebsd' },
]

export function isoTypeLabel(v: string) {
  return ISO_TYPES.find((t) => t.value === v)?.label || (v || '—')
}

/** 状态展示：先保留实际进行中/失败，再按探测结论判断可用性。 */
export function isoStatus(item: VmIso): { status: string; label: string } {
  if (item.source === 'upload' && item.status === 'transferring') {
    return { status: 'transferring', label: '上传中' }
  }
  if (item.source === 'download' && item.status === 'transferring') {
    return { status: 'transferring', label: '下载中' }
  }
  // 失败原因已经写在 item.error 里，不能被探测失败（UNKNOWN）覆盖成「未确认」。
  if (item.status === 'failed') return { status: 'failed', label: '失败' }
  // 传输已结束但目标机还没确认：结论未定，既不能说可用也不能说没了。
  if (item.status === 'unverified') return { status: 'unchecked', label: '待确认' }
  if (item.status === 'ready') {
    const probe = item.probeStatus ?? (item.exists ? 'EXISTS' : 'MISSING')
    if (probe === 'MISSING') return { status: 'failed', label: '源文件已删除' }
    if (probe === 'UNKNOWN') return { status: 'unchecked', label: '未确认' }
    return { status: 'ready', label: '可用' }
  }
  return { status: item.status, label: item.status || '—' }
}

export function sizeText(bytes: number) {
  if (!bytes) return '—'
  return formatBytes(bytes)
}

export function timeText(iso: string | null) {
  if (!iso) return '—'
  const d = new Date(iso)
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString('zh-CN', { hour12: false })
}
