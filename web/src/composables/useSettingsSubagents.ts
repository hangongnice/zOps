import { computed, reactive, ref } from 'vue'
import type { SettingsDraftKey } from './settingsDraftKeys'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import { getMySetting, updateMySubagents, type SubagentConfig } from '@/api/setting'

export function useSettingsSubagents(notifySaved: (key: SettingsDraftKey) => void) {
  const sub = reactive({ enabled:false, max:4, depth:0, rounds:4, model:'', autoModel:false, models:[] as string[] })
  const saved = ref('')
  const subLoading = ref(false)
  const subSaving = ref(false)
  const subError = ref('')
  const saveError = ref('')
  const snapshot = () => ({ ...sub, models:[...sub.models] })
  const subDirty = computed(() => !!saved.value && saved.value !== JSON.stringify(sub))

  function accept(config: SubagentConfig) {
    Object.assign(sub, config, { model:config.model || '', autoModel:config.autoModel === true, models:[...(config.models || [])] })
    saved.value = JSON.stringify(sub)
    notifySaved('sub')
  }
  async function loadSubagents() {
    if (subLoading.value || subSaving.value) return
    subLoading.value = true
    subError.value = ''
    try {
      const r = await getMySetting()
      if (r.code !== 0 || !r.data?.subagents) throw new Error(r.message || '未取得子专家设置')
      accept(r.data.subagents)
    } catch (e) { subError.value = toErrorText(e, '读取子专家设置失败') }
    finally { subLoading.value = false }
  }
  async function saveSubagents() {
    if (!subDirty.value || subLoading.value || subSaving.value || subError.value) return
    subSaving.value = true
    saveError.value = ''
    try {
      const r = await updateMySubagents(snapshot())
      if (r.code !== 0 || !r.data?.subagents) throw new Error(r.message || '保存子专家设置失败')
      accept(r.data.subagents)
      ElMessage.success('子专家设置已保存')
    } catch (e) { saveError.value = toErrorText(e, '保存子专家设置失败') }
    finally { subSaving.value = false }
  }
  return reactive({ sub, subDirty, subSaving, subLoading, subError, saveError, subReady:computed(() => !!saved.value),
    loadSubagents, saveSubagents, snapshot })
}
