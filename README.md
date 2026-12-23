# zOps 智维 · AI 云服务器运维平台

zOps 将 Linux 主机监控、远程终端、文件管理、故障诊断和变更审计整合到同一个工作台。运维人员可以从告警进入主机，结合资源指标和日志定位问题，再通过终端或运维工具处理，并回查操作记录。

项目包含 Vue 3 网页端、Spring Boot 服务端和 Android 客户端，支持个人版与团队版。

[答辩要点](docs/答辩要点.md) 概括核心功能和验证边界。[答辩演示与实验记录](docs/答辩演示.md) 包含总体架构、AI 命令审批时序、核心数据关系及只读演示步骤。

## 界面预览

### AI 运维助手 · 排查磁盘告警

> web-01 的磁盘使用率超过 90%，帮我定位原因。只做检查，不要删除文件。

助手先核对根分区容量，再查看各日志目录的占用。展开执行记录，可以对照命令输出和诊断建议。这个例子中，Nginx 日志占用了 38 GB，下一步需要核对日志增长速度和轮转记录。

[![AI 运维助手排查磁盘告警，展示只读命令、执行结果、诊断建议与当前主机指标](docs/screenshots/ai-assistant.png)](docs/screenshots/ai-assistant.png)

| 主机监控 · 查看资源使用率 | 运维记忆库 · 回顾故障与处理经验 |
| :---: | :---: |
| [![Linux 主机监控](docs/screenshots/hosts.png)](docs/screenshots/hosts.png) | [![运维记忆库](docs/screenshots/memory.png)](docs/screenshots/memory.png) |

<details>
<summary>快速上手 · 添加首台主机</summary>

[![添加首台主机](docs/screenshots/welcome.png)](docs/screenshots/welcome.png)

</details>

> 截图来自本地运行的项目界面，主机指标、助手对话与命令回显均为模拟数据。点击图片可查看原图。

## 业务场景

| 场景 | 在平台上如何处理 |
| --- | --- |
| 主机巡检 | 管理主机连接信息，查看 CPU、内存、磁盘使用情况，结合告警定位异常资源 |
| 远程维护 | 通过 Web 终端登录授权主机，使用文件管理功能查看配置、传输文件、核对历史版本 |
| 故障诊断 | 结合主机信息、日志与模型建议分析原因，核对证据后再执行操作 |
| 应用维护 | 查看 Docker 容器状态，管理网站与应用发布，必要时回退到历史版本 |
| 团队协作 | 根据团队和成员权限分配操作范围，处理审批、审计与交接事项 |
| 移动值班 | 通过 Android 客户端查看主机、告警和待办，使用移动终端处理授权任务 |

## 示例：排查 Linux 磁盘空间告警

1. 从告警记录确认主机、挂载点、触发时间及阈值。核对近期是否发生部署或日志增长。
2. 打开对应主机的终端，用 df -h 查看容量，用 df -i 检查 inode 使用情况。确认命令在目标主机执行。
3. 对可疑目录限定范围统计占用，结合服务日志判断来源。需要 AI 分析时，只提供允许共享的日志片段。
4. 根据影响范围确定处理方案。涉及删除、重启或配置变更时，先确认备份、审批和恢复条件。
5. 复查挂载点、服务状态与告警变化。记录原因、处置结果和后续观察项，便于交接。

## 项目结构

| 路径 | 内容 |
| --- | --- |
| [server](server/) | Java 25、Spring Boot、JPA、Flyway，提供 API、权限校验、远程操作和审计 |
| [web](web/) | Vue 3、TypeScript、Vite，提供管理界面与 Web 终端 |
| [zops-mobile](zops-mobile/README.md) | Vue 3、Capacitor、Android，包含独立构建和登录说明 |
| [数据库迁移](server/src/main/resources/db/migration/) | Flyway 基线及增量迁移，随服务端启动执行 |
| [sql](sql/) | 历史建表和升级脚本，供版本核对与维护使用 |
| [tools](tools/) | 本地双版本启动、构建及发布检查工具 |

## 本地开发

以下以 Windows PowerShell、个人版和独立空库为例。准备 JDK 25、MySQL 8.0、Node.js 22.12+ 和 pnpm。后端使用 Maven Wrapper。首次安装依赖需要访问相应软件仓库。

### 1. 准备数据库和密钥

在 MySQL 中创建独立的 utf8mb4 空库 zops_dev 和专用账号 zops_dev。为该账号授予此库内建表、修改结构和读写所需的权限。请勿使用生产库进行试运行。

