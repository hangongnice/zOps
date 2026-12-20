import { computed, ref, type Ref } from 'vue'
import type { ContainerItem, ContainerOverview, ImageItem } from '@/api/container'

export function referencesImage(container: ContainerItem, image: ImageItem) {
  const id = container.image.replace(/^sha256:/, '')
  return (image.repository !== '<none>' && (container.image === image.repository + ':' + image.tag
    || (image.tag === 'latest' && container.image === image.repository)))
    || (/^[a-f0-9]{12,64}$/.test(id) && image.id.replace(/^sha256:/, '').startsWith(id))
}

export function useContainerFilters(overview: Readonly<Ref<ContainerOverview | null>>) {
  const stateFilter = ref('')
  const keywordName = ref('')
  const linkedImage = ref<ImageItem | null>(null)
  const exactImage = ref('')
  const imageRefs = computed(() => [...new Set(overview.value?.containers.map(row => row.image) ?? [])].sort())
  const nameSort = ref<'ascending' | 'descending' | null>(null)

  function needsAttention(row: ContainerItem) {
    return row.state === 'dead' || row.state === 'restarting' || /\(unhealthy\)/i.test(row.status)
  }
  const attentionCount = computed(() => overview.value?.containers.filter(needsAttention).length ?? 0)
  /** 状态筛选标签，只列这台主机上真实出现过的状态，避免摆一排点进去是空的。 */
  const stateOptions = computed(() => {
    const seen = new Map<string, number>()
    for (const c of overview.value?.containers ?? []) {
      const key = c.state || 'unknown'
      seen.set(key, (seen.get(key) ?? 0) + 1)
    }
    return [...seen.entries()].map(([state, count]) => ({ state, count }))
  })

  const containerRows = computed(() => {
    const name = keywordName.value.trim().toLowerCase()
    const rows = (overview.value?.containers ?? []).filter((c) => {
      if (linkedImage.value && !referencesImage(c, linkedImage.value)) return false
      if (exactImage.value && c.image !== exactImage.value) return false
      if (stateFilter.value === 'attention') {
        if (!needsAttention(c)) return false
      } else if (stateFilter.value && (c.state || 'unknown') !== stateFilter.value) return false
      if (name && ![c.name,c.image,c.id,c.ports].some(v => v.toLowerCase().includes(name))) return false
      return true
    })
    if (nameSort.value) rows.sort((a, b) => a.name.localeCompare(b.name) * (nameSort.value === 'ascending' ? 1 : -1))
    return rows
  })

  /** 同一个状态再点一次取消筛选。 */
  function toggleState(state: string) {
    stateFilter.value = stateFilter.value === state ? '' : state
  }

  return { stateFilter, keywordName, linkedImage, exactImage, imageRefs, nameSort, attentionCount, stateOptions, containerRows, toggleState }
}
