import type { DeviceItem, DiskItem, DiskList } from '@/api/hostinfo'

export function deviceType(type: string) {
  const labels: Record<string, string> = { disk: '磁盘', rom: '光驱', lvm: '逻辑卷', part: '分区', loop: '回环设备', crypt: '加密卷' }
  return labels[type] ?? (type || '未知类型')
}

export function peakMount(mounts: DiskItem[]) {
  return mounts.reduce<DiskItem | null>((peak, row) => {
    if (row.usePercent == null || !Number.isFinite(row.usePercent)) return peak
    return !peak || row.usePercent > peak.usePercent! ? row : peak
  }, null)
}

export function isReadOnlyImage(type: string | undefined) {
  return type === 'squashfs' || type === 'iso9660' || type === 'erofs'
}

function branches(device: DeviceItem, depth = 0): Array<{device: DeviceItem; depth: number}> {
  return [{ device, depth }, ...(device.children ?? []).flatMap(child => branches(child, depth + 1))]
}

export function diskInventory(data: DiskList) {
  const matched = new Set<DiskItem>()
  const disks = data.devices.map(device => {
    const nodes = branches(device)
    const sources = new Set(nodes.map(node => '/dev/' + node.device.name))
    const paths = new Set(nodes.flatMap(node => node.device.mountPoints ?? []))
    const mounts = data.partitions.filter(row => {
      if (sources.has(row.filesystem) || (row.mountedOn.startsWith('/') && paths.has(row.mountedOn))) return true
      // 老主机只能返回顶层设备。仅对标准设备分区名做精确归属。
      if (device.children != null || !row.filesystem.startsWith('/dev/' + device.name)) return false
      const suffix = row.filesystem.slice(5 + device.name.length)
      return (/\d$/.test(device.name) ? /^p\d+$/ : /^\d+$/).test(suffix)
    })
    mounts.forEach(row => matched.add(row))
    const system = mounts.some(row => row.mountedOn === '/')
    return { device, nodes, mounts, system, peak: peakMount(mounts) }
  })
  return { disks, others: data.partitions.filter(row => !matched.has(row)) }
}
