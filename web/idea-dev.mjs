// IDEA 专用。每个版本使用独立的端口、代理和依赖缓存，避免并行启动互相覆盖。
import { createServer } from 'vite'

const mode = process.argv[2]
if (!['personal', 'enterprise'].includes(mode)) throw new Error('缺少有效的 IDEA 版本参数')
const personal = mode === 'personal'
const port = personal ? 5174 : 5175
process.env.ZOPS_BACKEND_PORT = personal ? '48081' : '48082'

let server
// 父进程被 IDE 强制终止时也关闭监听，避免留下指向旧后端的代理。
process.stdin.once('end', async () => {
  await server?.close()
  process.exit(0)
})
process.stdin.resume()
try {
  server = await createServer({
    cacheDir: `node_modules/.vite-idea-${mode}`,
    server: { host: '127.0.0.1', port, strictPort: true, fs: { strict: true, allow: [process.cwd()] } },
  })
  await server.listen()
  console.log(`[IDEA] ${personal ? '个人版' : '团队版'}前端热更新 http://${personal ? '127.0.0.1' : 'localhost'}:${port}/`)
} catch (e) {
  console.error('[IDEA] 前端热更新未启动，可继续使用后端端口访问已构建页面。', e.message)
  await server?.close()
  process.exit(1)
}
