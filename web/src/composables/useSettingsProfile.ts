import { reactive, ref } from 'vue'
import type { SettingsDraftKey } from './settingsDraftKeys'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { getMe, updateMyProfile, type MeInfo } from '@/api/user'
import { useAuthStore } from '@/stores/auth'

/** 个人资料：加载、保存与草稿快照。保存成功后返回 true。 */
export function useSettingsProfile(notifySaved: (key: SettingsDraftKey) => void) {
  const auth = useAuthStore()
  const me = ref<MeInfo | null>(null)
  const profileForm = reactive({ nickname: '' })
  const profileSaving = ref(false)

  /** 加载当前账号；返回是否管理员。失败时保持原状态。 */
  async function loadMe(): Promise<boolean> {
    try {
      const r = await getMe()
      if (r.code === 0) {
        me.value = r.data
        auth.setAdmin(r.data.admin)
        profileForm.nickname = r.data.nickname || r.data.username
        notifySaved('profile')
        return r.data.admin
      }
    } catch {
      // 加载失败保持未登录态展示，不阻塞其它设置
    }
    return false
  }

  async function saveProfile(): Promise<boolean> {
    const nickname = profileForm.nickname.trim()
    if (!nickname) {
      ElMessage.warning('请输入昵称')
      return false
    }
    profileSaving.value = true
    try {
      const r = await updateMyProfile(nickname)
      if (r.code !== 0) {
        ElMessage.error(r.message)
        return false
      }
      me.value = r.data
      profileForm.nickname = r.data.nickname
      auth.setNickname(r.data.nickname)
      notifySaved('profile')
      return true
    } catch (e) {
      ElMessage.error(toErrorText(e, '保存失败'))
      return false
    } finally {
      profileSaving.value = false
    }
  }

  return reactive({
    me,
    profileForm,
    profileSaving,
    loadMe,
    saveProfile,
    snapshot: () => ({ ...profileForm }),
  })
}