默认启用 Flyway。空库从 V117 完整基线开始，随后执行增量迁移。不要再把 sql 目录中的历史脚本全部导入同一个库。已有数据库升级前先备份并确认版本，尤其是没有 Flyway 历史表的旧库。

在启动服务端的终端中准备以下环境变量。密钥使用相互独立的随机值，通过本机密钥管理工具注入，避免写入仓库和命令历史。

| 变量 | 用途 |
| --- | --- |
| AIOPS_DB_PASSWORD | MySQL 专用账号密码 |
| AIOPS_JWT_SECRET | 令牌签名密钥，至少 32 个随机字符 |
| AIOPS_CREDENTIAL_KEY | 主机凭据加密密钥，建议使用 64 个十六进制字符。妥善备份，切换密钥会影响旧凭据解密 |
| AIOPS_INITIAL_SETUP_TOKEN | 首次创建账号时使用，长度 32 至 256 个字符 |

配置参考 [application.yaml](server/src/main/resources/application.yaml) 和[生产配置示例](server/application-prod.yaml.example)。示例文件不会自动加载。

### 2. 启动服务端

从项目根目录执行。先用 `server\mvnw.cmd -v` 核对 Maven 实际使用的 JDK 版本，确保 `JAVA_HOME` 指向 JDK 25。下面的检查只报告缺失变量名，不打印密钥。

~~~powershell
foreach ($key in 'AIOPS_DB_PASSWORD','AIOPS_JWT_SECRET','AIOPS_CREDENTIAL_KEY','AIOPS_INITIAL_SETUP_TOKEN') {
    if (![Environment]::GetEnvironmentVariable($key)) { throw "缺少 $key" }
}
$env:AIOPS_INSTANCE_EDITION = 'personal'
$env:AIOPS_DB_URL = 'jdbc:mysql://127.0.0.1:3306/zops_dev?serverTimezone=Asia/Shanghai'
$env:AIOPS_DB_USER = 'zops_dev'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:SERVER_PORT = '48081'
Set-Location server
.\mvnw.cmd spring-boot:run
~~~

确认数据库迁移完成、服务监听 48081，再启动网页端。服务配置文件的默认端口为 48080，上面显式指定 48081 以匹配开发代理。

### 3. 启动网页端

在项目根目录打开第二个 PowerShell 窗口。

~~~powershell
Set-Location web
pnpm install --frozen-lockfile
$env:ZOPS_BACKEND_PORT = '48081'
pnpm dev
~~~

访问 http://127.0.0.1:5174 。首次使用时按页面提示输入初始化令牌并创建账号。已有账号直接登录。先添加一台获授权的测试主机，检查主机状态、终端连接和审计记录，再接入其他资产。

### 4. 可选组件

- **团队版**：实例模式使用 enterprise，个人版和团队版应分别配置数据库与运行目录。[Windows 启动器](tools/local.py) 使用 48081 和 48082 区分两个实例，依赖本机配置及已构建的 JAR。
- **AI 诊断**：在模型设置中配置服务地址、模型及凭据。使用外部服务前确认日志、主机信息与命令回显的共享范围。
- **Android**：按[移动端说明](zops-mobile/README.md)构建并配置可达的服务地址。手机上的 127.0.0.1 指向手机本身。使用可信的 HTTPS 地址连接远程服务。

## 测试与构建

分别在对应子目录执行。服务端测试请使用隔离环境，并按测试要求准备数据库等依赖。

| 目录 | 命令 | 检查内容 |
| --- | --- | --- |
| server | .\mvnw.cmd test | 后端测试 |
| web | pnpm typecheck | TypeScript 与 Vue 类型检查 |
| web | pnpm test | Vitest 测试 |
| web | pnpm build | 类型检查及前端生产构建 |
| zops-mobile | pnpm test | 移动端单测 |
| zops-mobile | pnpm build | 类型检查及移动端 Web 构建 |
| zops-mobile | pnpm test:ui 和 pnpm test:android | 构建后使用 Chrome 测试模拟页面与原生桥接 |

Windows 上先安装 `tools/requirements.txt` 中的 Python 依赖，将 `ZOPS_JAVA_HOME` 设为 JDK 25 目录。运行 `python -B tools/build.py --tests` 会测试服务端和网页端，校验 JAR 内的静态资源并替换本机 `deploy/zops.jar`。移动端单独验收。[CI 工作流](.github/workflows/verify.yml) 另用临时 MySQL 和 Redis 验证迁移、并发与会话状态。

