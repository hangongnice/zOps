import type { PanelRole } from '@/api/panel'

export const EXPERT_CATEGORIES = [
  { value: 'ALL', label: '全部' },
  { value: 'infrastructure', label: '系统与资源' },
  { value: 'network', label: '网络与接入' },
  { value: 'application', label: '数据与服务' },
  { value: 'engineering', label: '研发与质量' },
  { value: 'delivery', label: '容器与交付' },
  { value: 'kubernetes', label: 'K8s 集群' },
  { value: 'security', label: '安全治理' },
] as const

export const PRIMARY_EXPERT_KEYS = [
  'system', 'network', 'performance', 'storage', 'database', 'middleware',
  'app', 'container', 'security', 'logs', 'backup',
  'k8s-workload', 'k8s-service', 'k8s-node',
  'fullstack', 'frontend', 'backend', 'api', 'code-review', 'qa',
  'architect', 'deploy-ops', 'deploy-container', 'deploy-security',
  'deploy-database', 'deploy-network', 'deploy-domain',
] as const

const PROFILE: Record<string, { category: string; tags: string[] }> = {
  system: { category: 'infrastructure', tags: ['Linux', '资源诊断', '进程分析'] },
  network: { category: 'network', tags: ['网络连通', 'DNS', '端口诊断'] },
  performance: { category: 'infrastructure', tags: ['CPU 负载', '内存压力', '资源瓶颈'] },
  storage: { category: 'infrastructure', tags: ['文件系统', '磁盘空间', 'I/O 排查'] },
  middleware: { category: 'application', tags: ['缓存', '消息队列', '依赖故障'] },
  logs: { category: 'application', tags: ['异常日志', '时间线', '故障证据'] },
  backup: { category: 'application', tags: ['备份完整性', '恢复条件', '数据保护'] },
  database: { category: 'application', tags: ['数据库', '慢查询', '连接诊断'] },
  app: { category: 'application', tags: ['服务状态', '运行日志', '配置诊断'] },
  container: { category: 'delivery', tags: ['Docker', 'Kubernetes', '容器诊断'] },
  'k8s-workload': { category: 'kubernetes', tags: ['Kubernetes', 'Pod 重启', '发布异常'] },
  'k8s-service': { category: 'kubernetes', tags: ['Kubernetes', '应用连接', '服务端口'] },
  'k8s-node': { category: 'kubernetes', tags: ['Kubernetes', 'K3s', '节点未就绪'] },
  security: { category: 'security', tags: ['异常登录', '权限核查', '安全取证'] },
  fullstack: { category: 'engineering', tags: ['全栈链路', '接口联调', '运行排障'] },
  'code-review': { category: 'engineering', tags: ['代码评审', '缺陷定位', '质量分析'] },
  frontend: { category: 'engineering', tags: ['Vue / React', '页面交互', '前端排障'] },
  backend: { category: 'engineering', tags: ['服务逻辑', '异常分析', '后端排障'] },
  api: { category: 'engineering', tags: ['接口联调', 'HTTP', '调用链路'] },
  website: { category: 'engineering', tags: ['网站访问', '静态资源', '浏览器问题'] },
  devops: { category: 'engineering', tags: ['CI/CD', '构建流程', '发布诊断'] },
  qa: { category: 'engineering', tags: ['测试分析', '缺陷复现', '验收评审'] },
  architect: { category: 'delivery', tags: ['方案评审', '资源规划', '架构设计'] },
  'deploy-ops': { category: 'delivery', tags: ['服务部署', '健康检查', '回滚验收'] },
  'deploy-container': { category: 'delivery', tags: ['容器交付', 'Compose', '持久化'] },
  'deploy-security': { category: 'security', tags: ['变更评审', '最小权限', '暴露面'] },
  'deploy-fullstack': { category: 'engineering', tags: ['全栈交付', '服务联调', '上线验收'] },
  'deploy-frontend': { category: 'engineering', tags: ['前端构建', '站点发布', '路由配置'] },
  'deploy-backend': { category: 'engineering', tags: ['后端构建', '服务部署', '接口验收'] },
  'deploy-database': { category: 'application', tags: ['数据库部署', '持久化', '连接验收'] },
  'deploy-network': { category: 'network', tags: ['网络接入', '代理配置', '端口规划'] },
  'deploy-middleware': { category: 'application', tags: ['中间件交付', '运行配置', '服务依赖'] },
  'deploy-monitor': { category: 'infrastructure', tags: ['监控部署', '日志采集', '告警配置'] },
  'deploy-backup': { category: 'application', tags: ['备份方案', '恢复验收', '数据保护'] },
  'deploy-domain': { category: 'network', tags: ['域名配置', 'HTTPS', '证书交付'] },
}

