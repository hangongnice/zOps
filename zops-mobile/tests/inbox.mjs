import { chromium } from 'playwright-core'
import { preview } from 'vite'
import assert from 'node:assert/strict'

const server = await preview({ preview: { host: '127.0.0.1', port: 0, open: false } })
const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
})
try {
  const page = await browser.newPage({ viewport: { width: 320, height: 680 }, isMobile: true, hasTouch: true })
  page.setDefaultTimeout(4000)
  const errors = []
  page.on('pageerror', e => errors.push(e.message))
  const html = '<h2>周报 &amp; 计划</h2><table><tr><td>磁盘</td><td>92%</td></tr></table>' +
    '<ul><li>先确认</li><li>再处理</li></ul><img alt="示意图" src="https://unused.invalid/i">' +
    '<script>window.unexpected=true</script><style>unused</style><p hidden>unused</p>' +
    '<p>' + 'a'.repeat(2000) + '</p>'
  const post = { id: '9007199254740993', title: '轮值通知', content: '交接事项', confirmed: false,
    requiredAck: true, revoked: false }
  const messages = [
    { id: 10, title: '长公告' + 't'.repeat(120), content: html, contentIsHtml: true, read: true },
    { id: 11, title: '普通通知', content: '<b>示例</b>', read: true },
    { id: 12, title: post.title, content: post.content, sourceType: 'TEAM_ANNOUNCEMENT', teamId: 7,
      refType: 'POST', refId: post.id, eventCode: 'ACK_REQUIRED', read: false },
    { id: 13, title: '普通团队公告', content: '今日例会', sourceType: 'TEAM_ANNOUNCEMENT', teamId: 7,
      refType: 'POST', refId: 9, eventCode: 'POSTED', read: false }
  ]
  let confirmations = 0, mismatch = true
  await page.route('https://unused.invalid/**', route => { errors.push('外部请求'); return route.abort() })
  await page.route('https://ops.example.org/**', async route => {
    const headers = { 'access-control-allow-origin': '*', 'access-control-allow-headers': 'authorization,content-type,idempotency-key',
      'access-control-allow-methods': 'GET,POST,OPTIONS' }
    if (route.request().method() === 'OPTIONS') return route.fulfill({ status: 204, headers })
    const path = new URL(route.request().url()).pathname.split('/api/')[1]
    const parts = {
      'auth/token': {token:'fixture'}, 'users/me': {id:1,username:'tester'}, 'system/mode': {mode:'enterprise'},
      'monitor/summary': {hosts:[]}, 'notifications/unread-count': {count: +!messages[2].read},
      'notifications/page': {items:messages}, 'agent/sessions/today-count':0, 'alerts/stats':{open:0,ack:0},
      'teams/my': [{id:7,name:'平台组',myRole:'OPERATOR'}]
    }
    if (path === 'teams/7/announcements/9/open') {
      messages[3].read = true
      parts[path] = { ...post, id:9, requiredAck:false }
    }
    if (path === 'teams/7/announcements/9/confirm') errors.push('普通公告误发确认')
    if (path === 'teams/7/announcements/' + post.id + '/open') {
      messages[2].read = true
      parts[path] = mismatch ? {...post,id:123} : post
      mismatch = false
    }
    if (path === 'teams/7/announcements/' + post.id + '/confirm') {
      confirmations++
      post.confirmed = true
      parts[path] = post
    }
    return route.fulfill({ headers, json: { code:0, data: parts[path] ?? [] } })
  })
  const click = name => page.getByRole('button', {name, exact: typeof name === 'string'}).first().click()
  await page.goto('http://127.0.0.1:' + server.httpServer.address().port)
  await click('团队版')
  await page.getByLabel('服务地址').fill('https://ops.example.org')
  await page.getByLabel('账号').fill('tester')
  await page.getByLabel('密码',{exact:true}).fill('fixture')
  await click('登录')
  await click('消息通知')
  await click(/长公告/)
  const body = page.locator('.message-body p')
  const text = await body.textContent()
  for (const value of ['周报 & 计划','磁盘 · 92%', '• 先确认','• 再处理','示意图']) assert(text.includes(value))
  assert(!/unused|<script|<img/.test(text))
  assert(await body.evaluate(el => el.scrollWidth <= el.clientWidth + 1 && el.scrollHeight > el.clientHeight))
  assert.equal(await page.evaluate(() => window.unexpected), undefined)
  await body.evaluate(el => { el.scrollTop = 160 })
  await click('刷新')
  await page.locator('main[aria-busy=false]').waitFor()
  assert.equal(await body.evaluate(el => el.scrollTop),160)
  await click(/普通通知/)
  assert.equal(await body.textContent(), '<b>示例</b>')
  await click(/普通团队公告/)
  await click('标为已读')
  await click('取消')
  assert.equal(messages[3].read, false)
  await click('标为已读')
  await page.locator('dialog[open]').getByRole('button', {name:'标为已读'}).click()
  await page.getByText('标为已读', {exact:true}).waitFor({state:'hidden'})
  assert.equal(messages[3].read, true)
  assert.equal(confirmations, 0)
  await click(/轮值通知/)
  assert.equal(messages[2].read, false)
  await click('查看回执并标为已读')
  await page.getByText('公告状态已变化，请重新核对').waitFor()
  assert.equal(confirmations, 0)
  await click('查看公告回执')
  await click('取消')
  assert.equal(confirmations, 0)
  await click('查看公告回执')
  await click('确认已阅')
  await page.getByText('已确认阅读', {exact:true}).waitFor()
  assert.equal(confirmations, 1)
  assert.deepEqual(errors, [])
  console.log('Inbox: plain text, inert HTML, long content and team acknowledgment passed')
} finally {
  await browser.close()
  server.httpServer.close()
}

