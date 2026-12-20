import { Capacitor, registerPlugin, type PluginListenerHandle } from '@capacitor/core'
import { App } from '@capacitor/app'
import { ref, shallowRef } from 'vue'
import { message } from './api'
import { version } from '../../package.json'

interface Update {
  current: string
  available: boolean
  version?: string
  bytes?: number
  notes?: string
  sha256?: string
}
const bridge = registerPlugin<{
  check(o: { origin: string }): Promise<Update>
  install(o: { sha256: string }): Promise<void>
  addListener(name: 'progress', cb: (v: { percent: number }) => void): Promise<PluginListenerHandle>
}>('AppUpdates')

export const androidUpdates = Capacitor.getPlatform() === 'android'
export const installedVersion = ref(version)
export const updateOpen = ref(false),
  checking = ref(false),
  downloading = ref(false),
  progress = ref(0)
export const latest = shallowRef<Update>(),
  updateError = ref(''),
  installerOpened = ref(false)
export const origin = ref(''),
  custom = ref(localStorage.getItem('zops.updateOrigin') || '')
let checkedAt = 0
const source = () => custom.value || import.meta.env.VITE_UPDATE_ORIGIN?.trim() || ''
function normalize(input: string) {
  if (!/^https?:\/\/[^/?#\s\\]+\/?$/i.test(input.trim()))
    throw Error('请填写更新服务地址，例如 https://ops.example.com')
  const url = new URL(input.trim())
  if (url.username || url.password || (url.protocol !== 'https:' && url.hostname !== '127.0.0.1'))
    throw Error('更新来源需要使用 HTTPS')
  return url.origin
}
export function sourceChange(value: string) {
  try {
    custom.value = value.trim() ? normalize(value) : ''
    localStorage.setItem('zops.updateOrigin', custom.value)
    void checkUpdate(true)
  } catch (e) {
    updateError.value = message(e)
  }
}
export async function checkUpdate(manual = false) {
  if (!androidUpdates) return
  if (manual) updateOpen.value = true
  if (checking.value || downloading.value) return
  const active = source()
  if (
    !manual &&
    (!active || updateOpen.value || (active === origin.value && Date.now() - checkedAt < 6 * 3600000))
  )
    return
  checking.value = true
  updateError.value = ''
  installerOpened.value = false
  latest.value = undefined
  origin.value = active
  try {
    if (!active) throw Error('请先在“更新来源”中设置 HTTPS 更新服务地址')
    installedVersion.value = (await App.getInfo()).version
    const result = await bridge.check({ origin: normalize(active) })
    if (active === source()) {
      latest.value = result
      checkedAt = Date.now()
    }
  } catch (e) {
    updateError.value = message(e)
    checkedAt = 0
  } finally {
    checking.value = false
    if (active !== source()) void checkUpdate(manual)
  }
}
export async function installUpdate() {
  const sha256 = latest.value?.sha256
  if (downloading.value || checking.value || !sha256) return
  if (origin.value !== source()) return checkUpdate(true)
  downloading.value = true
  installerOpened.value = false
  updateError.value = ''
  progress.value = 0
  let listener: PluginListenerHandle | undefined
  try {
    listener = await bridge.addListener('progress', (v) => (progress.value = v.percent))
    await bridge.install({ sha256 })
    installerOpened.value = true
  } catch (e) {
    updateError.value = message(e)
  } finally {
    downloading.value = false
    await listener?.remove()
  }
}
