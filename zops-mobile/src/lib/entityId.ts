/** 默认保持数字。超过安全整数的正 BIGINT 在浏览器内按十进制字符串传递。 */
export type EntityId = number | string

export function routeId(raw: unknown): EntityId | null {
  if (typeof raw === 'number') return Number.isSafeInteger(raw) && raw > 0 ? raw : null
  if (typeof raw !== 'string' || !/^[1-9]\d{0,18}$/.test(raw)) return null
  const n = Number(raw)
  return Number.isSafeInteger(n) ? n : BigInt(raw) <= 9223372036854775807n ? raw : null
}

// 先匹配完整的 JSON 字符串，避免修改正文、转义引号中的假字段。只处理整数和纯整数 ID 数组。
const jsonMember = /"((?:[^"\\]|\\.)*)"(?:\s*:\s*(\d{16,}(?=\s*[,}])|\[[\d,\s]*\]))?/g
const identifier = /^(?:ids?|IDs?|.+(?:Ids?|IDs?|_ids?))$/
export function preserveIds(raw: string): string
export function preserveIds(raw: unknown): unknown
export function preserveIds(raw: unknown) {
  if (typeof raw !== 'string' || !/^\s*[\[{]/.test(raw) || !/\d{16}/.test(raw)) return raw
  return raw.replace(jsonMember, (member, key: string, value?: string) => {
    if (!value || !identifier.test(key)) return member
    const exact = value.replace(/\d{16,}/g, (token) =>
      Number.isSafeInteger(Number(token)) ? token : '"' + token + '"'
    )
    return member.slice(0, -value.length) + exact
  })
}
