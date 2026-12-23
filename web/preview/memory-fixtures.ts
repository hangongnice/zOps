/**
 * 预览用的假数据（临时文件，验证完删除）。
 *
 * 刻意写得比真实数据更"重"：长根因、长证据、七步排查、多行命令。
 * 草图那版短文案撑不满版心，测不出滚动问题，这里才是线上真实体量。
 *
 * 多行文本一律用数组 + join('\n')，避免源码里出现转义过的换行。
 */
export interface FixtureFault {
  id: number
  symptom: string
  rootCause: string
  fixCommand: string | null
  verifyCommand: string | null
  hitCount: number
  successCount: number
  failureCount: number
  enabled: number
  verified: number
  verificationNote?: string | null
  sourceSessionId: number | null
  updatedAt: string
  applicability?: string | null
  procedure?: string | null
  evidence?: string | null
  revision?: number
  hostId?: number | null
}

export interface FixtureEvent {
  id: number
  memoryId: number
  sessionId: number | null
  sourceAccessible: boolean
  revision: number
  action: string
  note: string
  snapshot: Partial<FixtureFault>
  createdAt: string
}

export interface FixturePreference {
  id: number
  hostId?: number | null
  sourceSessionId?: number | null
  content: string
  category: string
  enabled: number
  updatedAt: string
}

const nl = (lines: string[]) => lines.join('\n')

export const HOSTS = [
  { hostId: 7, name: 'prod-web-01', os: 'Debian 12 (bookworm)' },
  { hostId: 8, name: 'prod-web-02', os: 'Ubuntu 22.04.4 LTS' },
  { hostId: 9, name: 'prod-db-01', os: 'Rocky Linux 9.3' },
]

const FAULT_101_ROOT_CAUSE = nl([
  '应用容器 app-gateway 在当日 09:12 的滚动发布中拿到了新的 JVM 参数，堆内存上限从 2g 降到 768m，触发了频繁 Full GC；Full GC 期间 Tomcat 工作线程全部阻塞在工作线程池上，accept 队列积压，nginx 在 upstream 侧等待响应头超过 proxy_read_timeout（默认 60s）后断开，于是外层看到的就是 502。发布脚本没有校验 -Xmx 与历史基线一致，回滚时也没有把 JVM 参数一起还原，因此两次回滚都没能恢复。',
])

const FAULT_101_PROCEDURE = nl([
  '1. 看 nginx error.log，确认是 upstream timed out 而不是 connect() failed。',
  '2. 看 access.log 的 $upstream_response_time，>60s 说明后端真的慢，而不是 nginx 侧问题。',
  '3. docker stats 看容器内存与 CPU：内存打满且 CPU 抖动大，怀疑内存而不是 CPU。',
  '4. jstat -gcutil <pid> 1000 10 看 Full GC 频率，Full GC 占比超过 5% 即内存不足。',
  '5. 进容器 cat /proc/1/cmdline，确认 -Xmx 是否与发布前一致。',
  '6. 对比 docker inspect 的 Memory 与 MemorySwap，确认容器限额没有被改小。',
  '7. 恢复内存上限并重启后，用 curl 连续采样 30 分钟，确认 502 不再出现。',
])

const FAULT_101_EVIDENCE = nl([
  '2026-12-04 22:40 采集：jstat Full GC 占比 11.3%，老年代占用 712MB/768MB；nginx 错误日志 30 分钟内 2142 条 upstream timed out；容器 Memory limit 为 805306368 字节；/proc/1/cmdline 中 -Xmx768m 确认为本次发布脚本新写入。发布记录显示当日 09:12 与 09:20 各有一次滚动发布。',
])

const FAULT_101_FIX = nl([
  'docker update --memory 2g --memory-swap 3g app-gateway && docker restart app-gateway',
  'sed -i "s/-Xmx768m/-Xmx2g/" /home/demoops/app/deploy/app.env && grep -n "Xmx" /home/demoops/app/deploy/app.env',
])

const FAULT_101_VERIFY = nl([
  'docker stats --no-stream app-gateway',
  'curl -s -o /dev/null -w "%{http_code} %{time_total}" -H "Host: shop.example.com" http://127.0.0.1:8080/health',
])

