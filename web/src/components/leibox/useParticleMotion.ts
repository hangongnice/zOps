import { computed, onScopeDispose, ref } from 'vue'
import { useMotion } from '@/ridge/motion'

// 跟随工作区偏好与操作系统。后台页不保留绘制循环。
export function useParticleMotion() {
  const { effective } = useMotion()
  const media = window.matchMedia?.('(prefers-reduced-motion: reduce)')
  const visible = ref(!document.hidden)
  const reduced = ref(!!media?.matches)
  const onMedia = () => { reduced.value = !!media?.matches }
  const onVisibility = () => { visible.value = !document.hidden }
  media?.addEventListener('change', onMedia)
  document.addEventListener('visibilitychange', onVisibility)
  onScopeDispose(() => {
    media?.removeEventListener('change', onMedia)
    document.removeEventListener('visibilitychange', onVisibility)
  })
  return computed(() => effective.value === 'comfort' && !reduced.value && visible.value)
}
