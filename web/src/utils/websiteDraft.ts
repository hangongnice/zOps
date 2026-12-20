import { safeWebsitePreview } from './websiteTemplate'
import type { WebsiteForm } from '@/api/website'
import { workspaceKey } from './workspace'

type Draft = { form: WebsiteForm } | { html: string }
let pending: { key: string; user: string; hostId: number; draft: Draft } | null = null
const owner = () => workspaceKey(localStorage.getItem(workspaceKey('aiops.username')) || '')

export function websiteDraft(hostId: number, lang: string, text: string) {
  let draft: Draft
  if (lang.toLowerCase() === 'html') {
    draft = { html: safeWebsitePreview(text) }
  } else {
    if (lang.toLowerCase() !== 'json') throw new Error('需要 JSON 格式的建站参数')
    let f
    try { f = JSON.parse(text) } catch { throw new Error('建站草稿的 JSON 格式不正确') }
    if (!f || !['static','proxy'].includes(f.type) || typeof f.name !== 'string' || !f.name.trim()
        || typeof f.domains !== 'string' || !f.domains.trim() || !Number.isInteger(f.port) || f.port < 1 || f.port > 65535
        || (f.type === 'static' ? typeof f.rootPath !== 'string' || !f.rootPath.startsWith('/') : typeof f.upstream !== 'string' || !f.upstream.trim())) {
      throw new Error('请核对草稿中的站点名、域名、类型、端口和目录或上游地址')
    }
    draft = {form:{name:f.name, domains:f.domains, type:f.type, port:f.port,
      rootPath:f.type === 'static' ? f.rootPath : '', upstream:f.type === 'proxy' ? f.upstream : ''}}
  }
  const key = crypto.randomUUID()
  pending = { key, user:owner(), hostId, draft }
  return {name:'websites', query:{draft:key,hostId:String(hostId)}}
}

export function takeWebsiteDraft(key: unknown) {
  if (!pending || key !== pending.key) return null
  const item = pending
  pending = null
  return item.user === owner() ? item : null
}
