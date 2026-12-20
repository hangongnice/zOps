import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'
import { expect, it } from 'vitest'
import { DEFAULT_SKIN, themes } from '@/composables/useTheme'

const read = (file:string) => readFileSync(file, 'utf8')
const files = (dir:string, suffix:string) => readdirSync(dir, {recursive:true, encoding:'utf8'})
  .filter(file => file.endsWith(suffix)).map(file => join(dir, file))

it('工作区基色与启动脚本、主题预览、浏览器颜色一致', () => {
  const [day, night] = read('src/styles/tokens.css').split(':root[data-theme=night]')
  for (const theme of themes) {
    const tokens = theme.id === 'night' ? night : day
    expect(tokens).toContain('--bg-app: ' + theme.background)
    expect(tokens).toContain('--accent: ' + theme.colors[1])
    expect(tokens).toContain('--text: ' + theme.colors[2])
    expect(read('public/theme-init.js')).toContain(theme.id + ": '" + theme.background + "'")
  }
  expect(read('index.html')).toContain('name="theme-color" content="' + DEFAULT_SKIN.sunny + '"')
})

it('应用图标底色由组件控制，不用全局规则盖掉品牌底板', () => {
  expect(read('src/views/deploy/AppStoreView.vue')).toMatch(/\.as-icon-box:has\(img\)\s*\{\s*background:\s*#f8faff/i)
  expect(files('src','.css').map(read).join('\n')).not.toMatch(/\.as-icon-box\s*\{[^}]*background/)
})

it('业务动效遵守统一偏好，不引入全属性过渡或全局选择器提权', () => {
  const components = [...files('src','.vue'),...files('src','.css')]
  expect(components.filter(p => /transition:\s*all\b|prefers-reduced-motion/.test(read(p)))).toEqual([])
  const css = [...files('src/styles','.css'), ...files('src/ridge','.css')].map(read).join('\n')
  expect(css).not.toContain(':root:root')
  expect(css.match(/::view-transition-new\(root\)/g)).toHaveLength(1)
  expect(css.match(/!important/g)?.length ?? 0).toBeLessThanOrEqual(39)
})

it('首屏山景和新增 PNG 控制在 300 KiB 内', () => {
  for (const file of [...files('src/assets','.png'), 'src/assets/ridge/ridge.webp']) {
    expect(statSync(file).size, file).toBeLessThanOrEqual(300 * 1024)
  }
})

function luminance(hex:string) {
  const digits = hex.length === 4 ? [...hex.slice(1)].map(c => c + c).join('') : hex.slice(1)
  const channels = digits.match(/../g)!.map(value => parseInt(value,16) / 255)
  return channels.reduce((sum, c, i) =>
    sum + (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4) * [0.2126,0.7152,0.0722][i], 0)
}

it('两套主题的风险标签、护栏说明和高危按钮正文对比度至少为 4.5', () => {
  const css = read('src/styles/tokens.css')
  for (const block of css.split(':root[data-theme=night]')) {
    const colors = new Map([...block.matchAll(/--([\w-]+):\s*(#[\da-f]{3}(?:[\da-f]{3})?|var\(--[\w-]+\));/gi)]
      .map(([, key, value]) => [key, value]))
    function contrast(fg:string, bg:string) {
      const values = [fg, bg].map(key => {
        const raw = colors.get(key)!
        const color = raw.startsWith('var(') ? colors.get(raw.slice(6,-1))! : raw
        return luminance(color)
      }).sort((a,b) => a-b)
      expect((values[1] + 0.05) / (values[0] + 0.05), fg + ' / ' + bg).toBeGreaterThanOrEqual(4.5)
    }
    for (const key of ['warn','success','danger']) {
      for (const surface of ['bg-card','bg-input',key + '-soft']) {
        contrast(key + '-text', surface)
        contrast(key, surface)
      }
    }
    contrast('on-danger','danger')
  }
})

it('短写的 RGB 颜色与六位颜色亮度相同', () => {
  expect(luminance('#fff')).toBe(1)
  expect(luminance('#13a')).toBe(luminance('#1133aa'))
})
