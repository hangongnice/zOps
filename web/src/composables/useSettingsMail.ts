import { reactive, ref } from 'vue'
import type { SettingsDraftKey } from './settingsDraftKeys'
import { ElMessage } from '@/plugins/element-plus'
import { toErrorText } from '@/api/http'
import {
  getMailAdminConfig,
  getMyMail,
  saveMailAdminConfig,
  saveMyMail,
  testMail,
  testMyMail,
  type MailEvent,
} from '@/api/mail'

/** 邮件设置：平台 SMTP 与个人提醒，分别维护草稿快照。 */
export function useSettingsMail(notifySaved: (key: SettingsDraftKey) => void, teamMode: () => boolean = () => false) {
  const mail = reactive({
    enabled: false,
    smtpHost: '',
    smtpPort: '465',
    smtpSsl: 'SSL',
    fromAddress: '',
    secret: '',
    secretSet: false,
    codeSubject: '',
    codeBody: '',
  })
  const mailSaving = ref(false)
  const mailTesting = ref(false)
  const mailLoading = ref(false)
  const mailLoaded = ref(false)
  const mailError = ref('')
  const adminSnapshot = () => ({ ...mail })
  let savedAdminSnapshot = ''

  const myMail = reactive({ enabled: false, address: '', defaultAddress: '', globalEnabled: false,
    events: ['alert', 'inspection', 'security'] as MailEvent[] })
  const myMailSaving = ref(false)
  const myMailTesting = ref(false)

  async function loadMail() {
    mailLoading.value = true
    mailLoaded.value = false
    mailError.value = ''
    try {
      const r = await getMailAdminConfig()
      if (r.code === 0 && r.data) {
        mail.enabled = r.data.enabled
        mail.smtpHost = r.data.smtpHost
        mail.smtpPort = String(r.data.smtpPort || 465)
        mail.smtpSsl = r.data.smtpSsl || 'SSL'
        mail.fromAddress = r.data.fromAddress
        mail.secret = ''
        mail.secretSet = r.data.secretSet
        mail.codeSubject = r.data.codeSubject || ''
        mail.codeBody = r.data.codeBody || ''
        mailLoaded.value = true
        savedAdminSnapshot = JSON.stringify(adminSnapshot())
        notifySaved('mail')
      } else {
        mailError.value = r.message || '读取 SMTP 配置失败'
      }
    } catch (e) {
      mailError.value = toErrorText(e, '读取 SMTP 配置失败')
    } finally {
      mailLoading.value = false
    }
  }

  async function saveMail() {
    if (!mailLoaded.value || mailSaving.value || mailTesting.value) return
    mailSaving.value = true
    try {
      const r = await saveMailAdminConfig({
        enabled: mail.enabled,
        smtpHost: mail.smtpHost,
        smtpPort: mail.smtpPort,
        smtpSsl: mail.smtpSsl,
        fromAddress: mail.fromAddress,
        secret: mail.secret || '',
        ...(teamMode() ? { codeSubject: mail.codeSubject, codeBody: mail.codeBody } : {}),
      })
      if (r.code !== 0) {
        ElMessage.error(r.message)
        return
      }
      mail.secret = ''
      mail.secretSet = r.data.secretSet
      mail.enabled = r.data.enabled
      savedAdminSnapshot = JSON.stringify(adminSnapshot())
      notifySaved('mail')
      // 只同步平台状态，避免覆盖下方尚未保存的个人收件草稿。
      myMail.globalEnabled = r.data.enabled && !!r.data.smtpHost.trim()
        && !!r.data.fromAddress.trim() && r.data.secretSet
      ElMessage.success('邮件配置已保存')
    } catch (e) {
      ElMessage.error(toErrorText(e, '保存失败'))
    } finally {
      mailSaving.value = false
    }
  }

  async function sendTestMail() {
    if (!mailLoaded.value || mailSaving.value || mailTesting.value) return
    if (mail.secret || JSON.stringify(adminSnapshot()) !== savedAdminSnapshot) {
      ElMessage.warning('请先保存 SMTP 配置，再发送测试邮件')
      return
    }
    const to = mail.fromAddress.trim()
    if (!to) {
      ElMessage.warning('请先填写发件邮箱')
      return
    }
    mailTesting.value = true
    try {
      const r = await testMail(to)
      if (r.code !== 0) {
        ElMessage.error(r.message)
        return
      }
      ElMessage.success('测试邮件已发出，请查收')
    } catch (e) {
      ElMessage.error(toErrorText(e, '发送失败'))
    } finally {
      mailTesting.value = false
    }
  }

  async function loadMyMail() {
    try {
      const r = await getMyMail()
      if (r.code === 0 && r.data) {
        myMail.enabled = r.data.enabled
        myMail.address = r.data.address
        myMail.defaultAddress = r.data.defaultAddress || ''
        myMail.globalEnabled = r.data.globalEnabled
        myMail.events = r.data.events || ['alert', 'inspection', 'security']
        notifySaved('myMail')
      }
    } catch {
      // 读取失败不影响其它设置
    }
  }

  async function saveMyMailSettings() {
    myMailSaving.value = true
    try {
      const r = await saveMyMail({ enabled: myMail.enabled, address: myMail.address, events: myMail.events })
      if (r.code !== 0) {
        ElMessage.error(r.message)
        return
      }
      myMail.enabled = r.data.enabled
      myMail.address = r.data.address
      myMail.defaultAddress = r.data.defaultAddress || ''
      myMail.globalEnabled = r.data.globalEnabled
      myMail.events = r.data.events || ['alert', 'inspection', 'security']
      notifySaved('myMail')
      ElMessage.success('邮件提醒已保存')
    } catch (e) {
      ElMessage.error(toErrorText(e, '保存失败'))
    } finally {
      myMailSaving.value = false
    }
  }

  async function sendMyTestMail() {
    // 留空就用注册邮箱，和真实告警走同一个地址
    const addr = myMail.address.trim() || myMail.defaultAddress
    if (!addr) {
      ElMessage.warning('请先填写通知邮箱，或先在账号里绑定邮箱')
      return
    }
    myMailTesting.value = true
    try {
      const r = await testMyMail(addr)
      if (r.code !== 0) {
        ElMessage.error(r.message)
        return
      }
      ElMessage.success('测试邮件已发出，请查收')
    } catch (e) {
      ElMessage.error(toErrorText(e, '发送失败'))
    } finally {
      myMailTesting.value = false
    }
  }

  return reactive({
    mail,
    mailSaving,
    mailTesting,
    mailLoading,
    mailLoaded,
    mailError,
    myMail,
    myMailSaving,
    myMailTesting,
    loadMail,
    saveMail,
    sendTestMail,
    loadMyMail,
    saveMyMailSettings,
    sendMyTestMail,
    adminSnapshot,
    mySnapshot: () => ({ enabled: myMail.enabled, address: myMail.address, events: [...myMail.events] }),
  })
}
