import { computed, onBeforeUnmount, ref, watch, type Ref } from 'vue'
import { listWebsiteClusters, type WebsiteCluster } from '@/api/websiteReleases'
import { toErrorText } from '@/api/http'

export function useWebsiteClusters(projectId: Ref<string | undefined>, hostId: Ref<number | null>) {
  const sites = ref<WebsiteCluster[]>([])
  const loading = ref(false)
  const error = ref('')
  const pending = computed(() => sites.value.some(s => ['REVIEW', 'QUEUED', 'DEPLOYING', 'ACTIVATING'].includes(s.status)))
  let request = 0

  async function refresh() {
    if (!projectId.value || !hostId.value) return
    const current = ++request
    loading.value = true
    try {
      const res = await listWebsiteClusters(projectId.value, hostId.value)
      if (current !== request) return
      if (res.code !== 0) throw new Error(res.message || '读取网站集群失败')
      sites.value = res.data
      error.value = ''
    } catch (e) {
      if (current === request) error.value = toErrorText(e, '读取网站集群失败')
    } finally {
      if (current === request) loading.value = false
    }
  }

  function accept(site: WebsiteCluster) {
    if (site.projectId !== projectId.value) return
    ++request
    loading.value = false
    sites.value = [site, ...sites.value.filter(s => s.id !== site.id)]
    error.value = ''
  }

  watch([projectId, hostId], () => {
    ++request
    sites.value = []
    error.value = ''
    loading.value = false
    void refresh()
  }, { immediate: true, flush: 'sync' })
  onBeforeUnmount(() => { ++request })
  return { sites, loading, error, pending, refresh, accept }
}
