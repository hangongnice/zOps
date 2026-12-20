import { afterEach, expect, it, vi } from 'vitest'
import { initTheme, setSkin, setTheme, useTheme, validTheme, THEME_KEY } from './useTheme'
afterEach(() => { vi.restoreAllMocks(); setTheme('sunny') })
it('validates theme identifiers and persists changes without replacing page DOM', () => {
  setSkin('prism')
  document.body.innerHTML = '<input id="draft" value="未发送内容">'
  const input = document.getElementById('draft')
  for (const id of ['night', 'sunny']) {
    setTheme(id)
    expect(document.documentElement.dataset.theme).toBe(id)
    expect(localStorage.getItem(THEME_KEY)).toBe(id)
    expect(document.getElementById('draft')).toBe(input)
  }
  expect(validTheme('invalid')).toBe('sunny')
})
it('restores and synchronizes saved preferences including removal', () => {
  setSkin('prism')
  localStorage.setItem(THEME_KEY, 'night'); initTheme()
  expect(useTheme().currentTheme.value).toBe('night')
  localStorage.setItem(THEME_KEY, 'sunny')
  window.dispatchEvent(new StorageEvent('storage', { key: THEME_KEY }))
  expect(useTheme().currentTheme.value).toBe('sunny')
  localStorage.removeItem(THEME_KEY)
  window.dispatchEvent(new StorageEvent('storage', { key: THEME_KEY }))
  expect(useTheme().currentTheme.value).toBe('sunny')
})
it('still switches when storage is unavailable', () => {
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked') })
  expect(() => setTheme('night')).not.toThrow()
  expect(document.documentElement.style.colorScheme).toBe('dark')
})

it('同步其他标签的皮肤，不受非当前皮肤深浅设置影响', async () => {
  const { SKIN_KEY, setSkin } = await import('./useTheme')
  initTheme()
  localStorage.setItem('aiops.theme.tide', 'night')
  localStorage.setItem(SKIN_KEY, 'tide')
  window.dispatchEvent(new StorageEvent('storage', { key: SKIN_KEY }))
  expect(document.documentElement.dataset.skin).toBe('tide')
  expect(useTheme().currentTheme.value).toBe('night')
  window.dispatchEvent(new StorageEvent('storage', { key: THEME_KEY }))
  expect(useTheme().currentTheme.value).toBe('night')
  localStorage.clear()
  window.dispatchEvent(new StorageEvent('storage', { key:null }))
  expect(useTheme().currentSkin.value).toBe('prism')
  setSkin('invalid')
  expect(useTheme().currentSkin.value).toBe('prism')
})

it('连续选择时过期的过渡回调不能覆盖最新皮肤', async () => {
  const { setSkin } = await import('./useTheme')
  const callbacks: (() => void)[] = []
  const prior = document.startViewTransition
  document.startViewTransition = ((cb: () => void) => {
    callbacks.push(cb)
    return { skipTransition:vi.fn(), ready:Promise.resolve(), finished:Promise.resolve() }
  }) as unknown as typeof document.startViewTransition
  try {
    setSkin('tide')
    setSkin('prism')
    setSkin('tide')
    setTheme('night')
    callbacks.reverse().forEach(cb => cb())
    expect(document.documentElement.dataset.skin).toBe('tide')
    expect(document.documentElement.dataset.theme).toBe('night')
    expect(localStorage.getItem('aiops.theme.tide')).toBe('night')
  } finally {
    document.startViewTransition = prior
    setSkin('prism')
    localStorage.clear()
  }
})