const CATEGORY_KEYS: Record<string, string[]> = {
  infrastructure: ['performance', 'storage', 'system'],
  network: ['network', 'routing', 'dns-lb', 'firewall', 'vpn', 'certificate'],
  application: ['database', 'storage', 'middleware', 'app', 'api', 'website'],
  engineering: ['frontend', 'backend', 'fullstack', 'code-review', 'qa', 'devops', 'mobile', 'miniprogram', 'ai-agent', 'product'],
  security: ['security', 'deploy-security'],
}

export function expertCategory(key: string): string {
  return PROFILE[key]?.category
    ?? Object.entries(CATEGORY_KEYS).find(([, keys]) => keys.includes(key))?.[0]
    ?? 'delivery'
}

export function expertCategoryLabel(key: string): string {
  return EXPERT_CATEGORIES.find((c) => c.value === expertCategory(key))?.label ?? '其他方向'
}

export function expertTags(role: PanelRole): string[] {
  return PROFILE[role.key]?.tags ?? [expertCategoryLabel(role.key), role.taskMode === 'DEPLOY' ? '部署交付' : '只读分析']
}

export function isPrimaryExpert(key: string): boolean {
  return (PRIMARY_EXPERT_KEYS as readonly string[]).includes(key)
}

export function orderedExperts(roles: PanelRole[], includeExtended = false): PanelRole[] {
  const primaryOrder = new Map<string, number>(PRIMARY_EXPERT_KEYS.map((key, index) => [key, index]))
  return roles.filter((r) => includeExtended || isPrimaryExpert(r.key))
    .sort((a, b) => (primaryOrder.get(a.key) ?? 100) - (primaryOrder.get(b.key) ?? 100))
}

export interface ExpertTeamDefinition {
  key: string
  name: string
  description: string
  category: string
  taskMode: PanelRole['taskMode']
  icon: string
  color: string
  tags: string[]
  memberKeys: string[]
}

