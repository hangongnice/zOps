import { Capacitor, registerPlugin, type PluginListenerHandle } from '@capacitor/core'
import { App } from '@capacitor/app'
import { ref, shallowRef } from 'vue'
import { message } from './api'
import { version, releaseNotes } from '../../package.json'

interface Update {
  current: string
  available: boolean
  version?: string
  bytes?: number
  notes?: string
  sha256?: string
  resumeBytes?: number
}
const bridge = registerPlugin<{
  check(o: { origin: string }): Promise<Update>
  install(o: { sha256: string }): Promise<void>
  addListener(name: 'progress', cb: (v: { percent: number }) => void): Promise<PluginListenerHandle>
}>('AppUpdates')

export const androidUpdates = Capacitor.getPlatform() === 'android'
export const installedVersion = ref(version)
export const releaseHistory = [
  { version, notes: releaseNotes },
  { version: '3.1.13', notes: '调整登录页首屏绘制顺序，优化大列表清空搜索时的卡片复用。主机页新增重置入口，可保留关键词并一次撤销分组、状态和排序。' },
  { version: '3.1.12', notes: '精简安装包，优化登录空间切换、主机搜索与清空后的列表恢复。搜索键可收起键盘，保留筛选和排序。沿用 3.1.11 的告警阈值对照与 AI 草稿保护。' },
  { version: '3.1.11', notes: '值班和告警详情可对照阈值，优化主机、待办、文件、终端与工具布局。AI 排查标明只读或部署，替换手写草稿前先确认。' },
  { version: '3.1.10', notes: '优化登录首屏和主应用加载，减少清空主机搜索时的重复计算。状态筛选隐藏搜索结果时，可保留关键词、分组和排序查看匹配主机。' },
  { version: '3.1.9', notes: '值班首页换上网页版富士山，适配浅色和深色。登录字段与空间切换提前可用，减少小列表搜索时的重复渲染，支持按 Esc 清空关键词。' },
  { version: '3.1.8', notes: '优化首屏挂载和小列表连续检索，登录时并行核对身份与服务空间。主机搜索无结果时可仅清空关键词，保留状态、分组和排序。' },
  { version: '3.1.7', notes: '精简登录首屏，优化小列表检索和筛选反馈。文件页在刷新、切换或返回前保护未保存的目录名和重命名草稿。' },
  { version: '3.1.6', notes: '精简启动资源，优化登录表单、键盘操作和小列表首次搜索。审批页返回前台时重新核对申请状态，申请到期后停止操作。' },
  { version: '3.1.5', notes: '提前显示登录页，优化清空主机搜索和返回工具页的操作。完善值班概览、趋势查看和更新来源校验，首次改密前核对服务空间。' },
  { version: '3.1.4', notes: '精简启动加载，优化小屏登录和概览刷新。登录页顶部可直接检查更新。改善长公告阅读与确认，修复告警排查和交接回执提示。' },
  { version: '3.1.3', notes: '新增紧凑主机视图，优化值班概览和长会话定位。文件、审计、消息返回时保留筛选和阅读位置。完善团队交接、终端断线与表单保护。' },
  { version: '3.1.2', notes: '新增主机负载排序、会话内查找和目录搜索。改进指标图、审计详情和受控终端按键。' },
  { version: '3.1.1', notes: '优化主机页首次搜索、筛选与滚动，加快长会话和主机选择器打开速度。' },
  { version: '3.1.0', notes: '新增主机收藏、分组与离线快照，改进 AI 草稿、值班提醒、消息筛选、终端快捷键和更新重试。' },
  { version: '3.0.0', notes: '重做值班概览、主机筛选、排查和工具界面，修复长会话重连后文字缺失。' },
  { version: '2.8.1', notes: '修复跨端模型密钥设置与主机核验重试，正式版要求 HTTPS。' }
]
export const updateOpen = ref(false),
  checking = ref(false),
  downloading = ref(false),
  progress = ref(0)
export const latest = shallowRef<Update>(),
  updateError = ref(''),
  retryInstall = ref(false),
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
    const next = value.trim() ? normalize(value) : ''
    localStorage.setItem('zops.updateOrigin', next)
    custom.value = next
    void checkUpdate(true)
    return ''
  } catch (e) {
    latest.value = undefined
    checkedAt = 0
    return e instanceof DOMException ? '无法写入本机设置' : message(e)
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
  retryInstall.value = false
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
  progress.value = Math.floor(100 * (latest.value?.resumeBytes || 0) / (latest.value?.bytes || 1))
  let listener: PluginListenerHandle | undefined
  try {
    listener = await bridge.addListener('progress', (v) => (progress.value = v.percent))
    await bridge.install({ sha256 })
    installerOpened.value = true
    retryInstall.value = false
  } catch (e) {
    retryInstall.value = true
    updateError.value = message(e)
  } finally {
    downloading.value = false
    await listener?.remove().catch(() => {})
  }
}
