// @vitest-environment jsdom
import { describe, it, expect } from 'vitest'
import { sanitizeHtml } from './sanitizeHtml'

/**
 * 公告正文的 HTML 净化。
 *
 * <p>这里守的是一条真实攻击链：普通用户提交「部署授权申请」的用途 →
 * 后端把这段原文拼进推给管理员的站内通知 → 管理员打开消息中心时渲染。
 * 通知正文一旦能被注入脚本，管理员的登录态就会被借用（JWT 存在 HttpOnly Cookie，
 * 脚本读不到内容，但同源请求会自动带上它），进而接管全部被管主机。
 *
 * <p>所以断言不能只看「字符串里还有没有 onerror」，必须落到真实 DOM 上：
 * 净化后的结果要能安全地交给 v-html。
 */
describe('sanitizeHtml：把不可信输入变成安全 DOM', () => {
  function render(html: string): HTMLElement {
    const el = document.createElement('div')
    el.innerHTML = sanitizeHtml(html)
    return el
  }

  it('剥掉 script 标签', () => {
    const el = render('<script>alert(1)</script>正文')
    expect(el.querySelectorAll('script')).toHaveLength(0)
    expect(el.textContent).toContain('正文')
  })

  it('剥掉带引号的事件属性', () => {
    const el = render('<img src="x" onerror="alert(1)">')
    expect(el.querySelectorAll('img')[0].getAttribute('onerror')).toBeNull()
  })

  it('剥掉不带引号的事件属性（正则黑名单的老漏洞）', () => {
    const el = render('<img src=x onerror=alert(1)>')
    expect(el.querySelectorAll('img')[0].getAttribute('onerror')).toBeNull()
  })

  it('剥掉 svg 的 onload', () => {
    const el = render('<svg onload=alert(1)></svg>')
    expect(el.querySelectorAll('svg')).toHaveLength(0)
  })

  it('剥掉 iframe 等危险容器', () => {
    const el = render('<iframe src="javascript:alert(1)"></iframe>')
    expect(el.querySelectorAll('iframe')).toHaveLength(0)
  })

  it('javascript: 协议的链接不保留 href', () => {
    const el = render('<a href="javascript:alert(1)">点我</a>')
    const a = el.querySelectorAll('a')[0]
    expect(a.getAttribute('href')).toBeNull()
    // 文字本身要留下
    expect(a.textContent).toBe('点我')
  })

  it('details 的 ontoggle 不会成为真实属性', () => {
    const el = render('<details open ontoggle=alert(1)></details>')
    // <details> 不在白名单里，整个元素被移除；即便被保留，也不得留下 ontoggle
    expect(el.querySelectorAll('details')[0]?.getAttribute('ontoggle') ?? null).toBeNull()
  })

  it('净化结果里不允许存在任何 on* 事件属性', () => {
    const payloads = [
      '<img src=x onerror=alert(1)>',
      '<svg onload=alert(1)></svg>',
      '<details open ontoggle=alert(1)></details>',
      '<body onload=alert(1)>',
      '<div onmouseover=alert(1)>hover</div>',
      '<form><button formaction=javascript:alert(1)>x</button></form>',
    ]
    for (const p of payloads) {
      const el = render(p)
      for (const node of Array.from(el.querySelectorAll('*'))) {
        for (const attr of Array.from(node.attributes)) {
          expect(attr.name.toLowerCase().startsWith('on')).toBe(false)
        }
      }
    }
  })

  it('保留富文本编辑器的正常排版', () => {
    const el = render('<b>粗体</b><i>斜体</i><u>下划线</u>')
    expect(el.querySelectorAll('b')).toHaveLength(1)
    expect(el.querySelectorAll('i')).toHaveLength(1)
    expect(el.querySelectorAll('u')).toHaveLength(1)
  })

  it('保留内嵌图片（data:image 协议）', () => {
    const el = render('<img src="data:image/png;base64,iVBORw0KGgo=" alt="图">')
    const img = el.querySelectorAll('img')[0]
    expect(img.getAttribute('src')).toContain('data:image/png')
    expect(img.getAttribute('alt')).toBe('图')
  })

  it('空输入返回空字符串', () => {
    expect(sanitizeHtml(null)).toBe('')
    expect(sanitizeHtml('')).toBe('')
    expect(sanitizeHtml(undefined)).toBe('')
  })
})
