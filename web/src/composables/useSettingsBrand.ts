import { workspacePath, workspaceResource } from '@/utils/workspace'
import { computed, reactive, ref } from 'vue'
import type { SettingsDraftKey } from './settingsDraftKeys'
import { ElMessage, ElMessageBox } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  clearLogo,
  updateSetting,
  uploadLogo,
  useEmojiLogo,
  type FullSetting,
} from '@/api/setting'

const LOGO_EMOJI = 'emoji'
const LOGO_IMAGE = 'image'
/** 普通 logo 仍按 1 GiB 上限，提示文案保持 1GB */
const MAX_LOGO_BYTES = 8 * 1024 ** 2

/** 品牌与注册：字段、logo 状态与保存。只接管 system 分类的表单字段。 */
export function useSettingsBrand(
  isAdmin: () => boolean,
  loaded: () => boolean,
  notifySaved: (key: SettingsDraftKey) => void,
) {
  const systemName = ref('')
  const shortName = ref('')
  const logoEmoji = ref('')
  const registrationEnabled = ref(true)
  const registrationEmailVerify = ref(false)

  const presetEmojis = ['⚡', '🛠', '🖥', '⚙', '🔧', '🚀', '🌐', '📡', '🧭', '🔍']
  const logoType = ref<string>(LOGO_EMOJI)
  const logoUrl = ref('')
  const logoFileName = ref('')
  const uploading = ref(false)
  let uploadRequest: AbortController | undefined
  const saving = ref(false)
  const fileInput = ref<HTMLInputElement | null>(null)
  const isImageLogo = computed(() => logoType.value === LOGO_IMAGE)

  /** 从 getFullSetting 的扁平配置恢复品牌与注册字段 */
  function load(data: FullSetting, personal = false) {
    systemName.value = data['system.name'] || 'zOps · 智维 AI 服务器运维平台'
    shortName.value = data['system.short_name'] || '智维'
    logoEmoji.value = data['system.logo_emoji'] || ''
    logoType.value = data['system.logo_type'] || LOGO_EMOJI
    const f = data['system.logo_file'] || ''
    logoFileName.value = f
    logoUrl.value = f ? workspacePath(`/api/files/${f}`) : ''
    const rawRegistration = (data[personal ? 'system.personal_registration_enabled' : 'system.registration_enabled'] || '').trim()
    registrationEnabled.value = rawRegistration === '' ? false : rawRegistration.toLowerCase() === 'true'
    const rawEmailVerify = (data['system.registration_email_verify'] || '').trim()
    registrationEmailVerify.value = rawEmailVerify.toLowerCase() === 'true'
    notifySaved('system')
  }

  function pickFile() {
    if (!isAdmin()) {
      ElMessage.warning('仅管理员可修改 Logo')
      return
    }
    fileInput.value?.click()
  }

  /** 模板 ref 写入：子组件通过函数 ref 把自己的 input 交回页面状态 */
  function setFileInput(el: unknown) {
    fileInput.value = (el as HTMLInputElement | null) ?? null
  }

  async function onFilePicked(e: Event) {
    const target = e.target
    if (!(target instanceof HTMLInputElement)) return
    const input = target
    const file = input.files && input.files.length > 0 ? input.files[0] : null
    input.value = ''
    if (!file || uploading.value) return

    if (file.size > MAX_LOGO_BYTES) {
      ElMessage.error(`图片不能超过 8 MiB（当前 ${Math.round(file.size / 1024)}KB）`)
      return
    }
    if (!/^image\//.test(file.type)) {
      ElMessage.error('请选择图片文件（PNG / JPG / GIF / WebP / ICO）')
      return
    }

    uploading.value = true
    uploadRequest = new AbortController()
    try {
      const r = await uploadLogo(file, uploadRequest.signal)
      if (r.code === 0) {
        logoType.value = LOGO_IMAGE
        logoUrl.value = workspaceResource(r.data.url) ?? ''
        logoFileName.value = r.data.fileName
        ElMessage.success('已上传并切换为图片 Logo')
      } else {
        ElMessage.error(r.message)
      }
    } catch (err) {
      if (uploadRequest.signal.aborted) ElMessage.warning('已取消上传请求，请刷新核对当前图片')
      else ElMessage.error(toErrorText(err, '上传失败'))
    } finally {
      uploadRequest = undefined
      uploading.value = false
    }
  }

  async function switchToEmoji() {
    if (!isAdmin()) return
    const r = await useEmojiLogo()
    if (r.code === 0) {
      logoType.value = LOGO_EMOJI
      ElMessage.success('已切换为图标')
    } else {
      ElMessage.error(r.message)
    }
  }

  async function useBuiltinLogo() {
    if (!isAdmin()) return
    logoEmoji.value = ''
    if (isImageLogo.value) await switchToEmoji()
  }

  async function pickEmoji(e: string) {
    if (!isAdmin()) return
    logoEmoji.value = e
    if (isImageLogo.value) await switchToEmoji()
  }

  async function switchToImage() {
    if (!isAdmin()) return
    const r = await updateSetting({ logoType: LOGO_IMAGE })
    if (r.code === 0) {
      logoType.value = LOGO_IMAGE
      ElMessage.success('已切换为图片 Logo')
    } else {
      ElMessage.error(r.message)
    }
  }

  async function doClearLogo() {
    if (!isAdmin()) return
    try {
      await ElMessageBox.confirm(
        '删除后 Logo 将恢复为图标样式，是否继续？',
        '删除图片 Logo',
        { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' },
      )
    } catch {
      return
    }
    const r = await clearLogo()
    if (r.code === 0) {
      logoType.value = LOGO_EMOJI
      logoUrl.value = ''
      logoFileName.value = ''
      ElMessage.success('已删除')
    } else {
      ElMessage.error(r.message)
    }
  }

  async function save(): Promise<boolean> {
    if (!loaded()) {
      ElMessage.warning('设置尚未加载成功，不能保存')
      return false
    }
    if (!isAdmin()) {
      ElMessage.warning('仅管理员可修改系统设置')
      return false
    }
    saving.value = true
    try {
      const r = await updateSetting({
        systemName: systemName.value,
        shortName: shortName.value,
        logoEmoji: logoEmoji.value,
        registrationEnabled: registrationEnabled.value,
        registrationEmailVerify: registrationEmailVerify.value,
      })
      if (r.code !== 0) {
        ElMessage.error(r.message)
        return false
      }
      notifySaved('system')
      ElMessage.success('已保存')
      document.title = systemName.value
      return true
    } catch (e) {
      ElMessage.error(toErrorText(e, '保存失败'))
      return false
    } finally {
      saving.value = false
    }
  }

  return reactive({
    systemName,
    shortName,
    logoEmoji,
    registrationEnabled,
    registrationEmailVerify,
    presetEmojis,
    logoType,
    logoUrl,
    logoFileName,
    uploading,
    cancelUpload: () => uploadRequest?.abort(),
    saving,
    fileInput,
    isImageLogo,
    load,
    save,
    pickFile,
    setFileInput,
    onFilePicked,
    switchToEmoji,
    useBuiltinLogo,
    pickEmoji,
    switchToImage,
    doClearLogo,
    snapshot: () => ({
      systemName: systemName.value,
      shortName: shortName.value,
      logoEmoji: logoEmoji.value,
      registrationEnabled: registrationEnabled.value,
      registrationEmailVerify: registrationEmailVerify.value,
    }),
  })
}

export { LOGO_EMOJI, LOGO_IMAGE }
