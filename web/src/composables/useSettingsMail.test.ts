import { beforeEach, describe, expect, it, vi } from 'vitest'
const api = vi.hoisted(() => ({ get: vi.fn(), save: vi.fn(), my: vi.fn(), test: vi.fn(), warning: vi.fn() }))
vi.mock('@/api/mail', () => ({ getMailAdminConfig: api.get, saveMailAdminConfig: api.save, getMyMail: api.my, testMail: api.test, saveMyMail: vi.fn(), testMyMail: vi.fn() }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { warning: api.warning, error: vi.fn(), success: vi.fn() } }))
import { useSettingsMail } from './useSettingsMail'
// 服务端可能仍回传旧配置；前端不再使用备用收件人。
const config = { enabled: true, smtpHost: 'smtp.example.com', smtpPort: 465, smtpSsl: 'SSL', fromAddress: 'ops@example.com', secretSet: true, defaultRecipient: 'legacy@example.com' }
beforeEach(() => {
  vi.clearAllMocks()
  api.get.mockResolvedValue({ code: 0, data: { ...config } })
  api.save.mockResolvedValue({ code: 0, data: { ...config } })
  api.my.mockResolvedValue({ code: 0, data: { enabled: true, address: '', defaultAddress: 'alice@example.com', globalEnabled: true } })
  api.test.mockResolvedValue({ code: 0 })
})
describe('SMTP 配置的加载和测试发送', () => {
  it('读取失败保留错误并禁止保存和测试；重试成功后恢复', async () => {
    api.get.mockRejectedValueOnce(new Error('配置读取失败'))
    const mail = useSettingsMail(vi.fn())
    await mail.loadMail()
    expect(mail.mailError).toContain('配置读取失败')
    await mail.saveMail()
    await mail.sendTestMail()
    expect(api.save).not.toHaveBeenCalled()
    expect(api.test).not.toHaveBeenCalled()
    await mail.loadMail()
    expect(mail.mailLoaded).toBe(true)
    expect(mail.mailError).toBe('')
  })
  it('配置未保存时不测试旧设置，保存后同步提醒状态并允许测试', async () => {
    const mail = useSettingsMail(vi.fn())
    await mail.loadMail()
    mail.mail.smtpHost = 'smtp.changed.com'
    mail.myMail.address = 'draft@example.com'
    await mail.sendTestMail()
    expect(api.test).not.toHaveBeenCalled()
    expect(api.warning).toHaveBeenCalledWith('请先保存 SMTP 配置，再发送测试邮件')
    await mail.saveMail()
    expect(api.save).toHaveBeenCalledWith(expect.objectContaining({ smtpHost: 'smtp.changed.com' }))
    expect(api.save.mock.calls[0]![0]).not.toHaveProperty('defaultRecipient')
    expect(mail.myMail.globalEnabled).toBe(true)
    expect(mail.myMail.address).toBe('draft@example.com')
    await mail.sendTestMail()
    expect(api.test).toHaveBeenCalledWith('ops@example.com')
  })
})
