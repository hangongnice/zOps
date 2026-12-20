// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import { renderWebsiteTemplate, safeWebsitePreview, templateVariables } from './websiteTemplate'

describe('网站模板', () => {
  it('提取唯一变量并对替换文本转义', () => {
    expect(templateVariables('{{ title }} {{title}} {{description}} {{invalid-name}}')).toEqual(['title', 'description'])
    expect(renderWebsiteTemplate('<h1>{{title}}</h1>', { title: '<img src=x onerror=alert(1)>"&' })).toBe('<h1>&lt;img src=x onerror=alert(1)&gt;&quot;&amp;</h1>')
    expect(renderWebsiteTemplate('{{unknown}}', {})).toBe('')
  })
  it('预览移除脚本和主动内容并限制外部资源', () => {
    const html = safeWebsitePreview('<!doctype html><html><head><meta http-equiv="refresh" content="0;url=https://bad.test"></head><body><script>alert(1)</script><iframe src="https://bad.test"></iframe><img src="https://bad.test/a" onerror="alert(1)"><a href="https://bad.test">link</a><h1>网页标题</h1></body></html>')
    expect(html).not.toContain('<script'); expect(html).not.toContain('<iframe'); expect(html).not.toContain('onerror=')
    expect(html).not.toContain('http-equiv="refresh"'); expect(html).not.toContain('href=')
    expect(html).toContain("default-src 'none'"); expect(html).toContain('<h1>网页标题</h1>')
  })
})
