export interface ExpertGlyph {
  /** Secondary filled surfaces give the icon depth without relying on gradients. */
  surfaces: string[]
  lines: string[]
}

const glyph = (lines: string[], surfaces: string[] = []): ExpertGlyph => ({ lines, surfaces })

/** A single 24px grid, rounded strokes, and domain-specific silhouettes at every size. */
export const EXPERT_GLYPHS: Record<string, ExpertGlyph> = {
  system: glyph(['M5 3.5h14a1.5 1.5 0 0 1 1.5 1.5v5a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 10V5A1.5 1.5 0 0 1 5 3.5Z', 'M5 12.5h14a1.5 1.5 0 0 1 1.5 1.5v5a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 19v-5A1.5 1.5 0 0 1 5 12.5Z', 'M7 7.5h.1M7 16.5h.1M11 7.5h5M11 16.5h5'], ['M4 4h16v7H4ZM4 13h16v7H4Z']),
  network: glyph(['M10 3.5h4v4h-4zM3.5 16.5h5v4h-5zM15.5 16.5h5v4h-5z', 'M12 7.5v4M6 16.5v-5h12v5M12 11.5v5', 'M10 16.5h4v4h-4z'], ['M10 3.5h4v4h-4ZM3.5 16.5h5v4h-5ZM15.5 16.5h5v4h-5Z']),
  database: glyph(['M4.5 6c0-2 3.4-3.5 7.5-3.5s7.5 1.5 7.5 3.5-3.4 3.5-7.5 3.5S4.5 8 4.5 6Z', 'M4.5 6v6c0 2 3.4 3.5 7.5 3.5s7.5-1.5 7.5-3.5V6', 'M4.5 12v6c0 2 3.4 3.5 7.5 3.5s7.5-1.5 7.5-3.5v-6', 'M8 12.1h.1M8 18.1h.1'], ['M4.5 6c0-2 3.4-3.5 7.5-3.5s7.5 1.5 7.5 3.5-3.4 3.5-7.5 3.5S4.5 8 4.5 6Z']),
  app: glyph(['M5 3.5h14A1.5 1.5 0 0 1 20.5 5v14a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 19V5A1.5 1.5 0 0 1 5 3.5ZM3.5 8.5h17', 'M7 6h.1M10 6h.1', 'M6.5 14h3l1.5-3 2.5 7 1.5-4h2.5'], ['M4 4h16v4H4Z']),
  container: glyph(['M12 2.5 17 5.3v5.5L12 13.5l-5-2.7V5.3Z', 'M7 5.3 12 8l5-2.7M12 8v5.5', 'M7 10.7 12 13.5V19l-5 2.7L2 19v-5.5ZM2 13.5l5 2.7 5-2.7M7 16.2v5.5', 'M17 10.7l5 2.8V19l-5 2.7-5-2.7v-5.5ZM12 13.5l5 2.7 5-2.7M17 16.2v5.5'], ['M7 5.3 12 8v5.5l-5-2.7ZM2 13.5l5 2.7v5.5L2 19ZM12 13.5l5 2.7v5.5L12 19Z']),
  security: glyph(['M12 2.5 20 6v6c0 4.5-4 7.7-8 9.5-4-1.8-8-5-8-9.5V6Z', 'M8.5 11.8 11 14.3l4.8-5'], ['M12 2.5 20 6v6c0 4.5-4 7.7-8 9.5Z']),
  fullstack: glyph(['M12 2.5 21 7.2 12 12 3 7.2Z', 'M3 12l9 4.8 9-4.8M3 16.8l9 4.7 9-4.7', 'M12 12v4.8'], ['M3 7.2 12 12l9-4.8-9-4.7Z']),
  'code-review': glyph(['M5 3.5h14A1.5 1.5 0 0 1 20.5 5v8M3.5 16V5A1.5 1.5 0 0 1 5 3.5M3.5 8h17', 'M8.5 11.5 6 14l2.5 2.5M12 11.5l2.5 2.5-2.5 2.5', 'M15 19l2 2 4-4M3.5 20.5h8'], ['M4 4h16v4H4Z', 'M16 16h6v6h-6Z']),
  architect: glyph(['M4 3.5h16v17H4Z', 'M4 9h16M10 9v11.5M10 15h10', 'M7 3.5V2M16 3.5V2M2.5 6.5H4M20 18h1.5'], ['M4 3.5h16V9H4ZM10 15h10v5.5H10Z']),
  'deploy-ops': glyph(['M10 14 7 11c2-4.5 6.7-7.4 13-7-0.4 6.3-2.7 11-7 13Z', 'M7 11 3 12l3.5 3.5M13 17l-1 4-3.5-3.5', 'M14.5 7.5a2 2 0 1 0 0 4 2 2 0 0 0 0-4Z', 'M7 17l-3 3M6 16l-3 1M8 18l-1 3'], ['M7 11c2-4.5 6.7-7.4 13-7-0.4 6.3-2.7 11-7 13Z']),
  'deploy-container': glyph(['M11 2.5l8 4.2V15l-8 4.2L3 15V6.7Z', 'M3 6.7l8 4.1 8-4.1M11 10.8v8.4M7 4.6l8 4.2', 'M15.5 20h6M19 17.5l2.5 2.5-2.5 2.5'], ['M3 6.7l8 4.1v8.4L3 15Z']),
  'deploy-security': glyph(['M12 2.5 20 6v6c0 4.5-4 7.7-8 9.5-4-1.8-8-5-8-9.5V6Z', 'M9 11V9a3 3 0 0 1 6 0v2M8 11h8v6H8ZM12 13.5v1.5'], ['M12 2.5 20 6v6c0 4.5-4 7.7-8 9.5Z']),
  storage: glyph(['M5 3.5h14v17H5ZM5 12h14', 'M8 7.5h5M8 16.5h5M16 7.5h.1M16 16.5h.1'], ['M5 3.5h14V12H5Z']),
  middleware: glyph(['M9 3h6v6H9ZM3 15h6v6H3ZM15 15h6v6h-6Z', 'M12 9v3M6 15v-3h12v3'], ['M9 3h6v6H9ZM3 15h6v6H3ZM15 15h6v6h-6Z']),
  performance: glyph(['M4 18a9 9 0 1 1 16 0M5.5 8l2 1M18.5 8l-2 1M12 3v3M12 15l5-6', 'M10 15a2 2 0 1 0 4 0 2 2 0 0 0-4 0ZM7 21h10'], ['M4 18a9 9 0 1 1 16 0l-8-3Z']),
  frontend: glyph(['M3 4h18v16H3ZM3 8h18M8 8v12M6 6h.1M9 6h.1M11 12h7M11 15h5'], ['M3 8h5v12H3Z']),
  backend: glyph(['M8.5 5 3 12l5.5 7M15.5 5l5.5 7-5.5 7M13.5 4l-3 16'], ['M8.5 5 3 12l5.5 7Z']),
  /* 终端用「窗口 + 提示符」：`</>` 是写代码的符号，放在终端入口上读起来像开发工具 */
  terminal: glyph([
    'M4 4.5h16a1.5 1.5 0 0 1 1.5 1.5v12a1.5 1.5 0 0 1-1.5 1.5H4A1.5 1.5 0 0 1 2.5 18V6A1.5 1.5 0 0 1 4 4.5Z',
    'M6.6 9.8 9.3 12.5 6.6 15.2',
    'M12.4 15.2h5.2',
  ], []),
  /* 虚拟机：宿主方框里套一台虚拟机，下面一条底座 */
  vm: glyph(['M3.5 4.5h17v11h-17z', 'M7.5 8h6v4.5h-6z', 'M9 15.5v3M15 15.5v3M7 18.5h10'], []),
  /* AI 运维：星芒代表「模型」，三个点代表协作的 Agent */
  'ai-ops': glyph([
    'M12 3.2l1.9 5.4 5.4 1.9-5.4 1.9L12 17.8l-1.9-5.4L4.7 10.5l5.4-1.9Z',
    'M18.6 16.6h.1M20.6 19.6h.1M16.6 20.6h.1',
  ], []),
  /* 工具箱：带提手的手提箱，中间一道锁扣 */
  toolbox: glyph([
    'M3.5 8.5h17v11h-17z',
    'M8.8 8.5V5.6h6.4v2.9',
    'M3.5 13h17',
    'M10 13v2.6h4V13',
  ], []),
  api: glyph(['M8 3v4M16 3v4M6 7h12v5a6 6 0 0 1-12 0ZM12 18v3M9 21h6'], ['M6 7h12v5a6 6 0 0 1-12 0Z']),
  routing: glyph(['M4 4h5v5H4ZM15 15h5v5h-5Z', 'M9 6.5h5a3.5 3.5 0 0 1 3.5 3.5v5M15 11.5l2.5 3.5 2.5-3.5M6.5 9v11M4 17.5l2.5 2.5L9 17.5'], ['M4 4h5v5H4ZM15 15h5v5h-5Z']),
  firewall: glyph(['M3 4h18v16H3ZM3 9h18M3 14h18M9 4v5M15 9v5M9 14v6'], ['M3 4h6v5H3ZM15 9h6v5h-6ZM3 14h6v6H3Z']),
  'dns-lb': glyph(['M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0ZM3 12h18M12 3c-5 5-5 13 0 18M12 3c5 5 5 13 0 18'], ['M12 3c5 5 5 13 0 18a9 9 0 0 0 0-18Z']),
  vpn: glyph(['M12 2.5 20 6v6c0 4.5-4 7.7-8 9.5-4-1.8-8-5-8-9.5V6Z', 'M8 13.5h8M10 10.5l-3 3 3 3M14 10.5l3 3-3 3'], ['M12 2.5 20 6v6c0 4.5-4 7.7-8 9.5Z']),
  logs: glyph(['M6 2.5h9l4 4v15H6ZM15 2.5V7h4M9 11h7M9 14h7M9 17h4'], ['M6 2.5h9V7h4v3H6Z']),
  backup: glyph(['M5 6.5h14v14H5ZM3.5 3.5h17v3h-17ZM9 12h6M12 9v7M9.5 13.5 12 16l2.5-2.5'], ['M5 6.5h14v14H5Z']),
  certificate: glyph(['M5 3h14v13H5ZM8 6h8M8 9h5', 'M13 14a3 3 0 1 0 6 0 3 3 0 0 0-6 0ZM14 17v5l2-1.5 2 1.5v-5'], ['M5 3h14v8H5ZM14 17v5l2-1.5 2 1.5v-5Z']),
  'diagnose-team': glyph(['M3 3h7v7H3ZM14 3h7v7h-7ZM3 14h7v7H3ZM14 14h7v7h-7Z', 'M10 6.5h4M6.5 10v4M17.5 10v4M10 17.5h4'], ['M3 3h7v7H3ZM14 14h7v7h-7Z']),
  'db-team': glyph(['M3 5c0-1.7 3-3 6.5-3S16 3.3 16 5s-3 3-6.5 3S3 6.7 3 5ZM3 5v6c0 1.7 3 3 6.5 3M3 11v6c0 1.7 3 3 6.5 3M16 5v4', 'M12 17a5 5 0 1 0 10 0 5 5 0 0 0-10 0ZM17 17l2-2'], ['M3 5c0-1.7 3-3 6.5-3S16 3.3 16 5s-3 3-6.5 3S3 6.7 3 5ZM12 17a5 5 0 1 0 10 0 5 5 0 0 0-10 0Z']),
  'engineering-team': glyph(['M4 3h16v12H4ZM4 7h16M9 9l-2 2 2 2M15 9l2 2-2 2', 'M12 15v3M5 21v-3h14v3M3 21h4M10 21h4M17 21h4'], ['M4 3h16v4H4Z']),
  'k8s-team': glyph(['M9 2.5h6v6H9ZM2.5 15.5h6v6h-6ZM15.5 15.5h6v6h-6Z', 'M12 8.5v4M5.5 15.5v-3h13v3'], ['M9 2.5h6v6H9ZM2.5 15.5h6v6h-6ZM15.5 15.5h6v6h-6Z']),
  'release-team': glyph(['M8 4H5v18h14V4h-3M8 2h8v4H8Z', 'M8 11l1.5 1.5L12 10M14 11h2M8 17l1.5 1.5L12 16M14 17h2'], ['M8 2h8v4H8ZM5 8h14v14H5Z']),
  'deploy-team': glyph(['M3 4h7v7H3ZM14 4h7v7h-7ZM3 15h7v7H3Z', 'M14 18h7M18 15l3 3-3 3M10 7.5h4M6.5 11v4'], ['M3 4h7v7H3ZM3 15h7v7H3Z']),
}

