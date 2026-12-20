import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { changeOwnPassword } from '@/api/user'
import { useAuthStore } from '@/stores/auth'

/** 修改密码：校验规则、保存与草稿快照。成功后清登录态并回到登录页。 */
export function useSettingsPassword() {
  const router = useRouter()
  const auth = useAuthStore()
  const passwordForm = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' })
  const passwordSaving = ref(false)

  async function savePassword(): Promise<boolean> {
    if (!passwordForm.oldPassword) {
      ElMessage.warning('请输入当前密码')
      return false
    }
    if (passwordForm.newPassword.length < 8) {
      ElMessage.warning('新密码至少 8 位')
      return false
    }
    if (/^\p{Nd}+$/u.test(passwordForm.newPassword)) {
      ElMessage.warning('密码不能是纯数字，请混合字母或符号')
      return false
    }
    if (passwordForm.newPassword !== passwordForm.confirmPassword) {
      ElMessage.warning('两次输入的新密码不一致')
      return false
    }
    passwordSaving.value = true
    try {
      const r = await changeOwnPassword(passwordForm.oldPassword, passwordForm.newPassword)
      if (r.code !== 0) {
        ElMessage.error(r.message)
        return false
      }
      ElMessage.success('密码已修改，请重新登录')
      auth.clear()
      router.push('/login')
      return true
    } catch (e) {
      ElMessage.error(toErrorText(e, '修改失败'))
      return false
    } finally {
      passwordSaving.value = false
    }
  }

  // 密码区没有“加载基线”动作：进入页面时三个输入框都是空，草稿守卫在装配时记录基线
  return reactive({
    passwordForm,
    passwordSaving,
    savePassword,
    snapshot: () => ({ ...passwordForm }),
  })
}
