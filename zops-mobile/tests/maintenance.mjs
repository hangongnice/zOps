import assert from 'node:assert/strict'
import { chromium } from 'playwright-core'
import { preview } from 'vite'

const server = await preview({
  build: { outDir: process.env.TEST_DIST || 'dist' },
  preview: { host: '127.0.0.1', port: 0, open: false }
})
const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
})
try {
  const page = await browser.newPage({ viewport: { width: 360, height: 740 }, isMobile: true, hasTouch: true })
  page.setDefaultTimeout(4500)
  const errors = []
  page.on('pageerror', (e) => errors.push(e.message))
  await page.addInitScript(() => {
    window.androidBridge = {}
    localStorage.setItem('zops.updateOrigin', 'https://updates.example.org')
    window.duty = { enabled: false, notificationsAllowed: false, lastSuccessAt: 0, failures: 0, recoveredAt: 0 }
    window.installs = []
    window.role = 'ADMIN'
    window.approvals = 0
    window.approvalStatus = 'PENDING'
    window.todayQueries = 0
    window.usage = 23
    window.alertStatus = 'open'
    window.msgRev = 0
    const plugins = {
      ZopsHttp: ['request'], LoginSession: ['clear'], App: ['getInfo', 'addListener'],
      StatusBar: ['setStyle', 'setOverlaysWebView', 'setBackgroundColor'], Keyboard: ['addListener'],
      Duty: ['state', 'stop', 'permission', 'enable'], AppUpdates: ['check', 'install', 'addListener', 'removeListener']
    }
    window.Capacitor = {
      PluginHeaders: Object.entries(plugins).map(([name, methods]) => ({
        name, methods: methods.map(method => ({ name:method, rtype: name === 'App' && method === 'addListener' ? 'callback' : 'promise' }))
      })),
      nativeCallback(plugin, action, options, callback) {
        if (plugin === 'App' && options.eventName === 'appStateChange') window.resume = callback
        return 'callback'
      },
      async nativePromise(plugin, action, o) {
        if (plugin === 'App' && action === 'getInfo') return { version: '3.1.14' }
        if (plugin === 'AppUpdates' && action === 'check') {
          window.checkedOrigin = o.origin
          window.checks = (window.checks || 0) + 1
          if (window.checks === 1) await new Promise(resolve => { window.finishAuto = resolve })
          return { available: true, version: '3.1.15', bytes: 2097152, resumeBytes: 1048576, sha256: 'a'.repeat(64) }
        }
        if (plugin === 'AppUpdates' && action === 'install') {
          window.installs.push(o)
          if (window.installs.length === 1) throw new Error('下载中断，已保留进度')
        }
        if (plugin === 'Duty') {
          if (action === 'stop') window.duty.enabled = false
          if (action === 'enable') {
            window.duty.enabled = true
            window.baseline = [o.last, o.paged]
          }
          return { ...window.duty }
        }
        if (plugin !== 'ZopsHttp') return {}
        const path = new URL(o.url).pathname.replace(/^\/team-edition/, '')
        if (path === '/api/agent/sessions/today-count') window.todayQueries++
        if (path.endsWith('/approve')) window.approvals++
        if (path === '/api/notifications/page') {
          if (!o.url.includes('unreadOnly=true')) return {
            status: 200, text: JSON.stringify({code:0,data:{items:[{id:70,title:'消息版本 ' + window.msgRev,read:true}]}})
          }
          if (window.legacy) return {status:404,text:''}
          return { status:200, text:'{"code":0,"data":{"items":[{"id":9007199254740993},{"id":9007199254740992}]}}' }
        }
        const data = {
          '/api/notifications/my': [{id:123}],
          '/api/auth/token': { token: 'demo' }, '/api/users/me': { id: 1, username: 'test' },
          '/api/users/me/avatar': { username: 'test', image: window.avatar ?? null },
          '/api/system/mode': { mode: 'enterprise' },
          '/api/teams/my': [{id:7,name:'平台组',myRole:window.role}],
          '/api/teams/7/approvals/pending-count': {count:1},
          '/api/teams/7/approvals': window.role === 'ADMIN' ? [{id:20,teamId:7,hostName:'qa-node',applicantId:4,
            risk:'HIGH',command:'sample',applicant:'qa',status:window.approvalStatus,createdAt:new Date().toISOString()}] : [], '/api/agent/sessions/today-count': 0,
          '/api/monitor/summary': { hosts: [{hostId:11,name:'primary',address:'192.0.2.11',cpu:window.usage,status:'online'}], total:1,online:1,offline:0,unknown:0 },
          '/api/hosts': [{id:11,name:'primary',hostKeyFp:'verified'}],
          '/api/alerts': [{id:5, hostId:11, hostName:'primary', metric:'cpu',ruleName:'CPU 告警', status:'open',level:'critical'}],
          '/api/alerts/host/11': [{id:5, hostId:11,hostName:'primary',metric:'cpu',ruleName:'CPU 告警',status:window.alertStatus,level:'critical'}],
          '/api/hosts/11/metrics': {points:[]},
          '/api/alerts/stats': { open: 0, ack: 0 }, '/api/notifications/unread-count': { count: 0 }
        }
        if (path === window.hold) {
          window.hold = null
          await new Promise(resolve => { window.releaseResponse = resolve })
          window.releaseResponse = null
        }
        return { status: 200, text: JSON.stringify({ code: 0, data: data[path] ?? [] }) }
      }
    }
  })
  const click = name => page.getByRole('button', { name, exact: typeof name === 'string' }).first().click()
  const check = text => page.getByText(text, { exact: false }).first().waitFor()
  await page.goto('http://127.0.0.1:' + server.httpServer.address().port)
  const update = page.locator('.login-update')
  assert(await update.evaluate(el => el.getBoundingClientRect().bottom <= innerHeight))
  assert.equal(await page.locator('.update-dialog').count(), 0)
  await page.waitForFunction(() => !!window.finishAuto)
  await update.click()
  await check('正在检查更新')
  await page.evaluate(() => window.finishAuto())
  await check('已安装 3.1.14')
  await check('发现新版本 3.1.15')
  assert.equal(await page.evaluate(() => window.checks), 1)
  await click('关闭更新')
  await page.locator('.update-dialog').waitFor({state:'detached'})
  assert(await update.evaluate(el => document.activeElement === el))
  await page.setViewportSize({width:360, height:656})
  await click('团队版')
  assert(await page.locator('.login .primary').evaluate(el => el.getBoundingClientRect().bottom <= innerHeight))
  await page.setViewportSize({width:360, height:740})
  await page.getByLabel('服务地址', { exact: true }).fill('https://ops.example.org')
  await page.getByLabel('账号', { exact: true }).fill('test')
  await page.getByLabel('密码', { exact: true }).fill('demo')
  await page.getByRole('checkbox').setChecked(false)
  await page.evaluate(() => { window.hold = '/api/auth/token' })
  await click('登录')
  await page.waitForFunction(() => !!window.releaseResponse)
  assert(await page.getByRole('button', {name:'连接中…'}).isDisabled())
  assert.equal(await page.locator('.login [aria-busy=true]').count(), 1)
  await page.evaluate(() => { window.hold = '/api/teams/my'; window.releaseResponse() })
  await page.waitForFunction(() => window.hold === null && !!window.releaseResponse)
  await check('正在核对')
  assert(await page.locator('.summary .nums button').last().isDisabled())
  await page.evaluate(() => window.releaseResponse())
  await check('待审批')
  await page.locator('main[aria-busy=false]').waitFor()
  assert.equal(await page.evaluate(() => window.todayQueries), 0)
  await click('主机')
  await click(/primary/)
  await check('主机工具')
  await check('23%')
  const delayedRefresh = async path => {
    await page.evaluate(p => { window.hold = p },path)
    await click('刷新')
    await page.waitForFunction(() => !!window.releaseResponse)
  }
  await delayedRefresh('/api/monitor/summary')
  await page.evaluate(() => { window.usage = 75; return window.resume({isActive:true}) })
  await page.evaluate(() => window.releaseResponse())
  await check('75%')
  await click('返回')
  await click(/待办/)
  await click(/CPU 告警/)
  await check('事件进展')
  await delayedRefresh('/api/alerts/host/11')
  await page.evaluate(() => { window.alertStatus = 'resolved'; return window.resume({isActive:true}) })
  await page.evaluate(() => window.releaseResponse())
  await check('已恢复')
  await click('返回')
  await click('消息')
  await check('消息版本 0')
  await page.evaluate(() => { window.msgRev = 1; return window.resume({isActive:true}) })
  await check('消息版本 1')
  await click('审批')
  await click(/qa-node/)
  await click('核对并批准')
  await check('批准并执行？')
  await page.evaluate(() => { window.approvalStatus = 'REJECTED'; return window.resume({isActive:true}) })
  await check('已驳回')
  assert.equal(await page.locator('dialog[open]').count(), 0)
  assert.equal(await page.evaluate(() => window.approvals), 0)
  await page.evaluate(() => { window.approvalStatus = 'PENDING'; return window.resume({isActive:true}) })
  await click('核对并批准')
  await check('批准并执行？')
  await page.evaluate(() => { window.role = 'OPERATOR'; return window.resume({isActive:true}) })
  await check('申请不存在或无权访问该团队')
  assert.equal(await page.locator('dialog[open]').count(),0)
  assert.equal(await page.getByText('核对并批准').count(),0)
  assert.equal(await page.evaluate(() => window.approvals),0)
  await click('返回')
  await check('暂无审批记录')
  await page.evaluate(() => { window.role = 'ADMIN'; return window.resume({isActive:true}) })
  await check('qa-node')
  await page.evaluate(() => { window.role = 'OPERATOR'; return window.resume({isActive:true}) })
  await check('暂无审批记录')
  assert.equal(await page.getByText(/qa-node/).count(),0)
  await click('工具')
  await check('后台核对已关闭')
  await check('通知受限')
  await page.locator('.account-card .iconbox').waitFor()
  await page.evaluate(() => {
    window.avatar = document.createElement('canvas').toDataURL('image/png')
    return window.resume({isActive:true})
  })
  await page.waitForFunction(() => document.querySelector('.account-avatar')?.naturalWidth > 0)
  await page.evaluate(() => { window.avatar = null; return window.resume({isActive:true}) })
  await page.locator('.account-card .iconbox').waitFor()
  await page.evaluate(() => Object.assign(window.duty, {
    enabled: true, notificationsAllowed: true, failures: 2, lastSuccessAt: Date.now() - 120000
  }))
  await click('值班')
  await click('工具')
  await check('连续失败 2 次')
  await check('最近核对成功')
  await page.evaluate(() => Object.assign(window.duty, { failures: 0, recoveredAt: Date.now(), lastSuccessAt: Date.now() }))
  await click('值班')
  await click('工具')
  await check('已恢复')
  await click(/值班提醒/)
  await check('后台核对已关闭')
  for (const legacy of [false,true]) {
    await page.evaluate(v => {window.legacy = v}, legacy)
    await click(/值班提醒/)
    await click('允许并开启')
    await check('已开启')
    assert.deepEqual(await page.evaluate(()=>window.baseline),legacy ? ['123',false] : ['9007199254740993',true])
    await click(/值班提醒/)
    await check('后台核对已关闭')
  }
  await click(/检查更新/)
  await check('已下载 1.00 MB')
  await page.getByText('最近更新记录').click()
  await check('重做值班概览')
  await page.setViewportSize({width: 320, height: 450})
  const resume = page.getByRole('button', {name:'继续下载'})
  assert(await resume.evaluate(el => el.getBoundingClientRect().bottom <= innerHeight))
  await page.getByText('更新来源', {exact:true}).click()
  const field = page.getByLabel('更新服务地址', {exact:true})
  await field.fill('http://updates.example.org')
  assert.equal(await resume.count(), 0)
  await click('保存并检查')
  await check('来源未保存')
  assert.equal(await resume.count(), 0)
  assert.equal(await page.evaluate(() => localStorage.getItem('zops.updateOrigin')), 'https://updates.example.org')
  await click('撤销修改')
  await resume.waitFor()
  assert.equal(await field.inputValue(), 'https://updates.example.org')
  await page.evaluate(() => {
    const set = Storage.prototype.setItem
    Storage.prototype.setItem = function(key, value) {
      if (key === 'zops.updateOrigin') {
        Storage.prototype.setItem = set
        throw new DOMException('Quota')
      }
      set.call(this, key, value)
    }
  })
  await field.fill('https://new.example.org/')
  await click('保存并检查')
  await check('无法写入本机设置')
  assert.equal(await resume.count(), 0)
  await click('撤销修改')
  await resume.waitFor()
  assert.equal(await page.evaluate(() => window.checkedOrigin), 'https://updates.example.org')
  await field.fill('https://new.example.org/')
  await click('保存并检查')
  await resume.waitFor()
  assert.equal(await field.inputValue(), 'https://new.example.org')
  assert.equal(await page.evaluate(() => window.checkedOrigin), 'https://new.example.org')
  assert.deepEqual(await page.evaluate(() => window.installs), [])
  await click('继续下载')
  await check('下载中断')
  assert.equal(await page.locator('.update-body').evaluate(el => el.scrollTop), 0)
  await click('重试更新')
  await check('已打开系统安装界面')
  assert.deepEqual(await page.evaluate(() => window.installs), Array(2).fill({ sha256: 'a'.repeat(64) }))
  assert.deepEqual(errors, [])
  console.log('Duty and updates: idle, permission, failures, recovery, stop, notes, resume and retry passed')
} finally {
  await browser.close()
  server.httpServer.close()
}
