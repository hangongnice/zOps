import { readonly, ref } from 'vue'

export const THEME_KEY = 'aiops.theme'
export const SKIN_KEY = 'aiops.skin'
export const skins = [
  { id: 'prism', name: '棱镜', description: '原版山景与透亮侧栏', colors: ['#dbe9fc', '#2057cb', '#293449'], sunny: '#f3f6fa', night: '#101115' },
  { id: 'tide', name: '潮汐', description: '海岸灯塔，趋势与告警并排', colors: ['#acdfff', '#216ef6', '#ffbd6d'], sunny: '#f2f6fb', night: '#0d1117' },
] as const
export const DEFAULT_SKIN = skins[0]
export type SkinId = typeof skins[number]['id']
const skinOf = (id: unknown) => skins.find(s => s.id === id) ?? DEFAULT_SKIN
// 保持原版偏好键不变，各皮肤分别记忆深浅色。
const themeKey = (skin: SkinId) => skin === 'prism' ? THEME_KEY : THEME_KEY + '.' + skin
/** 顺序即主题选择器里的展示顺序；首项同时是默认主题。 */
export const themes = [
  { id: 'sunny', name: '浅色', description: '清爽明亮的默认主题', colors: ['#f3f6fa', '#2057cb', '#182133'], background: '#f3f6fa' },
  { id: 'night', name: '深色', description: '夜间与低光环境使用', colors: ['#101115', '#a7caff', '#f0f1f6'], background: '#101115' },
] as const
export type ThemeId = typeof themes[number]['id']
/** 默认主题：浅色；系统为深色时默认深色。 */
export const DEFAULT_THEME: ThemeId = 'sunny'
export function validTheme(value: unknown): ThemeId {
  return themes.some(t => t.id === value) ? value as ThemeId : DEFAULT_THEME
}
function systemPrefersDark() {
  return typeof window !== 'undefined' && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-color-scheme: dark)').matches
}
function savedSkin(): SkinId {
  try { return skinOf(localStorage.getItem(SKIN_KEY)).id } catch { return DEFAULT_SKIN.id }
}
function savedTheme(skin: SkinId): ThemeId {
  try {
    const raw = localStorage.getItem(themeKey(skin))
    if (raw) return validTheme(raw)
  } catch { /* 存储不可用时走系统偏好 */ }
  return skin === 'prism' && systemPrefersDark() ? 'night' : DEFAULT_THEME
}
const currentSkin = ref<SkinId>(savedSkin())
const currentTheme = ref<ThemeId>(savedTheme(currentSkin.value))
const saved = ref(true)
let switchVersion = 0
function apply(skin: SkinId, id: ThemeId) {
  const root = document.documentElement
  const version = ++switchVersion
  root.classList.add('theme-switching')
  root.dataset.skin = skin
  root.dataset.theme = id
  root.style.colorScheme = id === 'night' ? 'dark' : 'light'
  const background = skinOf(skin)[id]
  root.style.backgroundColor = background
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', background)
  currentSkin.value = skin
  currentTheme.value = id
  // 一次性绘制新的配色，避免旧文字和新背景在不同过渡时长内混合。
  void root.offsetWidth
  requestAnimationFrame(() => requestAnimationFrame(() => {
    if (version === switchVersion) root.classList.remove('theme-switching')
  }))
}
let themeRequest = 0
let activeTransition: ViewTransition | undefined
let requestedSkin = currentSkin.value
export function setSkin(value: unknown, source?: MouseEvent) {
  const skin = skinOf(value).id
  switchAppearance(skin, savedTheme(skin), SKIN_KEY, skin, source)
}
export function setTheme(value: unknown, source?: MouseEvent) {
  const id = validTheme(value)
  switchAppearance(requestedSkin, id, themeKey(requestedSkin), id, source)
}
function switchAppearance(skin: SkinId, id: ThemeId, key: string, value: string, source?: MouseEvent) {
  requestedSkin = skin
  const request = ++themeRequest
  activeTransition?.skipTransition()
  try { localStorage.setItem(key, value); saved.value = true } catch { saved.value = false }
  const commit = () => { if (request === themeRequest) apply(skin, id) }
  // 仅用户主动换肤时使用快照交叠；页面、输入和滚动位置保持原实例。
  if ((id === currentTheme.value && skin === currentSkin.value) || !document.startViewTransition || document.documentElement.dataset.motion === 'reduced') {
    commit()
    return
  }
  try {
    const trigger = source?.currentTarget
    const origin = trigger instanceof HTMLElement ? trigger.getBoundingClientRect() : null
    const x = origin ? origin.left + origin.width / 2 : innerWidth * .84
    const y = origin ? origin.top + origin.height / 2 : innerHeight * .08
    document.documentElement.style.setProperty('--theme-origin', x+'px '+y+'px')
    document.documentElement.style.setProperty('--theme-radius', Math.ceil(Math.hypot(Math.max(x,innerWidth-x),Math.max(y,innerHeight-y)))+'px')
    const transition = document.startViewTransition(commit)
    activeTransition = transition
    void transition.ready.catch(() => { /* 快照不可用时浏览器仍执行更新。 */ })
    void transition.finished.catch(commit).finally(() => {
      if (activeTransition === transition) activeTransition = undefined
    })
  } catch { commit() }
}
let initialized = false
export function initTheme() {
  if (initialized) return
  initialized = true
  requestedSkin = savedSkin()
  apply(requestedSkin, savedTheme(requestedSkin))
  window.addEventListener('storage', e => {
    if (e.key === SKIN_KEY || e.key === themeKey(requestedSkin) || e.key === null) {
      ++themeRequest
      activeTransition?.skipTransition()
      requestedSkin = savedSkin()
      apply(requestedSkin, savedTheme(requestedSkin))
    }
  })
}
export function useTheme() {
  return { currentTheme: readonly(currentTheme), themes, setTheme, currentSkin: readonly(currentSkin), skins, setSkin, saved: readonly(saved) }
}

/** Canvas 终端不能直接使用 CSS var；切换后将解析值赋给现有实例。 */
export function terminalTheme() {
  const css = getComputedStyle(document.documentElement)
  const read = (name: string, fallback: string) => css.getPropertyValue(name).trim() || fallback
  return {
    background: read('--term-bg', '#0d1117'), foreground: read('--term-text', '#c9d1d9'),
    cursor: read('--term-ok', '#7ee787'), selectionBackground: read('--term-selection', '#264f78'),
  }
}
