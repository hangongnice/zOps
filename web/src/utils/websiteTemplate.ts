import DOMPurify from 'dompurify'

export function safeWebsitePreview(html: string) {
  const doc = DOMPurify.sanitize(html, {
    WHOLE_DOCUMENT: true, RETURN_DOM: true, USE_PROFILES: { html: true },
    FORBID_TAGS: ['meta', 'base', 'link', 'iframe', 'object', 'embed', 'form', 'audio', 'video'],
    FORBID_ATTR: ['href', 'action', 'formaction', 'srcset', 'target', 'ping', 'autofocus'],
  })
  if (!(doc instanceof Element)) throw new Error('网页中无有效文档')
  const head = doc.querySelector('head')
  if (!head) throw new Error('无法生成网页预览')
  const policy = document.createElement('meta')
  policy.httpEquiv = 'Content-Security-Policy'
  policy.content = "default-src 'none'; style-src 'unsafe-inline'; img-src data:; form-action 'none'; base-uri 'none'"
  head.prepend(policy)
  return '<!doctype html>\n' + doc.outerHTML
}

export function templateVariables(html: string): string[] {
  return [...new Set([...html.matchAll(/\{\{\s*([a-zA-Z][a-zA-Z0-9_]{0,39})\s*\}\}/g)].map(m => m[1]!))]
}
export function renderWebsiteTemplate(html: string, values: Record<string, string>) {
  return html.replace(/\{\{\s*([a-zA-Z][a-zA-Z0-9_]{0,39})\s*\}\}/g, (_, key: string) =>
    (values[key] || '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]!))
}
