import { defineConfig, type Plugin } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

// 开发阶段的主入口就是这里：pnpm dev 起在 5174，改 .vue 文件保存即生效（热更新），
// 不需要任何编译步骤。页面里所有 /api 请求由下面的代理转发给 48081 的后端。
// 前端代码一律写相对路径 /api，所以开发、打包、部署到哪都不用改代码。
export default defineConfig({
  base: './',
  plugins: [
    vue(),
    elementStyles(),
    {
      name: 'team-workspace-entry',
      enforce: 'post',
      generateBundle: {
        order: 'post',
        handler(_, bundle) {
          const entry = bundle['index.html']
          if (entry?.type !== 'asset' || typeof entry.source !== 'string' || !entry.source.includes('<base href="/"')) {
            this.error('构建首页缺少工作区基准路径')
          }
          this.emitFile({ type: 'asset', fileName: 'team-index.html',
            source: entry.source.replace('<base href="/"', '<base href="/team-edition/"') })
        },
      },
    },
  ],
  // 与 README 的构建兼容目标一致；Firefox 取 121，覆盖界面使用的 :has()。
  build: {
    target: ['chrome111', 'edge111', 'firefox121', 'safari16.4'],
    cssTarget: ['chrome111', 'edge111', 'firefox121', 'safari16.4'],
  },
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  server: {
    // 显式绑 IPv4：不写 host 时 Vite 只监听 IPv6 的 [::1]，
    // 于是 localhost 能开、但 127.0.0.1:5174 打不开（Vite 8 在 Windows 上的实测行为）。
    host: '127.0.0.1',
    port: 5174,
    // 端口被占用时直接报错退出，不要静默改用 5174/5175 —— 否则地址与文档、书签对不上。
    strictPort: true,
    proxy: {
      // 开发页面由 Vite 提供；入口请求单独交给后端签发许可，再重定向回 /login。
      '/__entry': {
        target: 'http://127.0.0.1:' + (process.env.ZOPS_BACKEND_PORT || '48081'),
        changeOrigin: false,
        rewrite: (path) => path.replace(/^\/__entry/, ''),
      },
      '/api': {
        target: 'http://127.0.0.1:' + (process.env.ZOPS_BACKEND_PORT || '48081'),
        // 保留浏览器访问的 Host/端口，使后端能严格校验 Cookie 写请求的 Origin。
        changeOrigin: false
      },
      '/ws': {
        target: 'ws://127.0.0.1:' + (process.env.ZOPS_BACKEND_PORT || '48081'),
        ws: true,
        changeOrigin: false
      }
    }
  }
})

// 保留全局组件注册。样式跟随使用它的 Vue 模块分包，命令式消息仍从 main.ts 加载。
// 仅处理应用构建和开发服务器。日期与表格由各自的异步组件加载样式。
function elementStyles(): Plugin {
  const controls = new Set([
    'alert', 'badge', 'button', 'card', 'checkbox', 'descriptions', 'dialog', 'divider', 'drawer', 'dropdown', 'empty',
    'form', 'form-item', 'input', 'input-number', 'loading', 'option', 'option-group', 'pagination', 'progress',
    'popover', 'radio', 'radio-button', 'select', 'switch', 'tag', 'tooltip', 'upload',
  ])
  const parent: Record<string, string> = {
    'checkbox-group':'checkbox', 'dropdown-item':'dropdown', 'dropdown-menu':'dropdown',
    'radio-group':'radio', 'descriptions-item':'descriptions',
  }
  return {
    name: 'element-component-css',
    enforce: 'post',
    transform(code, id) {
      if (!/\.vue(?:$|\?vue&type=(?:template|script)\b)/.test(id)) return
      const types = new Set<string>()
      // Vue 编译后的组件名也覆盖 :is 中的动态字符串标签。
      for (const match of code.matchAll(/["']el-([a-z-]+)["']/g)) {
        const name = match[1]!
        types.add(parent[name] ?? name)
      }
      if (/resolveDirective\w*\(["']loading["']\)/.test(code)) types.add('loading')
      const imports: string[] = []
      for (const type of types) {
        if (type === 'button-group') imports.push("import 'element-plus/theme-chalk/el-button-group.css'")
        if (controls.has(type)) imports.push("import 'element-plus/es/components/" + type + "/style/css'")
      }
      if (imports.length) return { code: code + '\n' + imports.join('\n'), map: null }
    },
  }
}