## 终端、审计和数据库凭据

- 受控终端逐条检查命令，交互终端按键直接送入远端 Shell，平台记录会话开关。启用终端录像后，新开的交互终端需要成功录制才能使用，运行中录制失败或达到容量上限会断开。录像默认关闭，受控终端保留逐条检查并显示录制状态。
- 个人版全自动部署会拒绝无法核验的非 Shell 解释器脚本和涉及系统关键路径的内联代码。对不透明脚本应由操作者复核来源、内容和执行范围。静态规则不能替代隔离运行环境。
- 托管操作若无法确认审计写入，原请求仍返回执行结果，同时通过 `X-ZOps-Audit: unconfirmed` 标记异常。网页提示先核对远端状态，后台操作尝试发送站内通知。若数据库不可用，通知也可能写入失败，请比对服务日志。
- MySQL 和 PostgreSQL 的数据库管理功能通过 SSH 标准输入传递凭据，在运行客户端的主机或容器内使用临时私有文件。需允许写入临时目录，容器需提供 sh、mktemp、cat、rm 等常用工具。异常断电或强杀可能留下临时文件，维护时请核对所属进程和使用情况。Redis 命令行客户端须支持 `--askpass`。
- SSH 与模型接口默认拒绝代理虚拟 IP。优先让服务端 DNS 返回真实地址。若受信任的代理使用 198.18.0.0/15 进行域名映射，可仅为模型设置 `AIOPS_LLM_PROXY_HOSTS`，例如 `api.openai.com,api.x.ai`。填写实际 API 的完整域名，用英文逗号分隔，不写协议、路径、IP 或通配符。配置后重启应用并测试连接。列出的域名只允许 HTTPS 443，仍须校验证书。该设置不会放宽 SSH 或未列出的域名。
- 仅在确实需要同时信任 SSH 和模型代理的隔离环境中启用 `AIOPS_TRUST_PROXY_DNS=true`。此开关作用于所有域名。使用代理虚拟地址时，最终目标由代理还原，平台无法直接核验真实 IP。

## 升级与部署注意事项

- 先升级服务端，再升级网页和移动端。清除个人模型密钥时必须提供确认的厂商，旧客户端没有该参数会收到 400。若另一端已切换厂商，刷新配置并重新确认。
- 独立端口部署个人版、团队版时均从各自服务的 `/` 进入。仅在反向代理对外提供 `/team-edition/` 前缀时开启 `AIOPS_TEAM_WORKSPACE=true`，并由代理在转发前去掉前缀。代理需保留浏览器访问的 Host、协议和端口，支持 WebSocket 升级。网页使用同源连接，终端和通知还接受 Android WebView 的 `https://localhost` 来源。
- 正式 Android 包要求 HTTPS。已有客户端升级时须使用相同证书以及更大的版本号。构建脚本会在生成更新清单之前核对证书。
- AI 默认最多 32 轮、总时长 1,800 秒，可用 `AIOPS_AGENT_MAX_ROUNDS` 和 `AIOPS_AGENT_MAX_TOTAL_SECONDS` 调整。显式设为 0 会关闭对应限制。普通 Chat 接口的工具调用要求 `finish_reason=tool_calls`，残缺响应会停止整批执行。
- 主机改地址或端口后须重新核对 SSH 指纹。待核验主机暂不采集，相关任务可存为停用草稿。旧 SSH 告警结清只代表探测目标已变化，不说明旧主机恢复。
- 优先使用分片上传。按容量设置 `SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE` 和 `SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE`，请求上限需为表单元数据留出空间。兼容入口的暂存目录由 `AIOPS_LEGACY_UPLOAD_TEMP` 指定，建议放在有独立配额的卷，并限制代理的请求体大小。

## 常见问题

- **网页能打开，接口返回 502**：核对服务端实际端口与 ZOPS_BACKEND_PORT。修改代理环境变量后重启 Vite。
- **登录正常但终端连接失败**：检查主机授权、SSH 连通性、凭据和反向代理的 WebSocket 转发。
- **初始化失败**：检查令牌长度、实例模式及数据库是否已有账号。不要通过清空数据库重置账号。
- **升级后无法读取主机凭据**：先确认实例使用的是原有凭据密钥，再检查数据库和备份版本。

## 使用边界

终端输入、文件覆盖、审批和发布都可能直接改变目标主机。建议以最小权限接入测试资产，保留独立备份，并在变更后验证业务状态。不要提交真实密钥、主机清单、终端录像或生产日志。