const FAULT_101_APPLICABILITY = nl([
  '适用于 Java 8u 以上、使用 Tomcat/Spring Boot 的长驻容器；触发前提是发布时修改过 -Xmx 或容器 memory limit，且故障表现为持续 502 而非间歇 502。不适用于 PHP-FPM、静态站点或上游为外部 SaaS 的场景。',
])

const FAULT_102_ROOT_CAUSE = nl([
  '从库上有一个跑了两个月的 ANALYZE 任务占满 IO，导致 relay log 回放被饿死；同时从库 innodb_flush_log_at_trx_commit=1 且使用机械盘，回放速度只有主库写入速度的三分之一，延迟只会越积越多。',
])

const FAULT_102_PROCEDURE = nl([
  '1. SHOW SLAVE STATUS 看 Seconds_Behind_Master 与 IO_Running。',
  '2. SHOW FULL PROCESSLIST 找长事务或占用 IO 的查询。',
  '3. 确认磁盘类型：机械盘的随机写是回放瓶颈的主要来源。',
  '4. 检查 innodb_flush_log_at_trx_commit，机械盘上建议改为 2。',
  '5. 杀掉阻塞的报表查询，再重启数据库让参数生效。',
  '6. 连续观察 Seconds_Behind_Master 是否稳定下降。',
])

const FAULT_102_EVIDENCE = nl([
  '2026-12-03 15:10 采集：Seconds_Behind_Master=812，IO_Running=Yes，processlist 中存在运行 3 小时的 report 库全表扫描；df -h 显示从库为机械盘挂载；my.cnf 中 innodb_flush_log_at_trx_commit=1。',
])

const FAULT_102_FIX = nl([
  'mysql -h 127.0.0.1 -uroot -p -e "KILL QUERY $(SELECT id FROM information_schema.processlist WHERE command=\'query\' AND time>60)"',
  'sed -i "s/^innodb_flush_log_at_trx_commit=1/innodb_flush_log_at_trx_commit=2/" /etc/mysql/my.cnf && systemctl restart mysql',
])

const FAULT_102_VERIFY = nl([
  'mysql -h 127.0.0.1 -uroot -p -e "SHOW SLAVE STATUS" | grep -E "Seconds_Behind_Master|IO_Running"',
  'mysql -h 127.0.0.1 -uroot -p -e "SHOW FULL PROCESSLIST" | head -20',
])

