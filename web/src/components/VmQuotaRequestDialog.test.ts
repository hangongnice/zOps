import { flushPromises, mount } from '@vue/test-utils'
import { ElInput } from 'element-plus/es/components/input/index'
import { expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { resolve } from 'node:path'
import VmQuotaRequestDialog from './VmQuotaRequestDialog.vue'

const require = createRequire(import.meta.url)
const stylePaths = [
  require.resolve('element-plus/theme-chalk/el-input.css'),
  ...['tokens.css', 'theme.css', 'themes.css', 'panel-skin.css'].map(file => resolve('src/styles', file)),
]

function luminance(color: string) {
  expect(color).toMatch(/^(#[\da-f]{6}|rgb\()/i)
  const channels = color.startsWith('#')
    ? color.slice(1).match(/.{2}/g)!.map(channel => parseInt(channel, 16))
    : color.match(/[\d.]+/g)!.map(Number)
  expect(channels).toHaveLength(3)
  return channels.map(channel => {
    const value = channel / 255
    return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4
  }).reduce((sum, value, i) => sum + value * [0.2126, 0.7152, 0.0722][i], 0)
}

it.each(['sunny', 'night'])('%s 主题下额度申请字数计数器达到 4.5:1 且底色与输入框一致', async (theme) => {
  const root = document.documentElement
  const previous = root.dataset.theme
  root.dataset.theme = theme
  const styles = stylePaths.map(path => {
    const sheet = document.createElement('style')
    sheet.textContent = readFileSync(path, 'utf8')
    document.head.append(sheet)
    return sheet
  })
  const wrapper = mount(VmQuotaRequestDialog, {
    attachTo: document.body,
    props: { modelValue: true, teamId: 1 },
    global: {
      components: { ElInput },
      stubs: {
        ElDialog: { template: '<section><slot /><slot name="footer" /></section>' },
        ElInputNumber: true,
        ElButton: true,
      },
    },
  })
  try {
    await flushPromises()
    const count = wrapper.get('.el-input__count')
    expect(count.text()).toBe('0 / 500')
    const { color, backgroundColor } = getComputedStyle(count.element)
    const textarea = wrapper.get('#vm-quota-req-reason').element
    expect(backgroundColor).toBe(getComputedStyle(textarea).backgroundColor)
    const light = luminance(color)
    const dark = luminance(backgroundColor)
    expect((Math.max(light, dark) + 0.05) / (Math.min(light, dark) + 0.05)).toBeGreaterThanOrEqual(4.5)
  } finally {
    wrapper.unmount()
    styles.forEach(sheet => sheet.remove())
    if (previous === undefined) delete root.dataset.theme
    else root.dataset.theme = previous
  }
})
