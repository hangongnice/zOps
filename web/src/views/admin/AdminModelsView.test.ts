import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'

const getAdminModels = vi.fn()
const getFreeLlmConfig = vi.fn()
const getLlmConfig = vi.fn()
const testFreeLlmConfig = vi.fn()

vi.mock('@/api/admin', () => ({
  getAdminModels: () => getAdminModels(),
}))

vi.mock('@/api/llm', () => ({
  getFreeLlmConfig: () => getFreeLlmConfig(),
  getLlmConfig: () => getLlmConfig(),
  updateFreeLlmConfig: vi.fn(),
  clearFreeLlmKey: vi.fn(),
  testFreeLlmConfig: (body: unknown) => testFreeLlmConfig(body),
}))

vi.mock('vue-router', () => ({ onBeforeRouteLeave:vi.fn(), useRouter: () => ({ push: vi.fn() }) }))

import AdminModelsView from '@/views/admin/AdminModelsView.vue'

const DATA = {
  free: {
    enabled: true,
    configured: true,
    provider: 'deepseek',
    model: 'deepseek-chat',
    customBaseUrl: '',
    maskedKey: 'sk-****abcd',
    dailyRequests: 500,
    dailyTokens: 1000000,
    ratePerMinute: 20,
    contextWindow: 64000,
    effort: 'high',
  },
  today: { requests: 7, tokens: 900, maxUserRequests: 4, maxUserTokens: 500, maxUserUsagePct: 0.8 },
  users: [
    {
      username: 'alice',
      nickname: 'Alice',
      hasOwnKey: true,
      provider: 'deepseek',
      model: 'deepseek-chat',
      webSearch: true,
      complete: true,
    },
    {
      username: 'bob',
      nickname: 'Bob',
      hasOwnKey: false,
      provider: '',
      model: '',
      webSearch: false,
      complete: false,
    },
  ],
}

function mountPage() {
  return mount(AdminModelsView, {
    global: { directives: { loading: {} } },
  })
}