export const FAULTS: FixtureFault[] = [
  {
    id: 101,
    symptom: '线上商城首页持续返回 502，nginx 错误日志出现 upstream timed out (110: Connection timed out) while reading response header from upstream',
    rootCause: FAULT_101_ROOT_CAUSE,
    fixCommand: FAULT_101_FIX,
    verifyCommand: FAULT_101_VERIFY,
    hitCount: 17,
    successCount: 15,
    failureCount: 2,
    enabled: 1,
    verified: 1,
    verificationNote: nl([
      '按上面的命令把内存上限改回 2g 并重启后，连续观察 30 分钟，502 计数归零，curl 的 time_total 稳定在 120ms 上下，与发布前基线一致。随后把 -Xmx 写回发布脚本的默认值并补了一条内存上限的发布前断言。',
    ]),
    sourceSessionId: 8842,
    updatedAt: '2026-12-05T11:24:00',
    applicability: FAULT_101_APPLICABILITY,
    procedure: FAULT_101_PROCEDURE,
    evidence: FAULT_101_EVIDENCE,
    revision: 4,
    hostId: null,
  },
  {
    id: 102,
    symptom: 'prod-db-01 主从复制延迟持续增大，监控显示 Seconds_Behind_Master 稳定在 800 秒以上',
    rootCause: FAULT_102_ROOT_CAUSE,
    fixCommand: FAULT_102_FIX,
    verifyCommand: FAULT_102_VERIFY,
    hitCount: 6,
    successCount: 5,
    failureCount: 1,
    enabled: 1,
    verified: 1,
    verificationNote: nl([
      '杀掉慢查询并把刷盘参数改为 2 之后，延迟从 812 秒在 6 分钟内回落到 0 秒，IO_Running 保持 Yes，binlog 位点追平。之后把报表查询挪到了独立的只读实例。',
    ]),
    sourceSessionId: 8811,
    updatedAt: '2026-12-03T16:02:00',
    applicability: nl([
      '适用于 MySQL 8 主从复制，且从库为机械盘或存在长事务的场景。不适用于组复制、半同步或从库为 SSD 且负载很轻的环境。',
    ]),
    procedure: FAULT_102_PROCEDURE,
    evidence: FAULT_102_EVIDENCE,
    revision: 2,
    hostId: 9,
  },
  {
    id: 103,
    symptom: '内网机房的文件共享服务在每天上午十点前后出现目录列表加载超时',
    rootCause: nl([
      'smb 服务监听的 445 端口与文件扫描定时任务撞在同一时段，定时任务对共享目录做了一次全量 checksum，把机械盘的随机读打满，smb 的响应被拖到超时。',
    ]),
    fixCommand: nl([
      'systemctl stop file-scan.timer && systemctl disable file-scan.timer',
      'systemctl restart smbd',
    ]),
    verifyCommand: nl([
      'systemctl list-timers | grep file-scan',
      'smbclient -L //127.0.0.1 -N -U% | head -20',
    ]),
    hitCount: 3,
    successCount: 3,
    failureCount: 0,
    enabled: 1,
    verified: 1,
    verificationNote: nl([
      '停掉定时任务后连续三天在十点时段观测，目录列表稳定在 200ms 内返回。',
    ]),
    sourceSessionId: null,
    updatedAt: '2026-11-28T09:41:00',
    applicability: nl([
      '仅适用于文件共享服务与全量扫描任务共用同一块机械盘的场景。',
    ]),
    procedure: nl([
      '1. 确认卡顿时间是否固定，与定时任务周期对齐。',
      '2. iostat -x 1 看 %util 是否在卡顿时段打满。',
      '3. systemctl list-timers 找到冲突的任务。',
      '4. 停用任务并重启共享服务。',
      '5. 用 smbclient 连续采样列表耗时。',
    ]),
    evidence: nl([
      '2026-11-27 10:05 采集：iostat %util=97%，systemctl list-timers 显示 file-scan.timer 在 09:55 触发。',
    ]),
    revision: 1,
    hostId: 7,
  },
  {
    id: 104,
    symptom: '新接入的 Ubuntu 主机上容器网络不通，容器内无法访问宿主机上的 MySQL',
    rootCause: null,
    fixCommand: null,
    verifyCommand: null,
    hitCount: 0,
    successCount: 0,
    failureCount: 0,
    enabled: 1,
    verified: 0,
    sourceSessionId: 8901,
    updatedAt: '2026-12-06T08:15:00',
    applicability: null,
    procedure: null,
    evidence: null,
    revision: 1,
    hostId: 8,
  },
]

export const PREFERENCES: FixturePreference[] = [
  {
    id: 11,
    hostId: null,
    sourceSessionId: null,
    content: '主要管理电商系统，核心服务是 nginx + mysql，发布窗口固定在每周二、周四凌晨 02:00-04:00，窗口外不接受任何写操作。',
    category: 'ENV',
    enabled: 1,
    updatedAt: '2026-12-05T10:02:00',
  },
  {
    id: 12,
    hostId: null,
    sourceSessionId: 8801,
    content: '回答用中文，先给结论再给依据；涉及删除、格式化、重启服务的命令必须先说明影响范围，等确认后再执行。',
    category: 'STYLE',
    enabled: 1,
    updatedAt: '2026-12-04T18:20:00',
  },
  {
    id: 13,
    hostId: null,
    sourceSessionId: null,
    content: '所有 Linux 主机统一用 systemd 管理服务，禁用 SysV init 脚本；主机名一律使用 prod-<用途>-<序号> 格式。',
    category: 'HABIT',
    enabled: 1,
    updatedAt: '2026-11-30T09:10:00',
  },
  {
    id: 14,
    hostId: 7,
    sourceSessionId: null,
    content: 'prod-web-01 承载全部对外流量，健康检查走 /healthz，负载超过 70% 时先横向扩容再考虑纵向升配。',
    category: 'ENV',
    enabled: 1,
    updatedAt: '2026-12-02T14:35:00',
  },
  {
    id: 15,
    hostId: 9,
    sourceSessionId: null,
    content: 'prod-db-01 上的 MySQL 不允许在业务时段执行 ALTER TABLE，所有结构变更走 gh-ost。',
    category: 'HABIT',
    enabled: 0,
    updatedAt: '2026-11-26T11:48:00',
  },
]

