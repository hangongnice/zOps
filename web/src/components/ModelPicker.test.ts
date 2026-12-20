import { mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, expect, it } from 'vitest'
import { nextTick } from 'vue'
import ModelPicker from './ModelPicker.vue'

const wrappers: VueWrapper[] = []

const baseProps = {
  model: 'm1',
  models: ['m1', 'm2'],
  thinkingIndex: 0,
  thinkingOptions: [
    { value: 'low', label: '低' },
    { value: 'high', label: '高' },
  ],
  displayMode: 'standard' as const,
}

function mountPicker(props: Record<string, unknown> = {}) {
  const w = mount(ModelPicker, {
    attachTo: document.body,
    props: { ...baseProps, ...props },
    global: { stubs: { RouterLink: true } },
  })
  wrappers.push(w)
  return w
}

async function openMenu(w: VueWrapper) {
  await w.get('.model-tag').trigger('click')
  await nextTick()
}

function switchEl() {
  return document.querySelector<HTMLButtonElement>('[role="switch"]')
}

afterEach(() => {
  wrappers.splice(0).forEach((w) => w.unmount())
  document.body.innerHTML = ''
})

it('默认关闭，渲染原生 switch 与可聚焦的说明图标', async () => {
  const w = mountPicker()
  await openMenu(w)
  const sw = switchEl()
  expect(sw).not.toBeNull()
  expect(sw!.tagName).toBe('BUTTON')
  expect(sw!.getAttribute('type')).toBe('button')
  expect(sw!.getAttribute('aria-checked')).toBe('false')
  expect(sw!.disabled).toBe(false)
  expect(sw!.getAttribute('aria-label')).toBe('启用智能体团队协作')
  expect(document.querySelector('.collab-zone p')?.textContent).toContain('保留草稿')
  // 切换影响常驻，额外用量信息仍可用键盘查看。
  const help = document.querySelector('.collab-help')
  expect(help?.getAttribute('tabindex')).toBe('0')
  expect(help?.querySelector('[role="tooltip"]')?.textContent).toContain('由专家团协同分析复杂任务')
  w.unmount()
  expect(document.querySelector('[role="switch"]')).toBeNull()
})

it('点击只发出 true，不改开关自身状态也不关闭菜单', async () => {
  const w = mountPicker()
  await openMenu(w)
  switchEl()!.click()
  await nextTick()
  expect(w.emitted('collaboration')).toEqual([[true]])
  expect(w.emitted('pick')).toBeUndefined()
  expect(w.emitted('think')).toBeUndefined()
  expect(w.emitted('display')).toBeUndefined()
  expect(switchEl()?.getAttribute('aria-checked')).toBe('false')
  expect(document.querySelector('[role="dialog"]')).not.toBeNull()
})

it('传入 true 后 aria-checked 为 true，再点击发出 false', async () => {
  const w = mountPicker({ collaborationEnabled: true })
  await openMenu(w)
  expect(switchEl()?.getAttribute('aria-checked')).toBe('true')
  switchEl()!.click()
  await nextTick()
  expect(w.emitted('collaboration')).toEqual([[false]])
  expect(w.emitted('pick')).toBeUndefined()
  expect(w.emitted('think')).toBeUndefined()
  expect(w.emitted('display')).toBeUndefined()
  expect(document.querySelector('[role="dialog"]')).not.toBeNull()
})

it('disabled 时不可点击且不发事件', async () => {
  const w = mountPicker({ collaborationDisabled: true })
  await openMenu(w)
  const sw = switchEl()!
  expect(sw.disabled).toBe(true)
  sw.click()
  await nextTick()
  expect(w.emitted('collaboration')).toBeUndefined()
  expect(document.querySelector('[role="dialog"]')).not.toBeNull()
})

it('读取失败提供重试，空配置与加载中分别显示', async () => {
  const w = mountPicker({ model: '', models: [], error: '模型配置读取失败' })
  await openMenu(w)
  expect(document.querySelector('[role="alert"]')?.textContent).toContain('模型配置读取失败')
  const retry = [...document.querySelectorAll<HTMLButtonElement>('.model-panel button')].find(b => b.textContent === '重试')!
  retry.click()
  expect(w.emitted('retry')).toHaveLength(1)
  await w.setProps({ error: '', loading: true })
  expect(document.querySelector('[role="status"]')?.textContent).toContain('正在获取可用模型')
  await w.setProps({ loading: false })
  expect(document.querySelector('[role="status"]')?.textContent).toContain('暂无可选模型')
})


it('单模型折叠冗余选项，变为多模型时仍能切换，显示偏好独立上报', async () => {
  const w = mountPicker({ models:['m1'] })
  await openMenu(w)
  expect(document.querySelector('.model-option')).toBeNull()
  expect(document.querySelector('.pref-head h2')?.textContent).toBe('m1')
  document.querySelectorAll<HTMLButtonElement>('.segments button')[2].click()
  expect(w.emitted('display')).toEqual([['detailed']])
  await w.setProps({ models:['m1','m2'] })
  const choices = document.querySelectorAll<HTMLButtonElement>('.model-option')
  expect(choices).toHaveLength(2)
  choices[1].click()
  expect(w.emitted('pick')).toEqual([['m2']])
  await nextTick()
  expect(w.get('.model-tag').attributes('aria-expanded')).toBe('false')
})

it('四档按钮同步父级选中状态，关闭后焦点回到模型按钮', async () => {
  const w = mountPicker({ thinkingOptions:['低','中','高','最高'].map(label=>({value:label,label})) })
  await openMenu(w)
  const options = document.querySelectorAll<HTMLButtonElement>('.effort-labels button')
  expect(options).toHaveLength(4)
  options[3].click()
  expect(w.emitted('think')).toEqual([[3]])
  await w.setProps({thinkingIndex:3})
  expect(w.get('.model-tag').attributes('aria-label')).toContain('思考强度最高')
  expect(options[3].getAttribute('aria-pressed')).toBe('true')
  document.querySelector<HTMLButtonElement>('.pref-x')!.click()
  await nextTick()
  expect(document.activeElement).toBe(w.get('.model-tag').element)
})

it('滑块刻度和填充与当前档位一致，保留模型实际支持的选项', async () => {
  const thinkingOptions = ['低','中','高','最高'].map(label => ({value:label, label}))
  const w = mountPicker({ thinkingOptions })
  await openMenu(w)
  const slider = document.querySelector<HTMLInputElement>('.effort-slider input')!
  const track = document.querySelector<HTMLElement>('.effort-slider')!
  for (let index = 0; index < thinkingOptions.length; index++) {
    await w.setProps({thinkingIndex:index})
    expect(slider.valueAsNumber).toBe(index)
    expect(slider.getAttribute('aria-valuetext')).toBe(thinkingOptions[index].label)
    expect(track.querySelectorAll('i.passed')).toHaveLength(index + 1)
    expect(Number(track.style.getPropertyValue('--ratio'))).toBeCloseTo(index / 3)
  }
  await w.setProps({thinkingOptions:thinkingOptions.slice(0,1), thinkingIndex:0})
  expect(slider.disabled).toBe(true)
  await w.setProps({thinkingOptions:[]})
  expect(document.querySelector('.effort-slider')).toBeNull()
  expect(document.querySelector('.effort-area')?.textContent).toContain('当前模型使用默认强度')
})
