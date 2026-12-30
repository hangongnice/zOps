import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'
import { mkdirSync } from 'node:fs'
import { preview } from 'vite'

const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
  args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'],
  headless: true
})
const shots = 'outputs/preview-session'
mkdirSync(shots, { recursive: true })
const page = await browser.newPage({
  viewport: { width: 360, height: 740 },
  isMobile: true,
  hasTouch: true,
  reducedMotion: 'reduce'
})
page.setDefaultTimeout(4800)
const errors = []
page.on('pageerror', (e) => errors.push(e.message))
const calls = []
let modeArrived
const modeResponse = new Promise(resolve => { modeArrived = resolve })
let vault,
  failure = '',
  edition = 'personal',
  voice = 'off',
  system = false,
  typing = 0,
  voiced = 0
const mode = () => (edition === 'enterprise' ? '/team-edition' : '')
const token = 'fixture-bearer'
const user = { id: '9007199254740993', username: 'tester', nickname: '试用' }
const ok = (data) => ({ status: 200, text: JSON.stringify({ code: 0, data }) })
const write = async (plugin, action, o) => {
  if (plugin === 'LoginSession') {
    if (action === 'clear') {
      vault = null
      return
    }
    if (action === 'read') {
      if (!vault || vault.base !== o.base || vault.mode !== o.mode) throw Error('绑定不匹配')
      return vault
    }
    assert.equal(action, 'save')
    assert(!('password' in o))
    if (failure === 'keystore') throw Error('存储不可用')
    vault = o
  }
  if (plugin === 'App') return { version: '2.7.2' }
  if (plugin === 'AppUpdates') {
    assert(!('token' in o))
    return { available: false }
  }
  if (plugin === 'Keyboard' && action === 'show') typing++
  if (plugin === 'AssistantBridge') {
    if (action === 'hasDictation') return { available: system }
    if (action === 'dictate') return { text: '检查网络' }
  }
  if (plugin !== 'ZopsHttp') return {}
  const u = new URL(o.url)
  const path = u.pathname.split('/api')[1]
  calls.push(path)
  assert.equal(u.origin, 'https://ops.example.org')
  assert.equal(u.pathname, mode() + '/api' + path)
  if (path === '/auth/token') {
    assert.equal(o.token, '')
    assert.deepEqual(JSON.parse(o.body), { username: 'tester', password: 'test-secret' })
    return ok({ token })
  }
  assert.equal(o.token, token)
  if (path === '/users/me/avatar') return ok({ username: user.username, image: null })
  if (path === '/users/me') {
    if (failure === '401') return { status: 401, text: '{' }
    if (failure === 'parallel') await modeResponse
    if (failure === 'offline' || failure === 'offline-mode') return { status: 503, text: '' }
    if (failure === 'late') await new Promise((r) => setTimeout(r, 600))
    return ok({
      ...user,
      id: failure === 'id' ? '22' : user.id,
      mustChangePassword: failure === 'password' || failure === 'wrong-space',
      teamSelectionRequired: failure === 'join'
    })
  }
  if (path === '/system/mode') {
    if (failure === 'parallel') modeArrived()
    return ok({ mode: ['mode','wrong-space','offline-mode'].includes(failure) ? 'enterprise' : edition })
  }
  if (path === '/users/me/password') return ok(null)
  if (path === '/auth/logout') {
    assert.equal(vault, null)
    if (failure === 'logout') {
      await new Promise((r) => setTimeout(r, 1400))
      throw Error('连接失败')
    }
    return ok(null)
  }
  if (path === '/agent/sessions/today-count') return ok(4)
  if (path === '/alerts/overview') return ok([])
  if (path === '/monitor/live') return ok({ samples: [], end: new Date().toISOString() })
  if (path === '/monitor/summary') return ok({ total: 0, online: 0, hosts: [] })
  if (path === '/alerts/stats') return ok({ ack: 0, open: 0 })
  if (path === '/notifications/unread-count') return ok({ count: 0 })
  if (path === '/notifications/ticket') return ok({})
  if (path === '/llm/my')
    return ok({ model: 'QA', hasKey: true, speechEnabled: voice === 'on', speechKeyConfigured: true })
  if (path === '/llm/my/speech/transcribe') {
    assert.equal(o.method, 'POST')
    assert.equal(o.binary, true)
    assert.match(o.boundary, /^[a-f0-9-]{36}$/)
    const data = Buffer.from(o.body, 'base64')
    const start = data.indexOf('RIFF')
    assert(start > 0)
    assert(data.subarray(0, start).toString().includes('name="file"; filename="speech.wav"'))
    assert.equal(data.subarray(start + 8, start + 12).toString(), 'WAVE')
    assert.equal(data.readUInt16LE(start + 22), 1)
    assert.equal(data.readUInt32LE(start + 24), 16000)
    assert(data.readUInt32LE(start + 40) > 100)
    assert.equal(
      data.subarray(start + 44 + data.readUInt32LE(start + 40)).toString(),
      '\r\n--' + o.boundary + '--\r\n'
    )
    voiced++
    if (failure === 'asr')
      return { status: 502, text: JSON.stringify({ code: 502, message: '语音服务暂时不可用' }) }
    if (failure === 'slow-asr') await new Promise((r) => setTimeout(r, 1200))
    return ok({ text: '看磁盘' })
  }
  if (path === '/agent/sessions' && o.method === 'POST') throw Error('语音不可自动发送')
  return ok([])
}
await page.exposeFunction('qaNative', async (...args) => {
  try {
    return await write(...args)
  } catch (e) {
    if (e.code === 'ERR_ASSERTION' || e.message.includes('语音不可自动发送')) errors.push(e.message)
    throw e
  }
})
await page.addInitScript(() => {
  window.androidBridge = {}
  const apis = {
    ZopsHttp: ['request'],
    LoginSession: ['save', 'read', 'clear'],
    App: ['getInfo', 'addListener'],
    StatusBar: ['setStyle', 'setOverlaysWebView', 'setBackgroundColor'],
    Keyboard: ['show', 'addListener'],
    Duty: ['state', 'stop'],
    AppUpdates: ['check'],
    AssistantBridge: ['hasDictation', 'dictate']
  }
  window.Capacitor = {
    PluginHeaders: Object.entries(apis).map(([name, methods]) => ({
      name,
      methods: methods.map((name) => ({ name, rtype: 'promise' }))
    })),
    nativePromise: window.qaNative
  }
})
// Worklet modules are loaded outside the page's request interception.
const server = await preview({ preview: { host: '127.0.0.1', port: 0, open: false } })
const origin = 'http://127.0.0.1:' + server.httpServer.address().port
const button = (name) => page.getByRole('button', { name, exact: typeof name === 'string' })
const click = (name) => button(name).first().click()
const main = () => page.getByText('值班概览', { exact: true }).waitFor()
const form = () => page.getByLabel('账号', { exact: true }).waitFor()
const login = async (keep = true) => {
  await form()
  await page.getByLabel('服务地址', { exact: true }).fill('https://ops.example.org')
  await page.getByLabel('账号', { exact: true }).fill('tester')
  await page.getByLabel('密码', { exact: true }).fill('test-secret')
  await page.getByRole('checkbox').setChecked(keep)
  await click('登录')
  await main()
}
const snap = (name) => page.screenshot({ path: shots + '/' + name + '.png' })
const reload = () => page.reload({ waitUntil: 'domcontentloaded' })
try {
  await page.goto(origin)
  failure = 'parallel'
  await login()
  failure = ''
  await page.locator('.summary .nums button').last().getByText('4', {exact:true}).waitFor()
  const stored = await page.evaluate(() => JSON.stringify(localStorage))
  assert(!stored.includes(token) && !stored.includes('test-secret') && !stored.includes('tester'))
  assert(vault && vault.id === user.id)
  await reload()
  await main()
  assert.equal(calls.filter((k) => k === '/auth/token').length, 1)
  failure = 'offline'
  await reload()
  await button('重试').waitFor()
  await snap('offline')
  assert(vault)
  failure = ''
  await click('重试')
  await main()
  failure = 'late'
  await reload()
  await click('使用密码登录')
  await form()
  await page.waitForTimeout(700)
  await form()
  assert.equal(vault, null)
  for (const reason of ['401', 'id', 'password', 'join', 'mode', 'offline-mode']) {
    failure = ''
    await login()
    failure = reason
    await reload()
    await form()
    assert.equal(vault, null, reason)
  }
  failure = 'password'
  await page.getByLabel('账号', { exact: true }).fill('tester')
  await page.getByLabel('密码', { exact: true }).fill('test-secret')
  await click('登录')
  await page.getByLabel('新密码', {exact:true}).fill('changed-test-secret')
  failure = 'wrong-space'
  await click('保存新密码')
  await page.getByRole('alert').filter({hasText:'所选空间不符'}).waitFor()
  assert(!calls.includes('/users/me/password'))
  failure = 'password'
  await click('保存新密码')
  await page.getByRole('alert').filter({hasText:'密码已修改'}).waitFor()
  assert.equal(calls.filter(p => p === '/users/me/password').length, 1)
  failure = 'keystore'
  await login()
  assert(!vault)
  await reload()
  await form()
  failure = ''
  await login(false)
  assert(!vault)
  await reload()
  await form()
  assert(!(await page.getByRole('checkbox').isChecked()))
  await click('团队版')
  edition = 'enterprise'
  await login()
  await reload()
  await main()
  assert(vault.base.endsWith('/team-edition'))
  // 后续计数只覆盖切换地址后的恢复，先等原空间完成首页同步与排查计数。
  await page.locator('.summary .nums button').last().getByText('4', {exact:true}).waitFor()
  const count = calls.length
  await page.evaluate(() => localStorage.setItem('v2.address', 'https://changed.invalid'))
  await reload()
  await form()
  assert.equal(vault, null)
  assert.equal(calls.length, count)
  await login()
  failure = 'logout'
  await click('工具')
  await click(/退出登录/)
  await page.locator('dialog[open] .primary').click()
  await page.getByLabel('账号', { exact: true }).waitFor({ timeout: 950 })
  assert.equal(vault, null)
  await reload()
  await form()
  failure = ''
  console.log(
    'session: restore, offline, cancel, expiry, identity, policy, storage failure, opt-out, team binding, logout passed'
  )
  await login()
  await click('AI 排查')
  const mic = () => click('语音输入')
  const input = page.getByLabel('排查问题')
  await input.fill('帮我')
  await mic()
  await page.getByText('可点输入法上的麦克风进行听写').waitFor()
  assert.equal(typing, 1)
  assert(await input.evaluate((el) => el === document.activeElement))
  system = true
  await mic()
  await click('开始输入')
  await page.waitForFunction(() => document.querySelector('textarea').value === '帮我检查网络')
  assert.equal(voiced, 0)
  voice = 'on'
  await reload()
  await main()
  await click('AI 排查')
  await input.fill('先')
  await page.evaluate(() => {
    navigator.mediaDevices.getUserMedia = async () => {
      throw new DOMException('denied', 'NotAllowedError')
    }
  })
  await mic()
  await click('开始录音')
  await page.getByText(/麦克风权限未开启/).waitFor()
  await click('使用输入法')
  assert.equal(await input.inputValue(), '先')
  assert.equal(voiced, 0)
  await page.evaluate(() => {
    delete navigator.mediaDevices.getUserMedia
  })
  async function record() {
    await mic()
    await click('开始录音')
    await button('结束并转写').waitFor()
    await page.waitForTimeout(600)
  }
  await record()
  await snap('speaking')
  await click('取消')
  await record()
  await page.evaluate(() => {
    Object.defineProperty(document, 'hidden', { value: true, configurable: true })
    document.dispatchEvent(new Event('visibilitychange'))
    delete document.hidden
  })
  await button('结束并转写').waitFor({ state: 'hidden' })
  assert.equal(voiced, 0)
  assert.equal(await input.inputValue(), '先')
  await record()
  await click('结束并转写')
  await page.waitForFunction(() => document.querySelector('textarea').value === '先看磁盘')
  assert.equal(voiced, 1)
  failure = 'asr'
  await record()
  await click('结束并转写')
  await page.getByText('语音服务暂时不可用').waitFor()
  assert.equal(await input.inputValue(), '先看磁盘')
  await click('关闭面板')
  failure = 'slow-asr'
  await record()
  await click('结束并转写')
  await page.waitForTimeout(220)
  await click('放弃结果')
  await page.waitForTimeout(1350)
  assert.equal(await input.inputValue(), '先看磁盘')
  assert.equal(voiced, 3)
  assert.deepEqual(errors, [])
  console.log(
    'speech: IME, native, cancel, worklet, WAV multipart, draft-only, failure, late response passed'
  )
} catch (e) {
  console.log((await page.locator('body').innerText()).slice(-370), errors)
  await snap('failure')
  throw e
} finally {
  await browser.close()
  await server.close()
}
