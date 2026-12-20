import { mount } from '@vue/test-utils'
import { afterEach, expect, it } from 'vitest'
import { nextTick } from 'vue'
import ThemePicker from './ThemePicker.vue'
import { setTheme } from '@/composables/useTheme'

afterEach(() => { setTheme('sunny'); document.body.innerHTML = '' })
it('opens the themed menu, selects a theme and closes with focus restored', async () => {
  const w = mount(ThemePicker, { attachTo: document.body })
  await w.get('.theme-trigger').trigger('click'); await nextTick()
  const options = document.querySelectorAll<HTMLButtonElement>('[role="menuitem"]')
  expect(options).toHaveLength(2)
  // 顺序：浅色 / 深色
  options[1]!.click(); await nextTick()
  expect(document.documentElement.dataset.theme).toBe('night')
  expect(document.querySelector('[role="menu"]')).toBeNull()
  expect(document.activeElement).toBe(w.get('.theme-trigger').element)
  w.unmount()
})
it('supports arrow navigation, Escape and outside dismissal', async () => {
  const w = mount(ThemePicker, { attachTo: document.body })
  await w.get('.theme-trigger').trigger('click'); await nextTick()
  document.dispatchEvent(new KeyboardEvent('keydown', { key: 'End', bubbles:true }))
  expect(document.activeElement?.textContent).toContain('深色')
  document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles:true }))
  await nextTick(); expect(document.querySelector('[role="menu"]')).toBeNull()
  await w.get('.theme-trigger').trigger('click'); await nextTick()
  document.body.dispatchEvent(new PointerEvent('pointerdown', { bubbles:true }))
  await nextTick(); expect(document.querySelector('[role="menu"]')).toBeNull()
  w.unmount()
})

it('顶部和外观设置同步切换皮肤，切回棱镜保留之前的深色偏好', async () => {
  const { setSkin, useTheme } = await import('@/composables/useTheme')
  const w = mount(ThemePicker, { props: { skinPicker:true }, attachTo: document.body })
  const grid = mount(ThemePicker, { props: { skinPicker:true, expanded:true } })
  try {
    setSkin('prism')
    setTheme('night')
    await w.get('.theme-trigger').trigger('click')
    const options = document.querySelectorAll<HTMLButtonElement>('[role="menuitem"]')
    expect([...options].map(b => b.querySelector('strong')?.textContent)).toEqual(['棱镜','潮汐'])
    expect(grid.findAll('button')).toHaveLength(2)
    options[1].click()
    await nextTick()
    expect(grid.get('[aria-pressed="true"]').text()).toContain('潮汐')
    expect(useTheme().currentTheme.value).toBe('sunny')
    expect(localStorage.getItem('aiops.theme')).toBe('night')
    await grid.findAll('button')[0].trigger('click')
    expect(w.text()).toContain('棱镜')
    expect(useTheme().currentTheme.value).toBe('night')
    await grid.findAll('button')[1].trigger('click')
    expect(useTheme().currentTheme.value).toBe('sunny')
    setTheme('night')
    await grid.findAll('button')[0].trigger('click')
    expect(document.documentElement.dataset.skin).toBe('prism')
    expect(document.documentElement.dataset.theme).toBe('night')
  } finally { w.unmount(); grid.unmount(); setSkin('prism'); localStorage.clear() }
})
