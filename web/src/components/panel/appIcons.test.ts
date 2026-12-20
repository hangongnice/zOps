import { it, expect } from 'vitest'
import { appIconUrl } from './appIcons'
import { readFileSync } from 'node:fs'

it('商店中每个应用都有离线 Logo', () => {
  const source = readFileSync('../server/src/main/java/com/aiops/managed/appstore/AppCatalog.java','utf8')
  const keys = [...source.matchAll(/new App\("([a-z0-9-]+)"/g)].map(m=>m[1]!)
  expect(keys.length).toBeGreaterThan(0)
  for (const key of keys) expect(appIconUrl(key), key).toBeTruthy()
})
