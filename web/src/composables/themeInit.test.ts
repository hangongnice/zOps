import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { runInNewContext } from 'node:vm'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const source = readFileSync(resolve(process.cwd(), 'public/theme-init.js'), 'utf8')

beforeEach(() => {
  vi.resetModules()
  localStorage.clear()
  document.documentElement.removeAttribute('style')
  document.head.innerHTML = '<meta name="theme-color" content="">'
})

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

async function checkInitialPaint(dark: boolean, saved?: string | null) {
  vi.stubGlobal('matchMedia', vi.fn(() => ({ matches: dark })))
  runInNewContext(source, { document, localStorage, window: { matchMedia: () => ({ matches: dark }) } })
  const { useTheme, DEFAULT_SKIN } = await import('./useTheme')
  const { currentSkin, currentTheme } = useTheme()
  expect(document.documentElement.dataset.skin).toBe('prism')
  expect(currentSkin.value).toBe('prism')
  expect(currentTheme.value).toBe(saved === 'night' || (!saved && dark) ? 'night' : 'sunny')
  const selected = { id: currentTheme.value, background: DEFAULT_SKIN[currentTheme.value] }
  const expected = document.createElement('div')
  expected.style.backgroundColor = selected.background
  expect(document.documentElement.dataset.theme).toBe(selected.id)
  expect(document.documentElement.style.backgroundColor).toBe(expected.style.backgroundColor)
  expect(document.documentElement.style.colorScheme).toBe(selected.id === 'night' ? 'dark' : 'light')
  expect(document.querySelector('meta[name="theme-color"]')?.getAttribute('content')).toBe(selected.background)
}

describe('首屏主题与运行时保持一致', () => {
  it.each([null, '', 'sunny', 'night', 'paper', 'bloom', 'unknown'])('保存值 %s 在浅色系统下不闪变', async (saved) => {
    if (saved !== null) localStorage.setItem('aiops.theme', saved)
    await checkInitialPaint(false, saved)
  })

  it.each([null, '', 'sunny', 'night', 'paper', 'bloom', 'unknown'])('保存值 %s 在深色系统下不闪变', async (saved) => {
    if (saved !== null) localStorage.setItem('aiops.theme', saved)
    await checkInitialPaint(true, saved)
  })

  it('存储不可用时仍与运行时一样跟随系统', async () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('存储不可用') })
    await checkInitialPaint(true)
  })
})

it.each(['prism', 'tide', 'azure', 'watch', 'jade', 'unknown', 'constructor'])('皮肤 %s 的首屏与运行时一致', async skin => {
  localStorage.setItem('aiops.skin', skin)
  localStorage.setItem('aiops.theme', 'night')
  const { skins, DEFAULT_SKIN } = await import('./useTheme')
  const selected = skins.find(s => s.id === skin) ?? DEFAULT_SKIN
  if (skin === 'azure') expect(selected.id).toBe('prism')
  for (const mode of ['', 'sunny', 'night', 'invalid']) {
    if (selected.id !== 'prism') localStorage.setItem('aiops.theme.' + selected.id, mode)
    vi.resetModules()
    runInNewContext(source, { document, localStorage, window: {} })
    const { currentSkin, currentTheme } = (await import('./useTheme')).useTheme()
    expect(currentSkin.value).toBe(selected.id)
    expect(document.documentElement.dataset.skin).toBe(selected.id)
    expect(document.documentElement.dataset.theme).toBe(currentTheme.value)
    expect(document.querySelector('meta[name="theme-color"]')?.getAttribute('content')).toBe(selected[currentTheme.value])
  }
})
