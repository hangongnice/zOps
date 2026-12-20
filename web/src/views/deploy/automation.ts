export const automationTabs = [
  { key: 'schedules', label: '计划任务' },
  { key: 'script-library', label: '脚本执行' },
  { key: 'inspection', label: 'AI 巡检' },
  { key: 'automation-runs', label: '执行记录' },
]
export const automationRoutes = Object.fromEntries(automationTabs.map(({key}) => [key, key]))