describe('模型管理', () => {
  beforeEach(() => {
    getAdminModels.mockReset()
    getFreeLlmConfig.mockReset()
    getLlmConfig.mockReset()
    testFreeLlmConfig.mockReset()

    getFreeLlmConfig.mockResolvedValue({
      code: 0,
      data: {
        config: {
          enabled: true,
          provider: 'deepseek',
          model: 'deepseek-chat',
          customBaseUrl: '',
          maskedKey: 'sk-****abcd',
          dailyRequests: 500,
          dailyTokens: 1000000,
          ratePerMinute: 20,
        },
        today: { requests: 7, tokens: 900, users: 2 },
        users: [],
      },
    })
    getLlmConfig.mockResolvedValue({
      code: 0,
      data: { providers: [{ id: 'deepseek', displayName: 'DeepSeek' }] },
    })
  })

  it('渲染免费模型配置、今日用量和用户配置', async () => {
    getAdminModels.mockResolvedValue({ code: 0, data: DATA })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('平台免费模型')
    expect(wrapper.text()).toContain('今日用量')
    expect(wrapper.text()).toContain('用户模型配置')
    expect(wrapper.text()).toContain('Alice')
    expect(wrapper.text()).toContain('Bob')
    expect(wrapper.text()).toContain('用平台免费模型')

    const modelInput = wrapper.find('input[placeholder="例如 deepseek-chat"]')
    expect((modelInput.element as HTMLInputElement).value).toBe('deepseek-chat')

    const keyInput = wrapper.find('input[type="password"]')
    expect((keyInput.element as HTMLInputElement).placeholder).toContain('sk-****abcd')

    wrapper.unmount()
  })

  it('切换厂商时回填该厂商已保存的模型与 Key 掩码', async () => {
    getAdminModels.mockResolvedValue({ code: 0, data: DATA })
    getFreeLlmConfig.mockResolvedValue({
      code: 0,
      data: {
        config: {
          enabled: true,
          provider: 'deepseek',
          model: 'deepseek-chat',
          customBaseUrl: '',
          maskedKey: 'sk-****abcd',
          dailyRequests: 500,
          dailyTokens: 1000000,
          ratePerMinute: 20,
        },
        providers: {
          deepseek: { model: 'deepseek-chat', customBaseUrl: '', maskedKey: 'sk-****abcd', configured: true },
          minimax: { model: 'MiniMax-Text-01', customBaseUrl: '', maskedKey: 'oc_****8sBT', configured: true },
          volcengine: { model: '', customBaseUrl: '', maskedKey: '', configured: false },
        },
        today: { requests: 7, tokens: 900, users: 2 },
        users: [],
      },
    })
    getLlmConfig.mockResolvedValue({
      code: 0,
      data: {
        providers: [
          { id: 'deepseek', displayName: 'DeepSeek' },
          { id: 'minimax', displayName: 'MiniMax' },
          { id: 'volcengine', displayName: '火山方舟' },
        ],
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    const keyInput = () => wrapper.find('input[type="password"]').element as HTMLInputElement
    const modelInput = () =>
      wrapper.find('input[placeholder="例如 deepseek-chat"]').element as HTMLInputElement
    expect(keyInput().placeholder).toContain('sk-****abcd')

    await wrapper.get('#model-provider').trigger('click')
    await flushPromises()
    document.querySelector<HTMLElement>('[data-provider="minimax"]')!.click()
    await flushPromises()
    expect(modelInput().value).toBe('MiniMax-Text-01')
    expect(keyInput().placeholder).toContain('oc_****8sBT')
    expect(keyInput().value).toBe('')

    await wrapper.get('#model-provider').trigger('click')
    await flushPromises()
    document.querySelector<HTMLElement>('[data-provider="volcengine"]')!.click()
    await flushPromises()
    expect(modelInput().value).toBe('')
    expect(keyInput().placeholder).toBe('未配置 Key')
    expect(wrapper.text()).not.toContain('清除 Key')

    wrapper.unmount()
  })

  it('测试连接带上表单里的厂商、模型与待填 Key，并把结果写在卡片里', async () => {
    getAdminModels.mockResolvedValue({ code: 0, data: DATA })
    testFreeLlmConfig.mockResolvedValue({
      code: 0,
      data: {
        ok: true,
        stage: 'chat',
        models: ['deepseek-chat'],
        count: 1,
        provider: 'deepseek',
        currentModel: 'deepseek-chat',
        currentModelAvailable: true,
        chatProbe: true,
        chatReply: 'pong',
        durationMs: 123,
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    const findTestBtn = () =>
      wrapper.findAll('.free-actions .sk-btn').find((b) => b.text() === '测试连接')!
    expect(findTestBtn()).toBeTruthy()

    await findTestBtn().trigger('click')
    await flushPromises()

    expect(testFreeLlmConfig).toHaveBeenCalledWith({
      provider: 'deepseek',
      model: 'deepseek-chat',
      apiKey: '',
      customBaseUrl: '',
    })
    const hint = wrapper.find('.free-test-hint')
    expect(hint.text()).toContain('连接正常')
    expect(hint.text()).toContain('pong')
    expect(hint.classes()).not.toContain('bad')

    testFreeLlmConfig.mockResolvedValue({
      code: 0,
      data: { ok: false, stage: 'chat', error: '模型不存在', hint: '换一个模型再试' },
    })
    await findTestBtn().trigger('click')
    await flushPromises()

    expect(wrapper.find('.free-test-hint').text()).toContain('模型不存在')
    expect(wrapper.find('.free-test-hint').classes()).toContain('bad')

    wrapper.unmount()
  })

  it('非管理员访问时显示 403 提示', async () => {
    getAdminModels.mockResolvedValue({ code: 403, message: '只有管理员可以查看模型管理' })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('只有管理员可以查看模型管理')

    wrapper.unmount()
  })

  it('额度按「最高个人用量 / 个人上限」展示，不拿平台合计除单人限额', async () => {
    // 两个用户各 60 次、个人上限 100：合计 120 次，但没有任何一个人达到上限
    getAdminModels.mockResolvedValue({
      code: 0,
      data: {
        ...DATA,
        free: { ...DATA.free, dailyRequests: 100, dailyTokens: 10_000 },
        today: {
          requests: 120,
          tokens: 1200,
          maxUserRequests: 60,
          maxUserTokens: 600,
          maxUserUsagePct: 60,
        },
      },
    })

    const wrapper = mountPage()
    await flushPromises()

    const text = wrapper.text()
    // 平台合计仍单独展示
    expect(text).toContain('平台合计')
    expect(text).toContain('120')
    // 额度进度是 60 / 100，不是 120 / 100
    expect(text).toContain('60 / 100')
    expect(text).not.toContain('120 / 100')
    // 进度条宽度按 60% 而不是 100%（合计除限额会顶满）
    const widths = wrapper.findAll('.quota-fill').map((el) => el.attributes('style') || '')
    expect(widths.some((w) => w.includes('width: 60%'))).toBe(true)
    expect(widths.every((w) => !w.includes('width: 100%'))).toBe(true)
    wrapper.unmount()
  })

  it('平台模型配置读取失败时显示原因并可重试，成功前不给保存', async () => {
    getAdminModels.mockResolvedValue({ code: 0, data: DATA })
    getFreeLlmConfig.mockResolvedValue({ code: 500, message: '配置服务不可用' })

    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('配置服务不可用')
    const save = wrapper.findAll('button').find((b) => b.text().includes('保存配置'))!
    expect((save.element as HTMLButtonElement).disabled).toBe(true)

    getFreeLlmConfig.mockResolvedValue({
      code: 0,
      data: {
        config: {
          enabled: true,
          provider: 'deepseek',
          model: 'deepseek-chat',
          customBaseUrl: '',
          maskedKey: 'sk-****abcd',
          dailyRequests: 500,
          dailyTokens: 1000000,
          ratePerMinute: 20,
        },
        providers: {},
        today: { requests: 7, tokens: 900, users: 2 },
      },
    })
    await wrapper.findAll('button').find((b) => b.text() === '重试')!.trigger('click')
    await flushPromises()

    expect(wrapper.text()).not.toContain('配置服务不可用')
    const saveAfter = wrapper.findAll('button').find((b) => b.text().includes('保存配置'))!
    expect((saveAfter.element as HTMLButtonElement).disabled).toBe(false)
    wrapper.unmount()
  })
})
