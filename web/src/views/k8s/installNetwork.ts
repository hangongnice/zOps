import { computed, onBeforeUnmount, reactive, ref, watch, type Ref } from 'vue'
import { readHostNetwork, type HostNetwork, type InstallJob, type InstallNode, type NetworkCard, type NetworkMode } from '@/api/k8sInstall'
import { toErrorText } from '@/api/http'

export const modeNames = { PRIVATE: '私网互联', VPN: '已有 VPN', PUBLIC_WG: '公网加密' }
type Selection = NetworkMode | 'AUTO'
type ReadState = { data?: HostNetwork; loading?: boolean; error?: string; manual?: boolean; edited?: boolean }
export function ipv4(ip: string) {
  const parts = ip.split('.')
  return parts.length === 4 && parts.every(s => /^(0|[1-9]\d{0,2})$/.test(s) && Number(s) <= 255)
}
function privateIp(ip: string) {
  return /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(ip)
}
export function compatible(card: NetworkCard, mode: NetworkMode) {
  if (!card.usable) return false
  if (mode === 'VPN') return card.kind === 'VPN' && privateIp(card.ipv4)
  return card.kind === 'LAN' && (mode === 'PUBLIC_WG' || privateIp(card.ipv4))
}
function external(info: HostNetwork, ip: string) {
  if (info.externalSource === 'ADMIN_MAPPING') return info.externalAddress ?? ''
  return info.interfaces.some(i => i.ipv4 === ip && i.usable && i.kind === 'LAN' && !privateIp(ip)) ? ip : ''
}
export function recommend(rows: HostNetwork[], modes: NetworkMode[]): NetworkMode | undefined {
  if (!rows.length || rows.some(row => row.conflicts?.length)) return
  for (const mode of ['PRIVATE', 'VPN', 'PUBLIC_WG'] as const) {
    if (!modes.includes(mode)) continue
    const ips = new Set<string>()
    const publicIPs = new Set<string>()
    for (const row of rows) {
      const cards = row.interfaces.filter(i => compatible(i, mode))
      if (cards.length !== 1) break
      const ip = cards[0]!.ipv4
      if (mode === 'PUBLIC_WG') {
        const addr = external(row, ip)
        if (!addr || row.wireguardSupport !== 'SUPPORTED') break
        publicIPs.add(addr)
      }
      ips.add(ip)
    }
    if (ips.size === rows.length && (mode !== 'PUBLIC_WG' || publicIPs.size === rows.length)) return mode
  }
}

export function useInstallNetwork(nodes: Ref<InstallNode[]>, props: { job?: InstallJob; networkModes?: NetworkMode[] }) {
  const selected = ref<Selection>('AUTO')
  const reads = reactive<Record<number, ReadState>>({})
  const controllers = new Map<number, AbortController>()
  const supported = computed(() => props.networkModes != null && (!props.job || props.job.networkVersion === 2))
  const suggestion = computed(() => {
    const data = nodes.value.map(n => reads[n.hostId]?.data).filter((i): i is HostNetwork => !!i)
    return data.length === nodes.value.length ? recommend(data, props.networkModes ?? []) : undefined
  })
  const mode = computed(() => props.job ? props.job.networkMode :
    selected.value === 'AUTO' ? suggestion.value : selected.value)
  const pending = computed(() => nodes.value.some(n => reads[n.hostId]?.loading))

  function cards(n: InstallNode) {
    return reads[n.hostId]?.data?.interfaces.filter(i => mode.value ? compatible(i, mode.value) : i.usable) ?? []
  }
  function fill(n: InstallNode) {
    const row = reads[n.hostId]
    if (!row?.data) return
    const choices = cards(n)
    if (!row.edited) {
      const only = choices.length === 1 ? choices[0] : undefined
      n.interfaceName = only?.name
      n.address = only?.ipv4 ?? ''
    }
    if (mode.value === 'PUBLIC_WG') n.externalAddress = external(row.data, n.address)
    else delete n.externalAddress
  }
  function pick(n: InstallNode, index: number) {
    const row = reads[n.hostId]!
    row.edited = true
    row.manual = index === -1
    const item = cards(n)[index]
    n.address = item?.ipv4 ?? ''
    n.interfaceName = item?.name
    fill(n)
  }
  function manualAddress(n: InstallNode, ip: string) {
    const row = reads[n.hostId]!
    row.edited = true
    n.address = ip.trim()
    const matches = cards(n).filter(i => i.ipv4 === n.address)
    n.interfaceName = matches.length === 1 ? matches[0]!.name : undefined
    fill(n)
  }
  function remove(id: number) {
    controllers.get(id)?.abort()
    controllers.delete(id)
    delete reads[id]
  }
  async function load(id: number) {
    if (!supported.value) return
    const prev = reads[id]
    remove(id)
    const request = new AbortController()
    controllers.set(id, request)
    reads[id] = { loading: true, manual: prev?.manual, edited: prev?.edited }
    try {
      const data = await readHostNetwork(id,request.signal)
      if (request.signal.aborted) return
      if (data.hostId !== id) throw new Error('返回的主机信息不一致，请重新读取')
      reads[id]!.data = data
      const node = nodes.value.find(n => n.hostId === id)
      if (node) fill(node)
    } catch (e) {
      if (!request.signal.aborted) reads[id]!.error = toErrorText(e, '读取网卡失败，请重新读取')
    } finally {
      if (!request.signal.aborted) reads[id]!.loading = false
    }
  }
  watch(mode, () => nodes.value.forEach(fill))
  onBeforeUnmount(() => controllers.forEach(c => c.abort()))
  function addressIssue(n: InstallNode) {
    const row = reads[n.hostId]
    if (row?.loading) return '正在读取网卡'
    if (row?.error) return row.error
    if (!n.address) return '请选择节点通信地址'
    if (!ipv4(n.address)) return '请填写网卡的 IPv4 地址，不能使用域名或端口'
    if (!supported.value) return ''
    const info = row?.data
    if (!info) return '未获取网卡信息，请重新读取'
    if (info.conflicts?.length) return '路由与 K3s 网段冲突，需调整网络规划'
    if (!cards(n).some(c => c.ipv4 === n.address && c.name === n.interfaceName)) return '所选地址已失效或与模式不符，请重新选择网卡'
    if (mode.value === 'PUBLIC_WG') {
      if (info.wireguardSupport !== 'SUPPORTED') return '未确认 WireGuard 内核支持'
      if (!n.externalAddress || n.externalAddress !== external(info, n.address)) return '公网地址未核实，请配置一对一映射或使用 VPN'
    }
    return ''
  }
  return { supported, selected, mode, reads, pending, load, remove, cards, pick, manualAddress, addressIssue }
}
