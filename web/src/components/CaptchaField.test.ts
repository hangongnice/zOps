import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import CaptchaField from './CaptchaField.vue'

const fetchCaptcha = vi.fn()
const verifyCaptcha = vi.fn()

vi.mock('@/api/auth', () => ({
  fetchCaptcha: () => fetchCaptcha(),
  verifyCaptcha: (id: string, answer: string) => verifyCaptcha(id, answer),
}))

describe('CaptchaField', () => {
  beforeEach(() => {
    fetchCaptcha.mockReset()
    verifyCaptcha.mockReset()
  })

  it('显示服务端给的算式题', async () => {
    fetchCaptcha.mockResolvedValue({ code: 0, data: { id: 'c1', image: 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jXioAAAAASUVORK5CYII=' } })
    const wrapper = mount(CaptchaField)
    await wrapper.vm.$nextTick()
    await new Promise(r => setTimeout(r, 0))
    expect(wrapper.get('img').attributes('src')).toMatch(/^data:image\/png;base64,/)
    expect(wrapper.text()).not.toContain('17 + 5 = ?')
  })

  it('加载失败可用原生按钮重试', async () => {
    fetchCaptcha.mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce({ code: 0, data: { id: 'c2', image: 'data:image/png;base64,AA==' } })
    const wrapper = mount(CaptchaField)
    await new Promise(r => setTimeout(r, 0))
    expect(wrapper.get('[role="alert"]').text()).toBe('验证码加载失败')
    const retry = wrapper.findAll('button').find(button => button.text() === '重试')!
    expect(retry.attributes('type')).toBe('button')
    await retry.trigger('click'); await new Promise(r => setTimeout(r, 0))
    expect(fetchCaptcha).toHaveBeenCalledTimes(2)
    expect(wrapper.find('img').exists()).toBe(true)
    wrapper.unmount()
  })

  it('答对后向父组件发出 token', async () => {
    fetchCaptcha.mockResolvedValue({ code: 0, data: { id: 'c1', image: 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jXioAAAAASUVORK5CYII=' } })
    verifyCaptcha.mockResolvedValue({ code: 0, data: { token: 'tk', ttlSeconds: 120 } })
    const wrapper = mount(CaptchaField)
    await new Promise(r => setTimeout(r, 0))
    await wrapper.find('input').setValue('22')
    await wrapper.find('.cf-submit').trigger('click')
    await new Promise(r => setTimeout(r, 0))
    expect(verifyCaptcha).toHaveBeenCalledWith('c1', '22')
    expect(wrapper.emitted('passed')?.[0]).toEqual(['tk'])
  })

  it('答错时刷新题目并提示', async () => {
    fetchCaptcha.mockResolvedValue({ code: 0, data: { id: 'c1', image: 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jXioAAAAASUVORK5CYII=' } })
    verifyCaptcha.mockResolvedValue({ code: 400, message: '答案不正确，请刷新后重试' })
    const wrapper = mount(CaptchaField)
    await new Promise(r => setTimeout(r, 0))
    await wrapper.find('input').setValue('1')
    await wrapper.find('.cf-submit').trigger('click')
    await new Promise(r => setTimeout(r, 0))
    expect(wrapper.emitted('passed')).toBeUndefined()
    expect(fetchCaptcha).toHaveBeenCalledTimes(2)
  })
})
