import { describe, expect, it } from 'vitest'
import type { DeviceItem, DiskItem } from '@/api/hostinfo'
import { diskInventory, peakMount } from './diskInventory'

function disk(name: string, props: Partial<DeviceItem> = {}): DeviceItem {
  return { name, type: 'disk', size: '80G', model: '', ...props }
}
function mount(filesystem: string, mountedOn: string, usePercent: number | null): DiskItem {
  return { filesystem, mountedOn, usePercent, fsType: 'ext4', size: '10G', used: '2G', avail: '8G' }
}

describe('磁盘设备与已挂载文件系统', () => {
  it('LVM 通过真实挂载点匹配，未挂载分区只进入结构树，网络文件系统单列', () => {
    const root = mount('/dev/mapper/pool-root', '/', 31)
    const shared = mount('nas:/data', '/srv/share', null)
    const volume = disk('dm-0', { type: 'lvm', mountPoints: ['/'], children: [] })
    const empty = disk('vda2', { type: 'part', mountPoints: [], children: [] })
    const drive = disk('vda', { children: [disk('vda1', { type: 'part', children: [volume] }), empty] })
    const result = diskInventory({ hostId: 2, hostName: 'B', devices: [drive], partitions: [root, shared] })
    expect(result.disks[0]).toMatchObject({ system: true, mounts: [root], peak: root })
    expect(result.disks[0]!.nodes.map(n => [n.device.name, n.depth])).toEqual([
      ['vda', 0], ['vda1', 1], ['dm-0', 2], ['vda2', 1],
    ])
    expect(result.others).toEqual([shared])
  })

  it('仅旧设备清单按标准分区名补归属，名称前缀相同的其他设备不串盘', () => {
    const legacy = mount('/dev/nvme0n1p3', '/legacy', 20)
    const different = mount('/dev/nvme0n10p3', '/other', 25)
    const unlisted = mount('/dev/vda2', '/unlisted', 60)
    const result = diskInventory({ hostId: 1, hostName: 'A',
      devices: [disk('nvme0n1'), disk('vda', { children: [] })], partitions: [legacy, different, unlisted] })
    expect(result.disks.map(d => d.mounts)).toEqual([[legacy], []])
    expect(result.others).toEqual([different, unlisted])
  })

  it('未采样和实测 0% 分开，峰值只选有读数的挂载点', () => {
    const unknown = mount('x', '/unknown', null)
    const zero = mount('y', '/empty', 0)
    const high = mount('z', '/var', 92)
    expect(peakMount([unknown])).toBeNull()
    expect(peakMount([unknown, zero])).toBe(zero)
    expect(peakMount([zero, high, unknown])).toBe(high)
  })
})
