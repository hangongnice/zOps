import { chromium } from 'playwright-core'
import assert from 'node:assert/strict'
import { mkdirSync, readFileSync } from 'node:fs'
const chrome = process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
const browser = await chromium.launch({ executablePath: chrome, headless: true })
const errors = [],
  tide = process.env.TEST_SKIN === 'tide',
  shots = tide ? 'outputs/preview-tide' : 'outputs/preview'
mkdirSync(shots, { recursive: true })
async function run(width, height, night, full = false) {
  const page = await browser.newPage({
    viewport: { width, height },
    isMobile: true,
    hasTouch: true,
    colorScheme: night ? 'dark' : 'light',
    reducedMotion: 'reduce'
  })
  page.setDefaultTimeout(3500)
  page.on('pageerror', (e) => errors.push(String(e)))
  const now = Date.now(),
    time = (min = 0) => new Date(now - min * 60000).toISOString()
  const hosts = ['api-gz-01', 'db-gz-02', 'cache-gz-01', 'worker-sz-03', 'web-gz-02', 'job-sz-03'].map(
    (name, i) => ({
      hostId: i + 1,
      name,
      address: '192.0.2.' + (10 + i),
      osDesc: 'Linux',
      status: i === 2 ? 'offline' : i === 3 ? 'unknown' : 'online',
      stale: i === 3,
      collectedAt: time(1),
      openAlerts: i === 0 ? 1 : 0,
      cpu: 32 - i * 3,
      mem: 61 + i * 2,
      disk: i ? 48 - i * 2 : 92.4
    })
  )
  const alert = {
    id: 241,
    hostId: 1,
    hostName: hosts[0].name,
    ruleName: '磁盘使用率过高',
    status: 'open',
    metric: 'disk',
    canOperate: true,
    level: 'critical',
    threshold: 85,
    value: 92.4,
    fireCount: 4,
    firstAt: time(12),
    lastAt: time(),
    diagnosis: { status: 'COMPLETED', sessionId: 11, summary: '访问日志持续增长' }
  }
  const app = {
    id: 309,
    teamId: 7,
    applicantId: 9,
    applicant: '陈工',
    hostId: 1,
    hostName: hosts[0].name,
    status: 'PENDING',
    command: 'example-operation',
    risk: 'HIGH',
    reason: '演练申请',
    createdAt: time(5),
    expiresAt: new Date(now + 600000).toISOString()
  }
  const session = {
    id: 11,
    title: '网关磁盘增长排查',
    hostId: 1,
    taskMode: 'DIAGNOSE',
    running: false,
    updatedAt: time(2),
    modelUsed: 'DeepSeek-V4',
    collabMode: 'SOLO',
    messages: [
      { role: 'user', content: '为什么磁盘使用率一直上涨？' },
      { role: 'assistant', content: '**访问日志增长**是当前最明显的变化。建议先检查轮转记录。' }
    ],
    events: [
      {
        id: 80,
        type: 'ToolCall',
        data: {
          callId: 'c1',
          toolName: 'exec_command',
          command: 'df -h',
          readOnly: true,
          purpose: '查看磁盘使用率'
        }
      },
      {
        id: 81,
        type: 'ToolResult',
        data: {
          callId: 'c1',
          ok: true,
          exitCode: 0,
          durationMs: 125,
          stdout: '/dev/vda1  40G  37G   3G   92%  /'
        }
      },
      {
        id: 82,
        type: 'Report',
        data: {
          reportId: 82,
          severity: 'high',
          rootCause: '访问日志占用了大部分新增空间',
          evidence: '访问日志增加 7.8 GB',
          recommend: '核对日志轮转记录和业务流量'
        }
      }
    ]
  }
  const handoff = {
    id: 611,
    hostId: 1,
    hostName: hosts[0].name,
    teamId: 7,
    senderId: 2,
    recipientId: 9,
    status: 'PENDING',
    senderName: '李工',
    recipientName: '陈工',
    nextStep: '核对采样',
    evidence: [],
    createdAt: time()
  }
  const uploadId = '55555555-6666-7777-8888-999999999999'
  let stage = '',
    chunks = [],
    moved = false
  let plan = null,
    runs = 0
  let addedHost
  let hostWrites = 0,
    locks = 0,
    controls = 0,
    held = true
  const h1 = {
    id: 1,
    name: hosts[0].name,
    host: hosts[0].address,
    port: 22,
    username: 'ops',
    authType: 'PASSWORD',
    teamId: 7,
    canManage: true,
    canWriteManaged: true,
    hostKeyFp: 'old',
    specCpu: 4,
    env: '生产'
  }
  let approvals = 0,
    acked = 0,
    marked = false,
    tickets = 0,
    submitted = 0,
    teamMode = true,
    expire = false
  const proc = {
    pid: 423,
    ppid: 1,
    command: 'worker-web',
    user: 'ops',
    state: 'S',
    elapsedSeconds: 700,
    cpuPct: 32.5,
    memPct: 12,
    rssKb: 3328,
    bootId: '12345678-1234-1234-1234-123456781234',
    startTicks: '78888'
  }
  let groups = [],
    signals = 0
  let folder = '',
    trashedFile = null
  let task,
    runCount = 0,
    exec = 0,
    script = {
      id: 13,
      name: '查看运行时长',
      script: 'uptime',
      isSystem: true,
      canEdit: false,
      createdBy: 'system'
    }
  const record = { id: 'run-1', state: 'UNKNOWN', trigger: 'MANUAL', startedAt: time(), result: '等待确认' }
  let createBody,
    chatBody,
    streamComplete = false
  const reqs = [],
    events = []
  await page.route('**/*', async (r) => {
    const req = r.request(),
      u = new URL(req.url())
    if (u.origin === 'https://app.test') {
      const path = u.pathname === '/' ? 'index.html' : u.pathname.slice(1)
      return r.fulfill({
        body: readFileSync('dist/' + path),
        contentType: path.endsWith('.svg')
          ? 'image/svg+xml'
          : path.endsWith('.webp')
            ? 'image/webp'
            : path.endsWith('js')
              ? 'application/javascript'
              : path.endsWith('html')
                ? 'text/html'
                : 'text/css'
      })
    }
    const headers = {
      'access-control-allow-origin': 'https://app.test',
      'access-control-allow-methods': 'GET,POST,OPTIONS,DELETE,PUT',
      'access-control-allow-headers': 'authorization,content-type,idempotency-key'
    }
    if (req.method() === 'OPTIONS') return r.fulfill({ headers, status: 204 })
    if (u.host !== 'ops.example.org' || !u.pathname.startsWith(teamMode ? '/team-edition/api/' : '/api/'))
      errors.push('invalid endpoint ' + u.pathname)
    const p = u.pathname.split('/api')[1],
      body = req.headers()['content-type'] === 'application/octet-stream' ? null : req.postDataJSON()
    reqs.push(p)
    if (p !== '/auth/token' && !p.endsWith('/stream') && req.headers().authorization !== 'Bearer test-only')
      errors.push('invalid auth: ' + p)
    const ok = (data, code = 0) =>
      r.fulfill({ json: { code, message: code ? '登录已失效' : '', data }, headers })
    if (expire) return ok(null, 401)
    switch (p) {
      case '/scripts':
        return ok([script])
      case '/scripts/13':
        return ok(script)
      case '/hosts/1/scripts/13/run':
        exec++
        return ok({ success: true, exitCode: 0, stdout: 'runtime OK', runAt: time(), durationMs: 90 })
      case '/schedules':
        if (req.method() === 'GET') return ok(task ? [task] : [])
        task = { id: 5, ...body, createdBy: 'test' }
        return ok(task)
      case '/schedules/5':
        if (req.method() === 'DELETE') {
          task = undefined
          return ok(null)
        }
        task = { ...task, ...body }
        return ok(task)
      case '/schedules/5/run':
        runCount++
        return ok({ success: false, uncertain: true, runAt: time(), result: '等待确认' })
      case '/schedules/runs':
        return ok([{ taskId: 5, taskName: task.name, currentHostId: 1, run: record }])
      case '/schedules/5/runs':
        return ok([record])
      case '/collaboration/locks/SCHEDULE/5':
        return ok(null)
      case '/k8s/clusters':
        return ok([
          {
            id: 11,
            name: '华南测试集群',
            namespaces: ['prod', 'limited'],
            canViewNodes: false,
            logsEnabled: true
          }
        ])
      case '/k8s/clusters/11/permissions':
        return ok([
          { namespace: 'prod', logsEnabled: true },
          { namespace: 'limited', logsEnabled: false }
        ])
      case '/k8s/clusters/11/resources/pods': {
        const namespace = u.searchParams.get('namespace')
        return ok({
          items: [
            {
              kind: 'Pod',
              metadata: {
                uid: 'unit-' + namespace,
                name: 'api-' + namespace,
                namespace,
                creationTimestamp: time(120)
              },
              spec: { nodeName: 'worker-1', containers: [{ name: 'app' }, { name: 'proxy' }] },
              status: { phase: 'Running', containerStatuses: [{ name: 'app', ready: true, restartCount: 0 }] }
            }
          ]
        })
      }
      case '/k8s/clusters/11/resources/deployments':
        return ok({
          items: [
            {
              kind: 'Deployment',
              metadata: { name: 'gateway-rollout', namespace: 'limited', uid: 'dep1' },
              spec: { replicas: 3 },
              status: { readyReplicas: 2 }
            }
          ]
        })
      case '/k8s/clusters/11/logs':
        if (u.searchParams.get('uid') !== 'unit-prod' || u.searchParams.get('namespace') !== 'prod')
          errors.push('wrong namespace')
        return ok({
          sampledAt: time(),
          text: '日志内容 ' + u.searchParams.get('container') + ' ' + u.searchParams.get('previous')
        })
      case '/hosts/1/websites':
        return ok({
          hostId: 1,
          nginxInstalled: true,
          nginxRunning: true,
          nginxVersion: '1.25',
          sites: [
            {
              name: 'portal',
              enabled: true,
              ssl: true,
              port: 443,
              type: 'static',
              domains: ['portal.example.org'],
              rootPath: '/srv/www'
            }
          ]
        })
      case '/hosts/1/websites/portal/logs':
        return ok({ error: ['upstream timeout'], access: ['GET / 200'] })
      case '/hosts/1/websites/portal/certificate':
        return ok({ subject: 'portal.example.org', issuer: 'Example CA', notAfter: '2027-05-30' })
      case '/hosts/1/vms':
        return ok({
          hostId: 1,
          env: { available: true, service: 'libvirt' },
          items: [{ name: 'worker01', uuid: 'vm-123', memoryKb: 4194304, vcpus: 4, state: 'running' }]
        })
      case '/hosts/1/vms/worker01':
        return ok({
          item: { uuid: 'vm-123', name: 'worker01' },
          disks: [{ target: 'vda', source: '/data/vm/worker01.qcow2' }],
          nics: [{ iface: 'eth0', mac: 'aa:00:bb:00:cc:00', source: 'br0' }],
          arch: 'x86_64',
          machine: 'q35'
        })
      case '/hosts/1/database-services':
        return ok({
          warnings: [],
          services: [
            {
              name: 'orders',
              engine: 'mysql',
              source: 'docker',
              status: 'running',
              port: 3306,
              version: '8.0'
            }
          ]
        })
      case '/hosts/1/database-ops/overview':
        if (body.target.name !== 'orders' || body.target.source !== 'docker') errors.push('db target changed')
        return ok({
          connected: true,
          version: '8.0',
          databases: [{ name: 'orders_history', tables: 17, size: '800 MB' }]
        })
      case '/hosts/1/database-ops/load':
        return ok({ connections: 33, active: 7, opsPerSec: 153, sampledAt: time(), uptimeSeconds: 36000 })
      case '/releases':
        if (u.searchParams.get('hostId') !== '1') errors.push('bad release host')
        return ok({
          projects: [{ id: 'p1', name: 'Portal', kind: 'JAR' }],
          targets: [
            { id: 'tg1', hostId: 1, projectId: 'p1', name: '网关应用', port: 8443 },
            { id: 'tg2', hostId: 2, projectId: 'p2', name: '其他主机' }
          ],
          packages: [
            { id: 'b1', projectId: 'p1', filename: 'portal.jar', version: 'v1.4.0' },
            { id: 'b2', projectId: 'p2', filename: 'hidden.jar' }
          ],
          runs: [
            {
              id: 'a1',
              targetId: 'tg1',
              packageId: 'b1',
              actor: '陈工',
              status: 'SUCCESS',
              startedMs: now,
              stage: '完成',
              detail: '已完成健康检查'
            },
            {
              id: 'a2',
              targetId: 'tg2',
              packageId: 'b2',
              actor: '其他主机',
              status: 'FAILED',
              startedMs: now
            }
          ]
        })
      case '/hosts/1/processes':
        return ok({ hostId: 1, total: 1, loadAverage: '1.24', items: [proc] })
      case '/hosts/1/processes/423/kill':
        if (
          u.searchParams.get('force') !== 'false' ||
          u.searchParams.get('startTicks') !== proc.startTicks ||
          u.searchParams.get('bootId') !== proc.bootId
        )
          errors.push('process mismatch')
        signals++
        return ok(null)
      case '/hosts/1/disks':
        return ok({
          hostId: 1,
          partitions: [
            {
              filesystem: '/dev/vda1',
              mountedOn: '/',
              fsType: 'ext4',
              size: '40G',
              used: '37G',
              avail: '3G',
              usePercent: 92.4
            }
          ],
          devices: [{ name: 'vda', type: 'disk', size: '40G' }]
        })
      case '/hosts/1/host-logs/parsed':
        return ok({
          items: [
            {
              time: '12:23',
              priority: 'warning',
              priorityLabel: '警告',
              priorityTone: 'warning',
              service: 'nginx',
              message: '磁盘空间不足',
              raw: 'sample log'
            }
          ],
          services: ['nginx']
        })
      case '/hosts/1/firewall/rules':
        return ok({
          engine: 'iptables',
          available: true,
          policy: 'DROP',
          rules: [{ protocol: 'tcp', port: '443', source: 'any', action: 'ACCEPT' }],
          forwards: []
        })
      case '/hosts/1/ssh':
        return ok({
          active: 'active',
          enabled: 'enabled',
          config: [{ key: 'Port', value: '22' }],
          loginUsers: ['qa-session']
        })
      case '/collaboration/locks/GROUP/55':
        return ok(null)
      case '/host-groups':
        if (req.method() === 'GET') return ok(groups)
        groups = [{ id: 55, ...body, hosts: [{ id: 1, name: 'api-gz-01', host: '192.0.2.10', port: 22 }] }]
        return ok(groups[0])
      case '/host-groups/55':
        if (req.method() === 'PUT') groups[0] = { ...groups[0], ...body }
        else groups = []
        return ok(groups[0] || null)
      case '/auth/token':
        return ok({ token: 'test-only' })
      case '/users/me':
        return ok({ id: 2, username: 'test', nickname: '值班人员', admin: false })
      case '/system/mode':
        return ok({ mode: teamMode ? 'enterprise' : 'personal' })
      case '/teams/my':
        return ok([{ id: 7, name: '平台组', myRole: 'ADMIN' }])
      case '/teams/7/approvals/pending-count':
        return ok({ count: 1 })
      case '/agent/sessions/today-count':
        return ok(6)
      case '/alerts/overview':
        return ok(alert.status === 'resolved' ? [] : [alert])
      case '/monitor/live':
        return ok({end:time(), samples: Array.from({length:31},(_,i)=>({
          hostId:1, at:time(5-i/6),cpu:14+Math.sin(i)*7,mem:47+i/7,disk:56
        }))})
      case '/monitor/trend':
        return ok({end:time(),points:[{at:time(12),hosts:1,cpu:16,mem:23,disk:54},{at:time(),hosts:1,cpu:12,mem:25,disk:54}]})
      case '/monitor/summary':
        return ok({ total: 6, online: 4, offline: 1, unknown: 1, openAlerts: 1, hosts })
      case '/hosts':
        if (req.method() === 'POST') {
          hostWrites++
          addedHost = { ...body, password: undefined, id: 8, canManage: full }
          return ok(addedHost)
        }
        return ok(
          hosts.map((h) =>
            h.hostId === 1 ? h1 : { id: h.hostId, name: h.name, env: h.hostId < 4 ? '生产' : '预发' }
          )
        )
      case '/hosts/8':
        if (req.method() === 'PUT') addedHost.host = body.host
        return ok(addedHost)
      case '/hosts/8/fingerprint':
        return ok({ ok: true, hostKeyFp: 'fixture-' + addedHost.host, hostKeyType: 'ssh-ed25519' })
      case '/collaboration/locks/HOST/8':
        return ok(null)
      case '/hosts/1':
        if (req.method() === 'PUT') {
          if (
            body.teamId !== 7 ||
            body.specCpu !== 4 ||
            'password' in body ||
            'hostKeyFp' in body ||
            'canManage' in body
          )
            errors.push('invalid update')
          hostWrites++
          h1.note = body.note
        }
        if (req.method() === 'DELETE') {
          hostWrites++
          return ok(null)
        }
        return ok(h1)
      case '/collaboration/locks/HOST/1':
        return ok(held ? { username: '同事' } : null)
      case '/collaboration/locks':
        locks += req.method() === 'POST' ? 1 : -1
        return ok({ success: true })
      case '/hosts/1/containers/abcdef12/restart':
        controls++
        return ok('ok')
      case '/alerts':
        return ok(u.searchParams.get('status') === alert.status ? [alert] : [])
      case '/alerts/stats':
        return ok({ open: +(alert.status === 'open'), ack: +(alert.status === 'ack') })
      case '/alerts/host/1':
        return ok([alert])
      case '/alerts/241/resolve':
        alert.status = 'resolved'
        alert.resolvedAt = time()
        return ok(alert)
      case '/alerts/241/ack':
        acked++
        alert.status = 'ack'
        alert.ackBy = '李工'
        return ok(alert)
      case '/hosts/1/metrics':
        return ok({
          hostId: 1,
          points: Array.from({ length: 61 }, (_, i) => ({
            t: time(60 - i),
            cpu: 20 + (i % 12),
            mem: 40 + i / 3,
            disk: 50 + i * 0.7 + Math.sin(i * 0.7) * 2
          }))
        })
      case '/notifications/ticket':
        return ok({ ticket: 'notice-test' })
      case '/notifications/unread-count':
        return ok({ count: marked ? 0 : 1 })
      case '/notifications/my':
        return ok([{ id: 3, title: '每日巡检完成', content: '演示通知', read: marked, createdAt: time() }])
      case '/notifications/mark-read':
        marked = true
        return ok(null)
      case '/workspaces':
        return ok([{ id: 3, name: '值班记录' }])
      case '/agent/panel/roles':
        return ok([
          {
            key: 'linux',
            name: 'Linux 专家',
            description: '系统资源与服务排查',
            taskMode: 'DIAGNOSE',
            color: '#3867ee'
          },
          {
            key: 'database',
            name: '数据库专家',
            description: '数据库故障与恢复',
            taskMode: 'DIAGNOSE',
            color: '#19837e'
          }
        ])
      case '/llm/my/clear-key':
        assert.equal(u.searchParams.get('provider'), 'deepseek')
        return r.fulfill({ json: { code: 409, message: '当前模型厂商已变更，请刷新后重新确认' }, headers })
      case '/llm/my/test':
        return ok({ok:true,durationMs:87})
      case '/llm/my':
        return ok({
          providers:[{id:'deepseek',displayName:'DeepSeek',usable:true},{id:'grok',displayName:'Grok',usable:true},{id:'custom',displayName:'自定义',usable:false}],
          savedByUser:{provider:'deepseek',saved:{deepseek:{hasKey:true,maskedKey:'key****',model:body?.model || 'DeepSeek-V4'}}},
          provider: 'deepseek',
          model: body?.model || 'DeepSeek-V4',
          hasKey: true,
          webSearchSupported: true,
          webSearchMasterEnabled: true,
          webSearchEnabled: true
        })
      case '/llm/my/models':
        return ok({ ok: true, models: ['DeepSeek-V4', 'Test-model', ...Array.from({length:93},(_,i)=>'other-'+i)] })
      case '/llm/my/web-search':
        return ok({
          provider: 'deepseek',
          model: 'DeepSeek-V4',
          hasKey: true,
          webSearchSupported: true,
          webSearchMasterEnabled: true,
          webSearchEnabled: body.enabled
        })
      case '/releases/ai/draft':
        return ok({ targetId: 'tg1', packageId: 'b1', timing: 'NOW', reason: '发布前核对' })
      case '/agent/enhance':
        return ok({ text: '润色后的问题' })
      case '/attachments':
        return ok({ items: [{ id: 129, fileName: 'gateway.log', size: 400, parseStatus: 'OK' }] })
      case '/agent/sessions':
        if (req.method() === 'GET') return ok([session])
        createBody = body
        return ok({ ...session, ...body, id: 12 })
      case '/agent/sessions/11':
        return ok(session)
      case '/agent/sessions/12':
        return ok({
          ...session,
          id: 12,
          ...createBody,
          title: '新增会话',
          running: !!process.env.AI_ONLY && !streamComplete,
          events: [],
          messages: [
            { role: 'user', content: chatBody?.message || '磁盘占用' },
            ...(streamComplete ? [{ role: 'assistant', content: '已完成实际状态回查' }] : [])
          ]
        })
      case '/agent/sessions/12/chat':
        chatBody = body
        return ok({ accepted: true, sessionId: 12 })
      case '/agent/sessions/12/pending-approval':
        return ok(null)
      case '/agent/sessions/12/stream-ticket':
        return ok({ ticket: 'only-once' })
      case '/agent/sessions/12/stream':
        if (u.searchParams.get('ticket') !== 'only-once' || req.headers().authorization)
          errors.push('SSE auth')
        streamComplete = true
        return r.fulfill({
          headers,
          contentType: 'text/event-stream',
          body: 'id:1\nevent:AssistantText\ndata:{"text":"进展已到达"}\n\nid:2\nevent:Final\ndata:{"text":"结束"}\n\nevent:ReplayEnd\ndata:{}\n\n'
        })
      case '/team-handoffs/options':
        return ok({
          teamId: 7,
          hostId: 1,
          hostName: 'api-gz-01',
          recipients: [{ id: 9, username: '陈工' }],
          evidence: [
            { callId: 'c1', command: '磁盘占用变化', stdout: '7.8 GB' },
            { callId: 'c2', command: '日志记录', stdout: '8 GB' }
          ]
        })
      case '/team-handoffs':
        submitted++
        if (body.evidenceCallIds.join() !== 'c1' || body.recipientId !== 9) errors.push('wrong evidence')
        return ok(handoff)
      case '/team-handoffs/team/7':
        return ok([handoff])
      case '/team-handoffs/611':
        return ok(handoff)
      case '/teams/7/approvals':
        return ok([app])
      case '/teams/7/approvals/309/approve':
        approvals++
        app.status = 'UNKNOWN'
        return r.abort('failed')
      case '/audits':
        return ok({
          total: 1,
          items: [
            {
              id: 9,
              operator: '李工',
              command: 'example-operation',
              allowed: true,
              exitCode: -1,
              createdAt: time()
            }
          ]
        })
      case '/audits/9':
        return ok({
          id: 9,
          hostId: 1,
          operator: '李工',
          command: 'example-operation',
          allowed: true,
          exitCode: -1,
          createdAt: time()
        })
      case '/upload/init':
        stage = body.remotePath
        if (!stage.startsWith('/.zops-') || body.contentHash.length !== 64 || body.fileName !== 'new.txt')
          errors.push('invalid upload')
        return ok({ uploadId, totalChunks: 2, chunkSize: 3, received: [] })
      case '/upload/' + uploadId + '/chunk/0':
      case '/upload/' + uploadId + '/chunk/1':
        chunks.push(req.postDataBuffer().toString())
        return ok(null)
      case '/upload/' + uploadId + '/complete':
        return ok({ path: stage })
      case '/ops/files/move':
        if (
          u.searchParams.get('overwrite') !== 'false' ||
          u.searchParams.get('from') !== stage ||
          u.searchParams.get('to') !== '/new.txt'
        )
          errors.push('unsafe transfer')
        moved = true
        return ok({ path: '/new.txt' })
      case '/ops/files/download/prepare':
        return ok({ downloadId: uploadId, status: 'READY', size: 5 })
      case '/ops/files/download/' + uploadId:
        return r.fulfill({ headers, contentType: 'application/octet-stream', body: 'hello' })
      case '/ops/files/list':
        return ok([
          { name: 'access.log', dir: false, size: 128, perms: 'r--' },
          ...(folder ? [{ name: folder, dir: true, mtime: 33, size: 8 }] : [])
        ])
      case '/ops/files/mkdir':
        folder = u.searchParams.get('path').slice(1)
        return ok({ path: '/' + folder })
      case '/ops/files/rename':
        if (u.searchParams.get('from') !== '/' + folder) errors.push('source mismatch')
        folder = u.searchParams.get('to').slice(1)
        return ok({ path: '/' + folder })
      case '/ops/files':
        if (
          req.method() !== 'DELETE' ||
          u.searchParams.get('permanent') !== 'false' ||
          u.searchParams.get('path') !== '/' + folder
        )
          errors.push('unexpected deletion')
        trashedFile = {
          token: 'file-1',
          name: folder,
          origin: '/' + folder,
          deletedAt: Math.floor(now / 1000),
          size: 8
        }
        folder = ''
        return ok({ path: trashedFile.origin, trashed: true })
      case '/ops/files/trash':
        return ok(trashedFile ? [trashedFile] : [])
      case '/ops/files/trash/restore':
        if (u.searchParams.get('token') !== trashedFile.token) errors.push('bad restore')
        folder = trashedFile.name
        trashedFile = null
        return ok({ restored: '/' + folder })
      case '/ops/files/preview':
        return ok({ text: '日志预览验证', binary: false, bytes: 128 })
      case '/inspections/policies':
        if (req.method() === 'POST') {
          if (!req.headers()['idempotency-key'] || body.enabled !== 0 || body.hostIds !== '1')
            errors.push('bad plan')
          plan = { id: 88, createdBy: 'test', ...body }
          return ok(plan)
        }
        return ok(plan ? [plan] : [])
      case '/inspections/policies/88':
        if (req.method() === 'PUT') plan = { ...plan, ...body }
        else plan = null
        return ok(plan)
      case '/inspections/policies/88/run':
        runs++
        return ok({ ok: true, acceptedAt: Date.now() })
      case '/inspections/runs':
        return ok([])
      case '/collaboration/locks/INSPECTION/88':
        return ok(null)
      case '/inspections/latest':
        return ok([{ id: 44, status: 'NORMAL', startedAt: time(), summary: '巡检完成', hostId: 1 }])
      case '/hosts/1/containers':
        return ok({
          available: true,
          containers: [{ id: 'abcdef12', name: 'gateway', state: 'running', status: 'Up', image: 'app' }]
        })
      case '/hosts/1/containers/abcdef12/logs':
        return ok({ text: '服务运行中' })
      case '/ops/terminal/ticket':
        tickets++
        return ok({ ticket: 'demo' + tickets, mode: 'interactive', allowInteractive: true })
      case '/auth/logout':
        return ok(null)
      default:
        errors.push('unexpected ' + p)
        return ok(null, 404)
    }
  })
  let notice
  await page.routeWebSocket('**/ws/notifications?*', (ws) => {
    notice = ws
  })
  let sock
  await page.routeWebSocket('**/ws/terminal?*', (ws) => {
    sock = ws
    const sessionNo = tickets
    const push = (m) => ws.send(JSON.stringify(m))
    ws.onMessage((raw) => {
      const m = JSON.parse(raw)
      events.push({ ...m, sessionNo })
      if (m.type === 'input' && m.data === 'x')
        push({ type: 'confirm', command: 'sample', reason: '确认测试' })
      if (m.type === 'input' && m.data !== 'x') push({ type: 'output', data: m.data })
    })
    push({
      type: 'ready',
      mode: tickets === 1 ? 'guarded' : 'interactive',
      recording: 'active',
      hostName: tickets === 4 ? 'db-gz-02' : 'api-gz-01'
    })
    push({ type: 'output', data: 'zOps terminal\r\n$ ' })
  })
  const click = async (t) =>
    page
      .getByRole('button', { name: t, exact: typeof t === 'string' })
      .first()
      .click()
  const check = async (t) => page.getByText(t, { exact: false }).first().waitFor({ state: 'visible' })
  let count = 0
  const shot = async (name) => {
    const fail = await page.evaluate(() =>
      Array.from(document.querySelectorAll('#phone,.bar,main,#bottom,.card,.row,.grid'))
        .filter((x) => x.scrollWidth - x.clientWidth > 2)
        .map((x) => x.className + ':' + (x.scrollWidth - x.clientWidth))
    )
    if (fail.length) errors.push([width, name, fail])
    count++
    if (full) await page.screenshot({ path: shots + '/' + name + '.png' })
  }
  const input = async () => {
    await page.getByLabel('服务地址').fill('https://ops.example.org')
    await page.getByLabel('账号').fill('test')
    await page.getByLabel('密码').fill('demo-only')
  }
  const back = () => click('返回')
  try {
    if (tide) {
      await page.addInitScript((night) => {
        localStorage.setItem('v2.skin', 'tide')
        localStorage.setItem('v2.theme.tide', night ? 'dark' : 'light')
      }, night)
    }
    await page.goto('https://app.test')
    if (process.env.SKINS_ONLY && !tide) {
      await page.evaluate(() => localStorage.setItem('v2.skin', 'azure'))
      await page.reload()
    }
    await click('团队版')
    await input()
    await shot('login')
    const pick = async (name) => {
      await click(/界面皮肤/)
      await click(name)
      assert.equal(await page.locator('dialog[open]').count(), 0)
    }
    const appearance = async (skin, dark) => {
      assert.equal(await page.locator('html').getAttribute('data-skin'), skin)
      assert.equal(await page.locator('#phone.night').count(), Number(dark))
      const art = await page
        .locator('.login-hero,.overview-hero')
        .evaluate((el) => getComputedStyle(el, '::before').backgroundImage)
      assert(art.includes(skin === 'tide' ? 'coast' : 'ridge'), art)
      await page.evaluate(
        async (src) => {
          const img = new Image()
          img.src = src
          await img.decode()
        },
        art.slice(5, -2)
      )
    }
    await appearance(tide ? 'tide' : 'prism', night)
    if (process.env.SKINS_ONLY) {
      await click(/界面皮肤/)
      assert.deepEqual(await page.locator('.skin-sheet[open] .skin-option').evaluateAll(els => els.map(e => e.getAttribute('aria-label'))), ['棱镜','潮汐'])
      await shot('skin-picker')
      await page.keyboard.press('Escape')
      await pick('潮汐')
      await appearance('tide', false)
      assert.equal(await page.getByLabel('账号').inputValue(), 'test')
      assert.equal(await page.getByLabel('密码').inputValue(), 'demo-only')
      await shot('login-tide')
      await click('切换明暗')
      await appearance('tide', true)
      await shot('login-tide-dark')
      await page.reload()
      await appearance('tide', true)
      await pick('棱镜')
      await appearance('prism', night)
      await click('切换明暗')
      await page.reload()
      await appearance('prism', !night)
      await click('切换明暗')
      await click('团队版')
      await input()
    }
    await click('登录')
    await check('磁盘使用率过高')
    await check('网关磁盘增长排查')
    await page.locator('.spark').waitFor()
    await shot('home')
    if (process.env.SKINS_ONLY) {
      await click('切换明暗')
      await shot('home-prism-inverted')
      await pick('潮汐')
      await appearance('tide', true)
      await shot('home-tide-dark')
      await click('切换明暗')
      await shot('home-tide')
      assert.equal(await page.locator('.fleet-trend').count(), 0)
      await click('资源趋势与主机排名')
      await page.locator('.fleet-trend polyline').first().waitFor()
      await check('各项占用最高的主机')
      await click('6 小时')
      await page.locator('.fleet-trend polyline').first().waitFor()
      await click('资源趋势与主机排名')
      assert.equal(await page.locator('.fleet-trend').count(), 0)
      await click('工具')
      await pick('棱镜')
      await click('值班')
      await appearance('prism', !night)
      await check('磁盘使用率过高')
      console.log(width, 'skin checks passed')
      return
    }
    if (process.env.AI_ONLY) {
      held = false
      const confirm = () => page.locator('dialog[aria-labelledby="qtitle"] button').last().click()
      const close = () => page.getByLabel('关闭面板').click()
      await click('AI 排查')
      await check('常用运维任务')
      await page.waitForTimeout(390)
      await page.screenshot({ path: shots + '/ai-' + width + '.png' })
      const checkLayout = () =>
        page.evaluate(() =>
          [
            ...document.querySelectorAll(
              'main,.ai-page,.ask-box,.chat-flow,.small-buttons,.ai-section,.section-heading'
            )
          ]
            .filter((el) => el.scrollWidth > el.clientWidth + 2)
            .map((el) => el.className)
        )
      assert.deepEqual(await checkLayout(), [])
      await click('AI 编排项目上线')
      await page.getByLabel('发布项目').selectOption('p1')
      await page.getByLabel('上线要求').fill('仅生成计划')
      await click('AI 生成草稿')
      await confirm()
      await check('发布前核对')
      await close()
      await click('模型设置')
      await click('清除已存密钥')
      await check('清除 DeepSeek 密钥？')
      await confirm()
      await check('当前模型厂商已变更')
      const vendor=page.getByLabel('模型厂商')
      await vendor.selectOption('grok')
      await page.getByLabel('个人 API Key').fill('fixture-key')
      await vendor.selectOption('deepseek')
      assert.equal(await page.getByLabel('个人 API Key').inputValue(),'')
      await click('测试连接')
      await confirm()
      await check('测试通过')
      await click('获取可用模型')
      await check('Test-model')
      assert.equal(await page.locator('.model-results button').count(),95)
      await page.getByLabel('搜索模型').fill('TEST-model')
      assert.equal(await page.locator('.model-results button').count(),1)
      await click('Test-model')
      await click('保存配置')
      await confirm()
      await click('完成')
      await check('Test-model')
      await click('智能搜索')
      await click('关闭智能搜索')
      await confirm()
      await click('历史会话')
      await page.locator('dialog .session-row').first().click()
      await check('最新排查报告')
      await page.waitForTimeout(220)
      await page.screenshot({ path: shots + '/chat-' + width + '.png' })
      assert.deepEqual(await checkLayout(), [])
      await page.setViewportSize({ width, height: 370 })
      await page.getByLabel('排查问题').focus()
      await page.waitForTimeout(120)
      const box = await page.getByRole('button', { name: '发送问题', exact: true }).boundingBox()
      assert(box.y + box.height <= 370 && box.x >= 0)
      await page.setViewportSize({ width, height })
      await click('更多会话操作')
      await click('导出摘要')
      const download = page.waitForEvent('download')
      await confirm()
      assert(readFileSync(await (await download).path(), 'utf8').includes('访问日志增加'))
      await page.locator('.tool-step summary').first().click()
      await check('df -h')
      await page.locator('summary').filter({ hasText: '查看证据' }).click()
      await check('访问日志增加')
      await back()
      await click('全部场景')
      await check('资源配置')
      await click(/服务部署/)
      await page.locator('dialog[aria-labelledby="qtitle"] button').first().click()
      assert.equal(await page.getByLabel('排查问题').inputValue(), '')
      await click(/服务部署/)
      await confirm()
      await check('授权部署模式')
      await page.getByLabel('排查问题').press('Enter')
      await check('提交授权部署任务？')
      await page.locator('dialog[aria-labelledby="qtitle"] button').first().click()
      assert(!createBody)
      await click(/故障排查/)
      assert.match(await page.getByLabel('排查问题').inputValue(), /故障现象/)
      await click('润色问题描述')
      await confirm()
      await click('撤销润色')
      assert.match(await page.getByLabel('排查问题').inputValue(), /故障现象/)
      await click('选择主机开始排查')
      await page.locator('dialog .pick-row').filter({ hasText: 'api-gz-01' }).click()
      await click('选择专家')
      await page.locator('.expert-badge svg').first().waitFor()
      assert(
        await page
          .locator('.expert-badge svg')
          .evaluateAll((icons) => icons.every((i) => getComputedStyle(i).stroke !== 'none'))
      )
      await click(/Linux 专家/)
      await click('思考强度')
      await click('高')
      await click('完成')
      await click('添加附件')
      await click(/gateway.log/)
      await click('未分组')
      await click(/值班记录/)
      await page.getByLabel('排查问题').fill('磁盘占用')
      await page.waitForTimeout(200)
      await page.screenshot({ path: shots + '/draft-' + width + '.png' })
      assert(!createBody)
      assert.deepEqual(await checkLayout(), [])
      await page.getByLabel('排查问题').press('Enter')
      await check('新增会话')
      await check('已完成实际状态回查')
      assert.equal(createBody.taskMode, 'DIAGNOSE')
      assert.equal(createBody.collabMode, 'PANEL')
      assert.equal(createBody.workspaceId, 3)
      assert.deepEqual(chatBody.expertKeys, ['linux'])
      assert.equal(chatBody.thinkingLevel, 'high')
      assert.deepEqual(chatBody.attachmentIds, [129])
      const sends = () => reqs.filter((p) => p.endsWith('/chat')).length
      assert.equal(sends(), 1)
      const question = page.getByLabel('排查问题')
      assert.equal(await question.getAttribute('enterkeyhint'), 'send')
      assert(await question.evaluate((el) => document.activeElement === el))
      await question.fill('选词')
      await question.dispatchEvent('compositionstart')
      await question.dispatchEvent('keydown', { key: 'Enter', keyCode: 229, isComposing: true })
      await question.evaluate((el) =>
        el.dispatchEvent(
          new InputEvent('beforeinput', {
            inputType: 'insertLineBreak',
            isComposing: true,
            cancelable: true,
            bubbles: true
          })
        )
      )
      await question.dispatchEvent('compositionend')
      await question.press('Shift+Enter')
      assert.equal(await question.inputValue(), '选词\n')
      await question.fill('   ')
      await question.press('Enter')
      await page.waitForTimeout(80)
      assert.equal(sends(), 1)
      await question.fill('你是谁')
      await question.evaluate((el) => el.addEventListener('blur', () => (el.dataset.lostFocus = '1')))
      assert.equal(
        await question.evaluate((el) =>
          el.dispatchEvent(
            new InputEvent('beforeinput', { inputType: 'insertLineBreak', cancelable: true, bubbles: true })
          )
        ),
        false
      )
      await page.getByText('你是谁', { exact: true }).first().waitFor()
      await page.waitForTimeout(180)
      assert.equal(chatBody.message, '你是谁')
      assert.equal(await question.getAttribute('data-lost-focus'), null)
      assert.equal(sends(), 2)
      assert.equal(await page.locator('dialog[open]').count(), 0)
      assert(await question.evaluate((el) => document.activeElement === el))
      assert.equal(locks, 0)
      assert.deepEqual(errors, [])
      console.log(
        'AI',
        width,
        await page.evaluate(() => [
          document.querySelectorAll('textarea').length,
          ...[...document.querySelectorAll('main,.ai-page,.ask-box,.chat-flow')].map(
            (x) => x.scrollWidth - x.clientWidth
          )
        ]),
        errors
      )
      return
    }
    const before = reqs.filter((p) => p === '/notifications/unread-count').length
    notice.send(JSON.stringify({ type: 'notification' }))
    await page.waitForTimeout(120)
    assert(reqs.filter((p) => p === '/notifications/unread-count').length > before)
    await click('查看详情')
    await check('确认告警')
    await shot('alert')
    await click('确认告警')
    await click('确认知悉')
    await check('已确认')
    assert.equal(acked, 1)
    await click('手动标记恢复')
    alert.fireCount++
    await click('已核实，标记恢复')
    await check('事件状态或触发记录已变化')
    assert(!reqs.includes('/alerts/241/resolve'))
    await click('手动标记恢复')
    await click('已核实，标记恢复')
    await check('告警记录已标记恢复')
    assert.equal(reqs.filter((v) => v === '/alerts/241/resolve').length, 1)
    await click('查看排查')
    await check('最新排查报告')
    await shot('report')
    await click('发起团队交接')
    await check('随附证据')
    await page.locator('select').selectOption('9')
    await page.locator('[type=checkbox]').first().check()
    await page.locator('textarea').fill('核对采样')
    await shot('handoff')
    await click('核对交接')
    await click('发送交接')
    await check('待接收')
    assert.equal(submitted, 1)
    await back()
    await back()
    await back()
    await check('值班概览')
    await click('主机')
    await check('api-gz-01')
    await shot('hosts')
    await click('新建主机')
    await page.getByLabel('主机名称').fill('db-test')
    await page.getByLabel('IP 或域名').fill('ops.test')
    await page.getByLabel('SSH 用户').fill('ops')
    await page.getByLabel('SSH 密码').fill('test-password')
    await shot('new-host')
    await click('保存主机')
    await click('确认保存')
    if (full) {
      await check('fixture-ops.test')
      await click('取消')
      await page.getByLabel('IP 或域名').fill('corrected.test')
      await page.getByLabel('SSH 密码').fill('new-password')
      await click('保存主机')
      await click('确认保存')
      await check('fixture-corrected.test')
      await click('取消')
      assert.equal(await page.getByLabel('IP 或域名').isEnabled(), true)
      await back()
    } else await check('请联系团队管理员核对 SSH 指纹')
    await check('api-gz-01')
    assert.equal(hostWrites, 1)
    await page.getByRole('searchbox').fill('api-')
    await click(/api-gz-01/)
    await check('主机工具')
    await click('编辑')
    await page.getByLabel('备注').fill('更新备注')
    await click('保存主机')
    await click('确认保存')
    await check('资源由 同事 占用')
    assert.equal(hostWrites, 1)
    held = false
    await click('保存主机')
    await click('确认保存')
    await check('主机工具')
    assert.equal(hostWrites, 2)
    assert.equal(locks, 0)
    await click(/磁盘.*92/)
    await click('24 小时')
    await shot('detail')
    await click('进程管理')
    await check('worker-web')
    await page.locator('summary').first().click()
    await shot('processes')
    await click('请求结束进程')
    await click('取消')
    assert.equal(signals, 0)
    await click('请求结束进程')
    await click('确认结束')
    await check('已发送终止信号')
    assert.equal(signals, 1)
    await back()
    await click('磁盘分区')
    await check('/dev/vda1')
    await shot('disks')
    await back()
    await click('系统日志')
    await check('磁盘空间不足')
    await page.getByLabel('日志级别').selectOption('err')
    await check('没有符合条件')
    await page.getByLabel('日志级别').selectOption('warning')
    await check('磁盘空间不足')
    await shot('logs')
    await back()
    await click('SSH 状态')
    await check('qa-session')
    await back()
    await click('防火墙')
    await check('ACCEPT')
    await back()
    await click('网站管理')
    await click('站点日志')
    await check('upstream timeout')
    await click('访问日志')
    await check('GET / 200')
    await click('证书详情')
    await check('Example CA')
    await shot('sites')
    await back()
    await click('数据库')
    await click('库概览')
    await check('orders_history')
    await click('负载采样')
    await check('33 / 7')
    await shot('database')
    await back()
    await click('虚拟机')
    await click('磁盘与网卡')
    await check('worker01.qcow2')
    await shot('vms')
    await back()
    await click('发布记录')
    await check('网关应用')
    assert.equal(await page.getByText('其他主机', { exact: false }).count(), 0)
    await page.locator('summary').first().click()
    await check('已完成健康检查')
    await shot('releases')
    await click('发布包')
    await check('portal.jar')
    assert.equal(await page.getByText('hidden.jar', { exact: false }).count(), 0)
    await back()
    await click(/容器与日志/)
    await click('重启')
    await click('取消')
    assert.equal(controls, 0)
    await click('重启')
    await click('重启容器')
    await check('已收到操作回执')
    assert.equal(controls, 1)
    assert.equal(locks, 0)
    await shot('containers')
    await click(/gateway/)
    await check('服务运行中')
    await back()
    await back()
    await click(/文件管理/)
    await check('access.log')
    await shot('files')
    await click('新建目录')
    await page.getByLabel('目录名称').fill('数据归档')
    await click('确认新建')
    await page.locator('dialog button').last().click()
    await click('管理 数据归档')
    await page.getByLabel('新名称').fill('历史记录')
    await click('重命名')
    await page.locator('dialog button').last().click()
    await click('管理 历史记录')
    await click('移入回收站')
    await page.locator('dialog button').last().click()
    await page.getByText('移入回收站已完成').waitFor()
    await click('回收站')
    await check('/历史记录')
    await shot('trash')
    await click('还原')
    await page.locator('dialog button').last().click()
    await check('回收站为空')
    await back()
    await check('历史记录')
    assert.equal(folder, '历史记录')
    assert.equal(locks, 0)
    const chooser = page.locator('input[type=file]')
    await chooser.setInputFiles({ name: 'access.log', mimeType: 'text/plain', buffer: Buffer.from('abc') })
    await check('已有同名文件')
    assert.equal(stage, '')
    await chooser.setInputFiles({ name: 'new.txt', mimeType: 'text/plain', buffer: Buffer.from('abcde') })
    await click('开始上传')
    await check('上传完成')
    assert.equal(moved, true)
    assert.equal(chunks.join(''), 'abcde')
    assert.equal(locks, 0)
    await click(/access.log/)
    await check('日志预览验证')
    await click('下载')
    const downloading = page.waitForEvent('download')
    await click('准备下载')
    const file = await downloading
    assert.equal(file.suggestedFilename(), 'access.log')
    assert.equal(readFileSync(await file.path(), 'utf8'), 'hello')
    await back()
    await back()
    await click('终端')
    await check('受控命令')
    await shot('terminal')
    await page.locator('.xterm-helper-textarea').focus()
    await page.keyboard.type('x')
    await check('确认执行命令')
    await click('取消')
    await page.waitForTimeout(75)
    assert(events.some((m) => m.type === 'cancel' && m.command === 'sample'))
    await page.keyboard.type('x')
    await click('确认执行')
    await page.waitForTimeout(75)
    assert(events.some((m) => m.type === 'force' && m.command === 'sample'))
    sock.close()
    await check('重新连接')
    await click('重新连接')
    await check('交互终端')
    await page.locator('.xterm-helper-textarea').focus()
    await page.keyboard.type('abc')
    await page.setViewportSize({ width: height, height: width })
    await page.waitForTimeout(180)
    await shot('terminal-wide')
    await page.setViewportSize({ width, height })
    assert.equal(
      events
        .filter((m) => m.type === 'input')
        .map((m) => m.data)
        .join(''),
      'xxabc'
    )
    assert(events.filter((m) => m.type === 'resize').length >= 3)
    await back()
    await click('断开并返回')
    await check('主机工具')
    await back()
    await check('api-gz-01')
    assert.equal(await page.getByRole('searchbox').inputValue(), 'api-')
    await click(/待办/)
    await click('审批')
    await click(/api-gz-01/)
    await check('核对并批准')
    await shot('approval')
    await click('核对并批准')
    await click('批准并执行')
    await check('结果待核对')
    assert.equal(approvals, 1)
    assert.equal(await page.getByText('核对并批准').count(), 0)
    await click('按主机查询审计')
    await click(/example-operation/)
    await check('执行结果待核对')
    await shot('audit')
    await back()
    await back()
    await back()
    await click('消息')
    await click(/每日巡检完成/)
    await click('标为已读')
    await page.locator('dialog button').last().click()
    await check('0 条未读')
    assert(marked)
    assert.equal(acked, 1)
    await click('工具')
    await check('退出登录')
    await shot('tools')
    await click('Kubernetes')
    await click(/华南测试集群/)
    await check('api-prod')
    await click('容器日志')
    await check('日志内容 app false')
    await page.getByLabel('选择容器').selectOption('proxy')
    await check('日志内容 proxy false')
    await page.getByLabel('上次运行').check()
    await check('日志内容 proxy true')
    await shot('kube')
    await page.getByLabel('命名空间').selectOption('limited')
    await check('api-limited')
    assert.equal(await page.getByText('日志内容', { exact: false }).count(), 0)
    assert.equal(await page.getByRole('button', { name: '容器日志' }).count(), 0)
    await page.getByLabel('资源类型').selectOption('deployments')
    await check('2 / 3 就绪')
    await back()
    await back()
    await click('脚本库')
    await click(/查看运行时长/)
    await check('uptime')
    assert.equal(await page.getByRole('button', { name: '编辑', exact: true }).count(), 0)
    await page.getByLabel('目标主机').selectOption('1')
    await click('核对并运行')
    await click('取消')
    assert.equal(exec, 0)
    await click('核对并运行')
    await click('运行只读脚本')
    await check('runtime OK')
    assert.equal(exec, 1)
    assert.equal(locks, 0)
    await shot('script')
    await back()
    await back()
    await click('定时任务')
    await click('新建任务')
    await page.getByLabel('任务名称').fill('每小时检查')
    await page.getByLabel('目标主机').selectOption('1')
    await page.getByLabel('只读命令').fill('uptime')
    await click('每小时')
    await shot('schedule')
    await click('保存任务')
    await page.locator('dialog button').last().click()
    await click(/每小时检查/)
    await check('启用定时任务')
    assert.equal(task.enabled, 0)
    await page.getByLabel('启用定时任务').check()
    await click('保存任务')
    await page.locator('dialog button').last().click()
    await click(/每小时检查/)
    await check('启用定时任务')
    assert.equal(task.enabled, 1)
    await click('立即执行')
    await page.locator('dialog button').last().click()
    await check('结果待核对')
    assert.equal(runCount, 1)
    assert(await page.getByRole('button', { name: '立即执行', exact: true }).isDisabled())
    await back()
    await click('全部执行记录')
    await check('当前绑定')
    await shot('runs')
    await back()
    await page.getByLabel('查找工具').fill('cpu')
    await check('进程管理')
    await page.getByLabel('查找工具').fill('')
    await click('资产分组')
    await click('新建分组')
    await page.getByLabel('分组名称').fill('网关组')
    await page.getByRole('checkbox', { name: /api-gz-01/ }).check()
    await shot('group')
    await click('保存分组')
    await page.locator('dialog button').last().click()
    await click(/网关组/)
    await click('编辑')
    await page.getByLabel('说明').fill('移动端')
    await click('保存分组')
    await page.locator('dialog button').last().click()
    await check('移动端')
    await page.getByText('移除分组关系').click()
    await click('删除分组')
    await page.locator('dialog button').last().click()
    await check('没有匹配的分组')
    assert.equal(groups.length, 0)
    assert.equal(locks, 0)
    await back()
    await click(/巡检编排/)
    await click('新建策略')
    await page.getByLabel('策略名称').fill('定期健康检查')
    await page.getByLabel('巡检关注点').fill('核对磁盘容量')
    await page.getByRole('checkbox', { name: /api-gz-01/ }).check()
    await shot('plan')
    await click('保存策略')
    await page.locator('dialog button').last().click()
    await click(/定期健康检查/)
    await click('立即运行')
    await click('立即巡检')
    await check('巡检已受理')
    assert.equal(runs, 1)
    assert.equal(locks, 0)
    await page.getByLabel('启用定时巡检').check()
    await click('保存策略')
    await page.locator('dialog button').last().click()
    await click(/定期健康检查/)
    await check('运行记录')
    assert.equal(plan.enabled, 1)
    assert.equal(locks, 0)
    await back()
    await back()
    await click(/巡检记录/)
    await check('巡检完成')
    await back()
    await click(/打开终端/)
    await click(/api-gz-01/)
    await check('交互终端')
    await click('收起')
    await page.getByRole('searchbox').fill('db-')
    await click(/db-gz-02/)
    await check('交互终端')
    await shot('multi')
    await page.locator('.xterm-helper-textarea').focus()
    await page.keyboard.type('B')
    await page.locator('.session-bar button').first().click()
    await page.locator('header').getByText('api-gz-01').waitFor()
    await page.locator('.xterm-helper-textarea').focus()
    await page.keyboard.type('A')
    await page.waitForTimeout(100)
    assert.equal(tickets, 4)
    assert.equal(events.find((m) => m.data === 'B').sessionNo, 4)
    assert.equal(events.find((m) => m.data === 'A').sessionNo, 3)
    await back()
    await click('断开并返回')
    await page.getByRole('searchbox').fill('web-')
    await click(/web-gz-02/)
    await check('终端主机名称与所选目标不一致')
    assert.equal(await page.getByRole('button', { name: '收起' }).count(), 0)
    await back()
    await page.getByRole('searchbox').fill('api-')
    await back()
    await click('AI 排查')
    await check('主机巡检')
    await check('DeepSeek-V4')
    await shot('ai')
    await click('选择主机开始排查')
    await page.locator('dialog .pick-row').filter({ hasText: 'api-gz-01' }).first().click()
    await page.locator('textarea').fill('磁盘占用')
    await click('发送问题')
    await check('新增会话')
    await back()
    await click('工具')
    await click(/退出登录/)
    await page.locator('dialog button').last().click()
    await check('登录运维工作区')
    alert.status = 'open'
    alert.resolvedAt = null
    acked = 0
    teamMode = false
    await click('个人版')
    await input()
    await click('登录')
    await check('磁盘使用率过高')
    await click(/待办/)
    assert.equal(await page.getByRole('button', { name: '审批', exact: true }).count(), 0)
    expire = true
    await click('刷新')
    await check('登录运维工作区')
    const saved = await page.evaluate(() => JSON.stringify(localStorage))
    assert(!saved.includes('test-only') && !saved.includes('demo-only'))
    console.log(
      width,
      height,
      night ? 'dark' : 'light',
      count,
      'screens',
      reqs.length,
      'requests',
      events.length,
      'WS messages'
    )
  } catch (e) {
    console.log((await page.locator('body').innerText()).slice(-700), errors)
    await page.screenshot({ path: (process.env.TEMP || '/tmp') + '/zops-mobile-ui-error.png' })
    throw e
  } finally {
    await page.close()
  }
}
try {
  await run(390, 844, false, true)
  await run(360, 740, true)
  await run(430, 932, false)
  assert.deepEqual(errors, [])
} finally {
  await browser.close()
}
