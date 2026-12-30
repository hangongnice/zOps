import { readFileSync } from 'node:fs'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
export default defineConfig({
  plugins: [
    vue({ features: { optionsAPI: false } }),
    {
      name: 'login-assets',
      transformIndexHtml(html, { bundle }) {
        // 首屏只嵌入登录控件使用的图标，业务页面按需加载完整图标库。
        const controls = ['eye', 'sun', 'moon', 'arrow-right', 'swatch-book', 'chevron-down', 'cloud-download', 'loader']
        const sprite = readFileSync('src/icons.svg', 'utf8')
        const symbols = [...sprite.matchAll(/<symbol id="([^"]+)"[^>]*>.*?<\/symbol>/gs)]
          .filter(([, id]) => controls.includes(id.slice(2)) || html.includes(`href="#${id}"`))
          .map(([symbol]) => symbol)
        const tags = Object.values(bundle ?? {})
          .filter(file => /^assets\/workspace-.*\.(js|css)$/.test(file.fileName))
          .map(file => ({
            tag: 'link',
            attrs: {
              ...(file.type === 'chunk' ? { rel: 'modulepreload' } : { rel: 'preload', as: 'style' }),
              href: './' + file.fileName,
              crossorigin: ''
            }
          }))
        return { html: html.replace('<!-- login-icons -->', symbols.join('')), tags }
      }
    }
  ],
  base: './',
  build: {
    target: 'chrome100',
    modulePreload: { polyfill: false },
    // 合并启动必需的静态依赖，业务路由仍按需载入。
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            { name: 'entry', test: /[/\\]src[/\\](?:start|lib[/\\]loginFields)\.ts$/, priority: 10 },
            { name: 'workspace', test: /[/\\]src[/\\](?:main\.ts|App\.vue)$/ }
          ]
        }
      }
    }
  }
})
