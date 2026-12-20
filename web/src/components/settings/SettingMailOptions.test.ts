import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { reactive } from 'vue'
import SettingMailCard from './SettingMailCard.vue'
import SettingMyMailCard from './SettingMyMailCard.vue'
import { useSettingsMail } from '@/composables/useSettingsMail'

const store = () => reactive({
  mail: { enabled: true, smtpHost: 'smtp.example.test', smtpPort: '465', smtpSsl: 'SSL',
    fromAddress: 'sender@example.test', secret: '', secretSet: true, codeSubject: '验证码', codeBody: '{code}' },
  mailLoaded: true, mailLoading: false, mailSaving: false, mailTesting: false, mailError: '',
  myMail: { enabled: true, address: '', defaultAddress: 'member@example.test', globalEnabled: true, events: ['alert', 'inspection', 'security'] },
  myMailSaving: false, myMailTesting: false,
  saveMyMailSettings: vi.fn(), sendMyTestMail: vi.fn(), saveMail: vi.fn(), sendTestMail: vi.fn(),
}) as unknown as ReturnType<typeof useSettingsMail>

describe('mail settings by edition and delivery event', () => {
  it('keeps SMTP settings in personal edition and shows templates only when enabled for team edition', () => {
    const mail = store()
    const personal = mount(SettingMailCard, { props: { mailStore: mail } })
    expect(personal.text()).toContain('SMTP 发信设置')
    expect(personal.find('#mail-code-body').exists()).toBe(false)
    const team = mount(SettingMailCard, { props: { mailStore: mail, showTemplate: true } })
    expect(team.find('#mail-code-body').exists()).toBe(true)
    personal.unmount(); team.unmount()
  })

  it('lets users select actual reminder events and saves the selection', async () => {
    const mail = store()
    const wrapper = mount(SettingMyMailCard, { props: { mailStore: mail, canReceiveSecurity: true } })
    expect(wrapper.text()).toContain('巡检异常与恢复')
    await wrapper.get('input[value="alert"]').setValue(false)
    expect(mail.myMail.events).toEqual(['inspection', 'security'])
    await wrapper.findAll('button').find(button => button.text() === '保存')!.trigger('click')
    expect(mail.saveMyMailSettings).toHaveBeenCalledOnce()
    expect(wrapper.find('input[value="security"]').exists()).toBe(true)
    wrapper.unmount()
  })
})
