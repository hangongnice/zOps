import { onMounted, onUnmounted, ref, watchEffect } from 'vue'
import { getSetting, type PublicSetting } from '@/api/setting'

/** 三个账号页面共用公开品牌设置，配置服务暂时不可用时仍可登录或找回密码。 */
export function useAuthPageSettings(pageTitle: string) {
  const setting = ref<PublicSetting>({
    systemName: 'zOps · 智维 AI 服务器运维平台',
    shortName: '智维',
    logoEmoji: '',
  })
  const loadingSettings = ref(true)

  async function loadSettings() {
    loadingSettings.value = true
    try {
      const result = await getSetting()
      if (result.code === 0 && result.data) setting.value = result.data
    } catch {
      // 保留默认品牌。注册入口只有在服务端明确开启后才显示。
    } finally {
      loadingSettings.value = false
    }
  }

  watchEffect(() => {
    document.title = `${setting.value.systemName || setting.value.shortName || '智维'} · ${pageTitle}`
  })
  const description = document.querySelector<HTMLMetaElement>('meta[name="description"]')
  if (description) {
    const previous = description.content
    description.content = pageTitle === '注册' ? '按所在工作空间的注册规则创建智维账号。'
      : pageTitle === '登录' ? '登录智维，进入个人或企业团队的服务器运维工作台。'
        : '通过账号验证重置智维登录密码。'
    onUnmounted(() => { description.content = previous })
  }
  onMounted(loadSettings)
  return { setting, loadingSettings, loadSettings }
}
