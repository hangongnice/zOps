import { readFileSync } from 'node:fs'
import { expect, it } from 'vitest'

it('服务端工作台入口覆盖所有静态路由，未知地址不进入单页应用', () => {
  const source = readFileSync('src/router/index.ts','utf8')
  const controller = readFileSync('../server/src/main/java/com/aiops/common/WorkspacePage.java','utf8')
  const paths = [...source.matchAll(/^\s*path: '([^']+)'/gm)].map(m=>m[1]!).filter(p=>!p.includes(':'))
    .map(p=>p.startsWith('/')?p:'/'+p).sort()
  const allowed = [...controller.split('Set.of(')[1]!.split(');')[0]!.matchAll(/"([^"]+)"/g)].map(m=>m[1]).sort()
  expect(allowed).toEqual(paths)
})