export const EVENTS: FixtureEvent[] = [
  {
    id: 9001, memoryId: 101, sessionId: 8842, sourceAccessible: true, revision: 4, action: 'REVISED',
    note: '按现场复盘补充了发布脚本未校验 -Xmx 的根因，并写入发布前断言。',
    snapshot: {
      symptom: FAULTS[0].symptom,
      rootCause: FAULT_101_ROOT_CAUSE,
      applicability: FAULT_101_APPLICABILITY,
      procedure: FAULT_101_PROCEDURE,
      evidence: FAULT_101_EVIDENCE,
      fixCommand: FAULT_101_FIX,
      verifyCommand: FAULT_101_VERIFY,
    },
    createdAt: '2026-12-05T11:24:00',
  },
  {
    id: 9002, memoryId: 101, sessionId: 8842, sourceAccessible: true, revision: 3, action: 'VERIFIED',
    note: '按只读复查命令核对内存上限与 Full GC 频率，确认经验可复用。',
    snapshot: { verified: 1 },
    createdAt: '2026-12-05T10:58:00',
  },
  {
    id: 9003, memoryId: 101, sessionId: 8842, sourceAccessible: true, revision: 3, action: 'MATCHED',
    note: '同类症状在本次巡检中命中，已引用该经验。',
    snapshot: {},
    createdAt: '2026-12-05T10:41:00',
  },
  {
    id: 9004, memoryId: 101, sessionId: null, sourceAccessible: false, revision: 3, action: 'ENABLED',
    note: '验证通过后自动启用为可复用经验。',
    snapshot: {},
    createdAt: '2026-12-05T10:58:10',
  },
  {
    id: 9005, memoryId: 102, sessionId: 8811, sourceAccessible: true, revision: 2, action: 'REVISED',
    note: '补齐了回放速度与磁盘类型的关系，改为机械盘场景适用。',
    snapshot: {},
    createdAt: '2026-12-03T16:02:00',
  },
  {
    id: 9006, memoryId: 102, sessionId: 8811, sourceAccessible: true, revision: 2, action: 'VERIFIED',
    note: '延迟回落到 0 秒，经验验证通过。',
    snapshot: {},
    createdAt: '2026-12-03T15:52:00',
  },
  {
    id: 9007, memoryId: 103, sessionId: null, sourceAccessible: false, revision: 1, action: 'CREATED',
    note: '人工录入：共享服务与扫描任务争抢磁盘。',
    snapshot: {},
    createdAt: '2026-11-28T09:41:00',
  },
  {
    id: 9008, memoryId: 104, sessionId: 8901, sourceAccessible: true, revision: 1, action: 'CREATED',
    note: '会话复盘生成，待人工复核。',
    snapshot: {},
    createdAt: '2026-12-06T08:15:00',
  },
]

export const REVIEWS = [
  { id: 3001, sessionId: 8901, title: 'Ubuntu 主机容器网络不通', at: '2026-12-06T08:15:00', status: 'PENDING', retryable: true },
  { id: 3002, sessionId: 8842, title: '商城首页 502 排查与恢复', at: '2026-12-05T10:40:00', status: 'RECORDED', retryable: false },
  { id: 3003, sessionId: 8811, title: '主从复制延迟排查', at: '2026-12-03T15:05:00', status: 'RECORDED', retryable: false },
  { id: 3004, sessionId: 8790, title: '磁盘 inode 使用率巡检', at: '2026-11-29T03:20:00', status: 'NO_EVIDENCE', retryable: true },
]
