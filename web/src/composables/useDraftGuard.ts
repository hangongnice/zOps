import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { ElMessageBox } from '@/plugins/element-plus'

/** Drafts and snapshots stay in memory, including credential inputs. */
export function useDraftGuard<T extends string>(sources: Record<T, () => unknown>, enabled = () => true) {
  const snapshots = ref<Record<string, string>>({})
  const serialize = (key: T) => JSON.stringify(sources[key]())

  /**
   * 记一次基线。
   *
   * <p>页面首次渲染时各表单还是空值，真正的数据由 load() 异步填进来。
   * setup 阶段先记一次基线（让「改了没保存」从头就能判断），
   * <b>数据加载完成后必须调一次 {@link markAllSaved} 重新对齐</b>：
   * 否则「数据加载进来」这件事本身会被当成用户改了东西，
   * 表现就是「什么都没干，一离开就弹未保存」。
   */
  function markSaved(key: T) {
    snapshots.value[key] = serialize(key)
  }

  /** 数据加载完成后把所有来源重新对齐成基线（不是保存，只是承认当前状态是干净的）。 */
  function markAllSaved() {
    for (const key of Object.keys(sources) as T[]) snapshots.value[key] = serialize(key)
  }

  for (const key of Object.keys(sources) as T[]) markSaved(key)

  const dirty = computed(() => (Object.keys(sources) as T[]).some(key => snapshots.value[key] !== serialize(key)))
  const beforeUnload = (event: BeforeUnloadEvent) => {
    if (!enabled() || !dirty.value) return
    event.preventDefault()
    event.returnValue = ''
  }
  onMounted(() => window.addEventListener('beforeunload', beforeUnload))
  onBeforeUnmount(() => window.removeEventListener('beforeunload', beforeUnload))
  onBeforeRouteLeave(async () => {
    if (!enabled() || !dirty.value) return true
    try {
      await ElMessageBox.confirm('当前页面有未保存的修改，离开后将丢失。', '未保存的修改', {
        confirmButtonText: '放弃修改并离开', cancelButtonText: '继续编辑',
        type: 'warning', closeOnClickModal: false,
      })
      return true
    } catch { return false }
  })
  return { dirty, markSaved, markAllSaved }
}