// Extended specialties keep a consistent symbol language with their parent domain.
const aliases: Record<string, string> = {
  'k8s-workload': 'container', 'k8s-service': 'network', 'k8s-node': 'system', 'k8s-diagnosis-team': 'k8s-team',
  'network-team': 'network', 'security-team': 'security',
  website: 'frontend', miniprogram: 'app', devops: 'deploy-ops', 'ai-agent': 'middleware',
  mobile: 'frontend', qa: 'code-review', product: 'architect',
  'deploy-database': 'database', 'deploy-network': 'network', 'deploy-middleware': 'middleware',
  'deploy-monitor': 'performance', 'deploy-backup': 'backup', 'deploy-domain': 'certificate',
  'deploy-fullstack': 'fullstack', 'deploy-frontend': 'frontend',
  'deploy-backend': 'backend',
  'frontend-team': 'engineering-team', 'backend-team': 'engineering-team', 'quality-team': 'release-team',
  'fullstack-delivery-team': 'deploy-team', 'frontend-delivery-team': 'engineering-team',
  'backend-delivery-team': 'engineering-team', 'data-delivery-team': 'db-team',
}
for (const [key, target] of Object.entries(aliases)) EXPERT_GLYPHS[key] = EXPERT_GLYPHS[target]!

export const FALLBACK_EXPERT_GLYPH = glyph(
  ['M8 8a4 4 0 1 0 8 0 4 4 0 0 0-8 0ZM4 21a8 8 0 0 1 16 0'],
  ['M8 8a4 4 0 1 0 8 0 4 4 0 0 0-8 0Z'],
)
