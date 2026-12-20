/** 图标随前端离线打包，新增资源来源见 public/app-icons-NOTICE.txt。 */
const FILES = import.meta.glob<string>('@/assets/appicons/*.{svg,png}', {
  eager: true,
  query: '?url',
  import: 'default',
})

/** 文件名 → 资源 URL，例如 `nginx` → `/assets/nginx-abc123.svg` */
const URLS: Record<string, string> = {}
for (const [path, url] of Object.entries(FILES)) {
  const name = path.split('/').pop() || ''
  URLS[name.replace(/\.(svg|png)$/i, '')] = url
}

/** 取一个应用的图标地址；没有对应文件的返回 null，由调用方画兜底字形。 */
export function appIconUrl(key: string): string | null {
  return URLS[key] ?? null
}

/** 兜底用的品牌色，只在图标缺失时给首字母方块上色。 */
const FALLBACK: Record<string, string> = {
  postgres: '#336791', mariadb: '#003545', mongo: '#087c43', influxdb: '#3454cf',
  memcached: '#206d73', httpd: '#9e2448', adminer: '#345687', phpmyadmin: '#5d6794',
  'uptime-kuma': '#15715b', gitea: '#417732', registry: '#2362aa', rabbitmq: '#b54400',
  nginx: '#009639',
  caddy: '#1473b8',
  openresty: '#1b3a5c',
  wordpress: '#21759b',
  mysql: '#00758f',
  redis: '#d82c20',
  nodejs: '#539e43',
  python: '#3776ab',
  golang: '#00add8',
  dotnet: '#512bd4',
  java: '#007396',
  php: '#777bb4',
  jumpserver: '#1a7cf1',
  qlpanel: '#f5a623',
  dataease: '#2b6cb0',
  'zabbix-proxy': '#d40000',
  ollama: '#111827',
  'deepseek-harness': '#4d6bfe',
  'hermes-agent': '#1f2937',
  openclaw: '#dc2626',
  frps: '#0f766e',
  frpc: '#14b8a6',
  openlist: '#2563eb',
  'ddns-go': '#22c55e',
}

/** 缺图标时的方块底色。 */
export function appIconColor(key: string): string {
  return FALLBACK[key] ?? '#64748b'
}
