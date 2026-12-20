import { describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { reactive } from 'vue'
import SettingSubagentsCard from './SettingSubagentsCard.vue'

function makeSubs() {
  const sub = reactive({
    enabled: true,
    max: 4,
    depth: 0,
    rounds: 4,
    model: '',
    autoModel: false,
    models: [] as string[],
  })
  return {
    sub,
    subReady:true, subDirty:false, subSaving:false, subError:'', saveError:'',
    loadSubagents: vi.fn(),
    saveSubagents: vi.fn(),
    snapshot: () => ({ ...sub }),
  }
}

describe('SettingSubagentsCard', () => {
  it('轮次与固定模型控件会写回 sub', async () => {
    const subs = makeSubs()
    const wrapper = mount(SettingSubagentsCard, {
      props: { subs: subs as never, models: ['m-a', 'm-b'], highlight: false },
    })

    await wrapper.find('#sub-rounds').setValue('8')
    expect(subs.sub.rounds).toBe(8)

    await wrapper.find('#sub-model').setValue('m-b')
    expect(subs.sub.model).toBe('m-b')
    expect(wrapper.find('[aria-label="刷新模型列表"]').exists()).toBe(false)
    await wrapper.get('[aria-label="恢复默认每位子专家轮次"]').trigger('click')
    expect(subs.sub.rounds).toBe(4)
  })

  it('授权列表里失效的模型仍可见、可取消', async () => {
    const subs = makeSubs()
    subs.sub.autoModel = true
    subs.sub.models = ['gone-model', 'm-a']
    const wrapper = mount(SettingSubagentsCard, {
      props: { subs: subs as never, models: ['m-a'], highlight: false },
    })

    expect(wrapper.text()).toContain('gone-model')
    expect(wrapper.text()).toContain('已不在可用列表')
    const boxes = wrapper.findAll('.model-pool input[type="checkbox"]')
    await boxes[1].setValue(false)
    expect(subs.sub.models).toEqual(['m-a'])
  })

  it('三个数字输入框和模型下拉都有可访问名称', () => {
    const wrapper = mount(SettingSubagentsCard, {
      props: { subs: makeSubs() as never, models: [], highlight: false },
    })
    for (const id of ['sub-depth', 'sub-max', 'sub-rounds', 'sub-model']) {
      expect(wrapper.find(`label[for="${id}"]`).exists()).toBe(true)
      expect(wrapper.find(`#${id}`).exists()).toBe(true)
    }
  })

  it('关闭后收起所有不可用的限制和模型控件', async () => {
    const subs = makeSubs()
    subs.sub.enabled = false
    const wrapper = mount(SettingSubagentsCard, {
      props: { subs: subs as never, models: ['m-a'], highlight: false },
    })

    for (const id of ['sub-depth', 'sub-max', 'sub-rounds', 'sub-model']) {
      expect(wrapper.find(`#${id}`).exists()).toBe(false)
    }
    // 禁用状态下即便被脚本改值，也不应该由用户交互产生
    expect(subs.sub.rounds).toBe(4)
    wrapper.unmount()
  })

  it('重新启用后控件恢复可编辑', async () => {
    const subs = makeSubs()
    subs.sub.enabled = false
    const wrapper = mount(SettingSubagentsCard, {
      props: { subs: subs as never, models: ['m-a'], highlight: false },
    })

    await wrapper.get('[aria-label="启用子专家"]').setValue(true)
    expect(subs.sub.enabled).toBe(true)
    await wrapper.find('#sub-rounds').setValue('8')
    expect(subs.sub.rounds).toBe(8)
    wrapper.unmount()
  })

  it('仅启用时可手动刷新，等待期间阻止重复请求，保留列表外的固定模型', async () => {
    const subs = makeSubs()
    subs.sub.enabled = false
    subs.sub.model = 'previous-model'
    let finish!: () => void
    const refreshModels = vi.fn(() => new Promise<void>(resolve => { finish = resolve }))
    const wrapper = mount(SettingSubagentsCard, {
      props: { subs: subs as never, models: ['main-only'], highlight: false, refreshModels },
    })
    const selector = 'button[aria-label="刷新模型列表"]'
    expect(wrapper.find(selector).exists()).toBe(false)
    await wrapper.get('[aria-label="启用子专家"]').setValue(true)
    expect(refreshModels).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('目录待核对')
    expect(wrapper.text()).not.toContain('已不在可用列表')
    const button = wrapper.get(selector)
    await button.trigger('click')
    expect(button.attributes('aria-busy')).toBe('true')
    expect(button.attributes('disabled')).toBeDefined()
    await button.trigger('click')
    expect(refreshModels).toHaveBeenCalledExactlyOnceWith()
    await wrapper.setProps({ models: ['new-model'] })
    finish()
    await flushPromises()
    expect(button.attributes('disabled')).toBeUndefined()
    expect(wrapper.text()).toContain('模型列表已刷新')
    expect(wrapper.text()).toContain('已不在可用列表')
    expect(wrapper.get('#sub-model').text()).toContain('previous-model（当前）')
    expect(wrapper.get('#sub-model').text()).toContain('new-model')
    expect(subs.sub.model).toBe('previous-model')
    expect(subs.saveSubagents).not.toHaveBeenCalled()
    await wrapper.setProps({ models: ['other-provider-model'] })
    expect(wrapper.text()).toContain('目录待核对')
    expect(wrapper.text()).not.toContain('模型列表已刷新')
    wrapper.unmount()
  })

  it('刷新失败保留旧授权和具体错误，重试空目录时仍可取消旧模型', async () => {
    const subs = makeSubs()
    subs.sub.autoModel = true
    subs.sub.models = ['persisted-model']
    const refreshModels = vi.fn().mockRejectedValueOnce(new Error('当前连接不可用')).mockResolvedValueOnce(undefined)
    const wrapper = mount(SettingSubagentsCard, {
      props: { subs: subs as never, models: ['persisted-model'], highlight: false, refreshModels },
    })
    const button = wrapper.get('[aria-label="刷新模型列表"]')
    await button.trigger('click')
    await flushPromises()
    expect(wrapper.get('[role=alert]').text()).toContain('当前连接不可用')
    expect(wrapper.get<HTMLInputElement>('.model-pool input').element.checked).toBe(true)
    expect(subs.sub.models).toEqual(['persisted-model'])
    await wrapper.setProps({ models: [] })
    await button.trigger('click')
    await flushPromises()
    expect(wrapper.find('[role=alert]').exists()).toBe(false)
    expect(wrapper.text()).toContain('未返回可选模型')
    expect(wrapper.text()).toContain('目录待核对')
    await wrapper.get('.model-pool input').setValue(false)
    expect(subs.sub.models).toEqual([])
    expect(refreshModels).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('按任务选模型最多授权 20 个，取消一个后可以补选且保留固定模型', async () => {
    const subs = makeSubs()
    const models = Array.from({ length: 21 }, (_, i) => 'model-' + i)
    subs.sub.models = models.slice(0, 20)
    subs.sub.model = models[1]
    const wrapper = mount(SettingSubagentsCard, {
      props: { subs: subs as never, models, highlight: false },
    })
    await wrapper.findAll('input[type=radio]')[1].setValue(true)
    const boxes = wrapper.findAll('.model-pool input')
    expect(boxes[20].attributes('disabled')).toBeDefined()
    await boxes[0].setValue(false)
    expect(boxes[20].attributes('disabled')).toBeUndefined()
    await boxes[20].setValue(true)
    expect(subs.sub.models).toEqual(models.slice(1))
    await wrapper.findAll('input[type=radio]')[0].setValue(true)
    expect(wrapper.get<HTMLSelectElement>('#sub-model').element.value).toBe(models[1])
    wrapper.unmount()
  })
})
