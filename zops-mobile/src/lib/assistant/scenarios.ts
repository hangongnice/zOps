// 与网页版 DiagnoseView 的常用运维任务保持一致。
export const opsShortcuts: Array<{
  label: string
  detail: string
  prompt: string
  paths: string[]
  deploy?: boolean
}> = [
  {
    label: '故障排查',
    detail: '异常定位与证据核对',
    prompt: '请协助定位故障。\n故障现象：\n发生时间：\n影响范围：',
    paths: ['M3 12h4l2-6 4 12 2-6h6']
  },
  {
    label: '服务部署',
    detail: '运行环境与服务配置',
    deploy: true,
    prompt: '请协助部署服务，先核对运行环境、依赖和端口，再给出执行计划。\n服务与版本：\n验收条件：',
    paths: ['M3 4h18v7H3zM3 14h18v6H3z', 'M7 7.5h.01M7 17h.01']
  },
  {
    label: '项目上线',
    detail: '版本发布与上线验证',
    deploy: true,
    prompt:
      '请协助完成项目上线，先检查发布条件，列出发布步骤、验证方法和回滚方案。\n项目与目标版本：\n发布环境：',
    paths: ['m12 4 5.5 5.5L12 15l-5.5-5.5z', 'M12 21v-6M5 19l3-3m11 3-3-3']
  },
  {
    label: '主机巡检',
    detail: '系统健康与资源用量',
    prompt: '请执行一次主机健康巡检，核对 CPU、内存、磁盘与关键服务状态，并列出异常项及对应证据。',
    paths: ['M12 3l7 3v5c0 5-3 8-7 10-4-2-7-5-7-10V6z', 'M9 12l2 2 4-4']
  },
  {
    label: '性能排查',
    detail: 'CPU、内存与系统负载',
    prompt: '请检查系统整体性能，确认 CPU、内存和负载是否正常',
    paths: ['M3 12h4l2-5 4 10 2-5h6']
  },
  {
    label: '进程分析',
    detail: '资源占用与异常进程',
    prompt: '请分析当前占用 CPU 和内存最多的进程，判断是否存在异常',
    paths: ['M4 19V9M10 19V5M16 19v-7M22 19h-2']
  },
  {
    label: '磁盘空间',
    detail: '分区用量与大目录',
    prompt: '请检查磁盘空间使用情况，找出占用空间最大的目录',
    paths: ['M4 6h16v5H4z', 'M4 13h16v5H4z', 'M7 8.5h.01M7 15.5h.01']
  },
  {
    label: '网络连接',
    detail: '连接状态与监听端口',
    prompt: '请检查系统网络连接、端口监听和常见网络故障',
    paths: ['M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18z', 'M3 12h18', 'M12 3c3 3 3 15 0 18', 'M12 3c-3 3-3 15 0 18']
  },
  {
    label: '状态复查',
    detail: '复核当前指标与异常',
    prompt: '请复查当前主机状态，列出仍需关注的异常指标及对应证据',
    paths: ['M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z', 'M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z']
  },
  {
    label: '服务状态',
    detail: '系统服务与启动状态',
    prompt: '请检查系统服务的运行状态和监听端口是否正常',
    paths: ['M9 3v4M15 3v4', 'M6 7h12v3a6 6 0 0 1-12 0z', 'M12 16v5']
  },
  {
    label: '资源配置',
    detail: '配置现状与优化建议',
    prompt: '请分析系统资源配置是否合理，并给出优化建议',
    paths: ['M4 7h16M4 17h16', 'M9 4v6M15 14v6']
  }
]

export const THINK_OPTIONS = [
  { value: 'low', label: '低' },
  { value: 'medium', label: '中' },
  { value: 'high', label: '高' },
  { value: 'max', label: '最高' }
] as const
export interface UsageStat {
  model: string

  promptTokens: number

  completionTokens: number

  totalTokens: number

  cachedTokens: number | null

  reasoningTokens: number | null

  contextTokens: number

  contextWindow: number

  systemTokens: number

  toolsTokens: number

  messageTokens: number
}