/** Every preset must fit the backend's four-expert cap. Order also determines the deployment lead. */
export const EXPERT_TEAMS: ExpertTeamDefinition[] = [
  { key: 'k8s-diagnosis-team', name: 'K8s 联合诊断团', description: '一起核对应用日志、服务连接和节点状态，找出集群故障发生在哪一层。', category: 'kubernetes', taskMode: 'DIAGNOSE', icon: 'k8s-team', color: '#2366bf', tags: ['Kubernetes', '集群排障', '恢复验证'], memberKeys: ['k8s-workload', 'k8s-service', 'k8s-node', 'app'] },
  { key: 'diagnose-team', name: '综合故障诊断团', description: '从主机、网络、应用与安全四个方向交叉诊断，适合故障原因尚不明确的场景。', category: 'infrastructure', taskMode: 'DIAGNOSE', icon: 'system', color: '#2563eb', tags: ['故障定位', '交叉验证', '综合排障'], memberKeys: ['system', 'network', 'app', 'security'] },
  { key: 'db-team', name: '数据服务诊断团', description: '从数据库、中间件、主机资源和应用调用核对连接失败、慢查询与依赖故障。', category: 'application', taskMode: 'DIAGNOSE', icon: 'database', color: '#7c3aed', tags: ['慢查询', '资源瓶颈', '应用依赖'], memberKeys: ['database', 'middleware', 'system', 'app'] },
  { key: 'engineering-team', name: '全栈问题会诊团', description: '联合检查前端、接口、后端与数据库证据，定位跨层调用和前后端联调问题。', category: 'engineering', taskMode: 'DIAGNOSE', icon: 'fullstack', color: '#0891b2', tags: ['全栈链路', '接口联调', '跨层诊断'], memberKeys: ['fullstack', 'frontend', 'backend', 'database'] },
  { key: 'frontend-team', name: '前端体验排障团', description: '检查浏览器表现、静态资源、接口请求和网络接入，分析白屏、交互与加载异常。', category: 'engineering', taskMode: 'DIAGNOSE', icon: 'frontend', color: '#2563eb', tags: ['页面异常', '前端交互', '资源加载'], memberKeys: ['frontend', 'website', 'api', 'network'] },
  { key: 'backend-team', name: '后端接口诊断团', description: '从后端逻辑、接口调用、数据库与服务状态交叉核查，定位接口失败和业务链路异常。', category: 'engineering', taskMode: 'DIAGNOSE', icon: 'backend', color: '#6366f1', tags: ['服务异常', '接口诊断', '数据库依赖'], memberKeys: ['backend', 'api', 'database', 'app'] },
  { key: 'quality-team', name: '代码质量评审团', description: '结合可获取的代码和缺陷证据，评审前后端实现、异常处理与测试验收风险。', category: 'engineering', taskMode: 'DIAGNOSE', icon: 'code-review', color: '#d97706', tags: ['代码评审', '缺陷分析', '测试验收'], memberKeys: ['code-review', 'backend', 'frontend', 'qa'] },
  { key: 'k8s-team', name: '容器服务诊断团', description: '检查容器运行、主机资源、网络连接及应用日志，分析容器退出和服务不可用。', category: 'delivery', taskMode: 'DIAGNOSE', icon: 'container', color: '#0d9488', tags: ['容器异常', '服务诊断', '运行环境'], memberKeys: ['container', 'system', 'network', 'app'] },
  { key: 'network-team', name: '网络访问排障团', description: '沿网络、DNS、证书和应用链路检查访问失败、超时与 HTTPS 异常。', category: 'network', taskMode: 'DIAGNOSE', icon: 'network', color: '#2563eb', tags: ['连接超时', 'DNS', 'HTTPS'], memberKeys: ['network', 'dns-lb', 'certificate', 'app'] },
  { key: 'security-team', name: '安全核查团', description: '结合安全取证、网络规则、应用状态和日志，核对可疑访问与暴露面。', category: 'security', taskMode: 'DIAGNOSE', icon: 'security', color: '#2563eb', tags: ['异常访问', '端口暴露', '安全日志'], memberKeys: ['security', 'firewall', 'app', 'logs'] },
  { key: 'release-team', name: '上线方案评审团', description: '由交付工程师牵头，联合评估架构、安全和容器方案，再按授权完成部署与验收。', category: 'delivery', taskMode: 'DEPLOY', icon: 'architect', color: '#ea580c', tags: ['上线评审', '风险核查', '交付验收'], memberKeys: ['deploy-ops', 'architect', 'deploy-security', 'deploy-container'] },
  { key: 'deploy-team', name: '容器部署交付团', description: '由容器交付工程师牵头，检查启动依赖、持久化、安全配置和部署后的健康状态。', category: 'delivery', taskMode: 'DEPLOY', icon: 'deploy-container', color: '#059669', tags: ['容器部署', '配置检查', '健康验收'], memberKeys: ['deploy-container', 'deploy-ops', 'deploy-security'] },
  { key: 'fullstack-delivery-team', name: '全栈项目交付团', description: '由全栈交付工程师牵头，协同完成前端、后端与访问安全的部署评估和上线验收。', category: 'engineering', taskMode: 'DEPLOY', icon: 'fullstack', color: '#0891b2', tags: ['全栈上线', '前后端交付', '安全验收'], memberKeys: ['deploy-fullstack', 'deploy-frontend', 'deploy-backend', 'deploy-security'] },
  { key: 'frontend-delivery-team', name: '前端网站上线团', description: '评估构建产物、域名证书、静态路由与访问安全，在授权范围内发布前端站点。', category: 'engineering', taskMode: 'DEPLOY', icon: 'frontend', color: '#2563eb', tags: ['站点发布', '域名证书', '前端验收'], memberKeys: ['deploy-frontend', 'deploy-domain', 'deploy-ops', 'deploy-security'] },
  { key: 'backend-delivery-team', name: '后端服务交付团', description: '联合核查后端构建、数据库依赖、启动流程与安全配置，完成服务上线和健康验收。', category: 'engineering', taskMode: 'DEPLOY', icon: 'backend', color: '#6366f1', tags: ['后端上线', '依赖检查', '服务验收'], memberKeys: ['deploy-backend', 'deploy-database', 'deploy-ops', 'deploy-security'] },
  { key: 'data-delivery-team', name: '数据服务交付团', description: '评审数据库部署、备份恢复和访问权限，明确持久化配置与上线后的恢复条件。', category: 'application', taskMode: 'DEPLOY', icon: 'database', color: '#7c3aed', tags: ['数据服务', '备份恢复', '持久化'], memberKeys: ['deploy-database', 'deploy-backup', 'deploy-ops', 'deploy-security'] },
]

export type ExpertTeam = ExpertTeamDefinition & { members: PanelRole[] }

export function availableExpertTeams(roles: PanelRole[]): ExpertTeam[] {
  const byKey = new Map(roles.map((r) => [r.key, r]))
  return EXPERT_TEAMS.filter((team) => team.memberKeys.length >= 2 && team.memberKeys.length <= 4
    && new Set(team.memberKeys).size === team.memberKeys.length
    && team.memberKeys.every((key) => byKey.get(key)?.taskMode === team.taskMode))
    .map((team) => ({ ...team, members: team.memberKeys.map((key) => byKey.get(key)!) }))
}
