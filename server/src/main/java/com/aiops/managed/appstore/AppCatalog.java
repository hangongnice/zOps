package com.aiops.managed.appstore;

import java.util.List;
import java.util.Map;

/**
 * 内置应用目录。
 *
 * <p>不联网、不拉远程索引：每个应用的镜像、可用版本、端口、环境变量都写在这里，
 * 装的时候由 {@link ComposeTemplate} 拼成 compose 文件。断网也能用，答辩时
 * 不会因为外部仓库挂了整页空白。
 *
 * <h3>新增一个应用要做的事</h3>
 * <ol>
 *   <li>在 {@link #CATALOG} 里加一条 {@link App}；</li>
 *   <li>在 {@link #VERSIONS} 里给它至少一个可拉取的镜像版本；</li>
 *   <li>key 与镜像仓库名不同时，在 {@link #REPO} 里登记；</li>
 *   <li>跑 {@code ComposeTemplateTest}：每个版本都会生成一遍 compose 并校验。</li>
 * </ol>
 */
public final class AppCatalog {

    private AppCatalog() {}

    /** 应用分类，前端按这个分组显示。 */
    public enum Category {
        WEB("Web 服务"),
        DATABASE("数据库"),
        CACHE("缓存"),
        RUNTIME("运行环境"),
        OPS("运维面板"),
        MONITOR("监控告警"),
        AI("AI 应用"),
        NETWORK("网络穿透"),
        STORAGE("存储"),
        QUEUE("消息队列"),
        COLLAB("办公协作"),
        TOOL("实用工具");

        private final String label;

        Category(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * 一个可部署的应用。
     *
     * @param key           唯一标识，同时用作 compose 项目名与目录名，只能是小写字母数字与短横线
     * @param name          显示名
     * @param summary       一句话说明
     * @param category      分类
     * @param containerPort 容器内监听端口，宿主机端口由用户填写
     * @param dataPath      数据目录在容器内的挂载点；null 表示不需要持久化
     * @param envFields     需要用户填写的环境变量
     * @param command       覆盖镜像默认启动命令；null 表示不覆盖
     * @param defaultPort   建议的宿主机端口
     * @param note          安装时提示的注意事项，null 表示没有
     */
    public record App(String key, String name, String summary, Category category,
                      int containerPort, String dataPath,
                      List<EnvField> envFields, String command,
                      int defaultPort, String note) {
    }

    /**
     * 一个需要用户填写的环境变量。
     *
     * @param key         环境变量名
     * @param label       界面上的字段名
     * @param required    是否必填
     * @param secret      是否敏感（密码类，界面上用密码框）
     * @param defaultVal  默认值；null 表示留空
     * @param placeholder 输入提示
     */
    public record EnvField(String key, String label, boolean required, boolean secret,
                           String defaultVal, String placeholder) {
    }

    /**
     * 一个可选的镜像版本。
     *
     * @param tag   镜像标签
     * @param label 界面上显示的名字
     * @param note  版本备注（生命周期、兼容性），null 表示没有
     */
    public record Version(String tag, String label, String note) {
    }

    /** 内置清单。顺序即界面上的显示顺序。 */
    public static final List<App> CATALOG = List.of(
        // ==================== Web 服务 ====================
        new App("nginx", "Nginx", "托管前端静态文件，按域名或路径将请求转发到后端服务。可在「网站」中添加站点和反向代理。", Category.WEB,
            80, "/usr/share/nginx/html",
            List.of(),
            null, 8080,
            "装好后可以在「网站」页为它添加站点。"),

        new App("caddy", "Caddy", "为站点提供静态文件服务和反向代理，支持自动管理 HTTPS 证书。可在「网站」中配置域名和上游服务。", Category.WEB,
            80, "/data",
            List.of(),
            null, 8088,
            "部署后可在「网站 → Caddy」添加反向代理站点。此模板仅映射 HTTP 端口，启用公网 HTTPS 还需配置域名和 TLS 端口。"),

        new App("openresty", "OpenResty", "在 Nginx 请求处理阶段运行 Lua，实现自定义路由、接口鉴权和限流，适合搭建可编程网关。", Category.WEB,
            80, "/usr/local/openresty/nginx/html",
            List.of(),
            null, 8081,
            "与 Nginx 端口冲突时先停掉其中一个。"),

        new App("wordpress", "WordPress", "通过主题和插件搭建博客、官网或内容站点。支持多人编辑和媒体管理，需要可访问的数据库。", Category.WEB,
            80, "/var/www/html",
            List.of(new EnvField("WORDPRESS_DB_HOST", "数据库地址", true, false, "mysql:3306",
                        "同机部署可填 mysql:3306（需同一 docker 网络）"),
                    new EnvField("WORDPRESS_DB_USER", "数据库账号", true, false, "wordpress", null),
                    new EnvField("WORDPRESS_DB_PASSWORD", "数据库口令", true, true, null, null),
                    new EnvField("WORDPRESS_DB_NAME", "数据库名", true, false, "wordpress", null)),
            null, 8082,
            "需要可从容器访问的 MySQL 或 MariaDB，先创建数据库和专用账号。独立部署的应用默认不在同一容器网络内。"),

        // ==================== 数据库 ====================
        new App("mysql", "MySQL", "使用 SQL 管理订单、账号等结构化业务数据，支持事务和索引，可作为网站与后端服务的主数据库。", Category.DATABASE,
            3306, "/var/lib/mysql",
            List.of(new EnvField("MYSQL_ROOT_PASSWORD", "root 口令", true, true, null,
                "至少 8 位，安装后不可在界面查看")),
            null, 3306,
            "首次启动需要初始化数据目录，通常要等 20~60 秒才能连上。"),

        new App("redis", "Redis", "将热点数据、会话和计数器放入内存，减少重复数据库查询。支持键过期和多种数据结构。", Category.CACHE,
            6379, "/data",
            List.of(new EnvField("REDIS_PASSWORD", "访问口令", false, true, null,
                "留空表示不设口令，仅建议在内网使用")),
            null, 6379,
            null),

        // ==================== 运行环境 ====================
        new App("nodejs", "Node.js", "运行 JavaScript 脚本、构建前端或启动接口服务。模板提供常驻环境，需自行放入代码并启动程序。", Category.RUNTIME,
            3000, "/usr/src/app",
            List.of(),
            "tail -f /dev/null", 3000,
            "这是一个常驻的运行时容器，进去用 docker exec 执行命令。应用代码请挂载进去。"),

        new App("python", "Python", "在独立环境中运行 Python 脚本、处理数据或调试接口。模板仅准备解释器，依赖与启动命令需自行配置。", Category.RUNTIME,
            8000, "/app",
            List.of(),
            "tail -f /dev/null", 8000,
            "这是一个常驻的运行时容器，进去用 docker exec 执行命令。应用代码请挂载进去。"),

        new App("golang", "Go", "在容器内编译、测试 Go 项目并生成可执行文件。适合隔离不同工具链，需自行放入源码和执行构建。", Category.RUNTIME,
            8080, "/go/src/app",
            List.of(),
            "tail -f /dev/null", 8083,
            "这是一个常驻的运行时容器，进去用 docker exec 执行命令。构建产物请挂载出去。"),

        new App("dotnet", ".NET", "托管已发布的 ASP.NET Core 网站和 API。需放入发布产物并启动应用，镜像不包含开发工具包。", Category.RUNTIME,
            8080, "/app",
            List.of(),
            "tail -f /dev/null", 8084,
            "这是一个常驻的运行时容器，进去用 docker exec 执行命令。"),

        new App("java", "Java", "提供 Eclipse Temurin JDK，可用于编译 Java 代码或运行 Spring Boot 服务。需自行上传并启动 JAR。", Category.RUNTIME,
            8080, "/app",
            List.of(),
            "tail -f /dev/null", 8085,
            "这是一个常驻的运行时容器，进去用 docker exec 执行命令。jar 包请挂载进 /app。"),

        new App("php", "PHP", "通过 PHP-FPM 处理动态页面和业务脚本。需配合 Nginx 等 Web 服务器转发 FastCGI 请求并共享网站代码。", Category.RUNTIME,
            9000, "/var/www/html",
            List.of(),
            null, 9000,
            "只起 PHP-FPM，需要配一个 Nginx 把 .php 请求转发到它。"),

        // ==================== 运维面板 ====================
        new App("jumpserver", "JumpServer", "集中管理服务器访问授权、登录会话与操作审计。此模板仅启动主容器，完整堡垒机还需配套组件。", Category.OPS,
            80, "/opt/jumpserver/data",
            List.of(new EnvField("SECRET_KEY", "会话密钥", true, true, null, "至少 50 位随机字符"),
                    new EnvField("BOOTSTRAP_TOKEN", "组件通信令牌", true, true, null, "至少 16 位")),
            null, 8086,
            "JumpServer 完整部署需要多个容器（core / koko / lion / web），本平台只起主容器，"
                + "其余组件请按官方文档补。生产使用建议直接用官方 install 脚本。"),

        new App("qlpanel", "青龙面板", "集中维护定时脚本、运行依赖和环境变量，按 Cron 周期执行任务并查看输出，适合管理日常自动化作业。", Category.OPS,
            5700, "/ql/data",
            List.of(),
            null, 5700,
            "首次进入后按面板提示初始化登录口令。"),

        new App("dataease", "DataEase", "连接业务数据源，将查询结果组织成图表、仪表盘和大屏，适合持续跟踪业务指标与生成分析报表。", Category.OPS,
            8100, "/opt/dataease2.0/data",
            List.of(),
            null, 8100,
            "首次启动需要初始化内置数据库，约 1~2 分钟。"),

        // ==================== 监控告警 ====================
        new App("zabbix-proxy", "Zabbix Proxy", "在分支网络内采集并暂存监控数据，再汇总到中心 Zabbix Server。需要已有监控服务端。", Category.MONITOR,
            10051, null,
            List.of(new EnvField("ZBX_SERVER_HOST", "Zabbix Server 地址", true, false, null,
                "形如 10.0.0.10 或 zabbix.example.com")),
            null, 10051,
            "只起 proxy，需要一台已存在的 Zabbix Server 接收数据。"),

        // ==================== AI 应用 ====================
        new App("ollama", "Ollama", "在主机上下载和运行语言模型，通过本地 API 为对话、文档问答等应用提供推理服务。模型需另行下载。", Category.AI,
            11434, "/root/.ollama",
            List.of(),
            null, 11434,
            "只装了运行时，模型要进容器后自己 ollama pull。镜像较大（约 1.5GB）。"),

        new App("deepseek-harness", "DeepSeek Harness", "用于配置和试验基于 DeepSeek 的智能体任务，适合调试提示词与工具调用。需准备可用的模型接口。", Category.AI,
            8000, "/app/data",
            List.of(new EnvField("DEEPSEEK_API_KEY", "API Key", false, true, null,
                "留空可先进入界面再配置")),
            null, 8010,
            null),

        new App("hermes-agent", "Hermes Agent", "在自己的服务器上运行 AI 智能体，接入模型后处理多步骤任务。请按实际需求配置模型服务与工具权限。", Category.AI,
            8080, "/app/data",
            List.of(new EnvField("OPENAI_API_KEY", "模型 API Key", false, true, null,
                "支持任意 OpenAI 兼容端点")),
            null, 8011,
            null),

        new App("openclaw", "OpenClaw", "自托管的 AI 助理，可连接模型与消息渠道处理日常任务。部署后需配置模型、渠道和允许使用的工具。", Category.AI,
            3000, "/app/data",
            List.of(),
            null, 3000,
            null),

        // ==================== 网络穿透 ====================
        new App("frps", "frp 服务端", "在可达的服务器上接收 frp 客户端连接，为已授权的内网服务提供转发入口。需与客户端配对并配置业务端口。", Category.NETWORK,
            7000, "/etc/frp",
            List.of(new EnvField("FRP_TOKEN", "认证令牌", false, true, null,
                "客户端要填同一个值；留空表示不校验")),
            null, 7000,
            "服务端只开 7000 端口；frp 还需要 7500 控制台与业务端口范围，"
                + "请在目标机的 frps.toml 里补，或改用自定义配置。"),

        new App("frpc", "frp 客户端", "在内网主机上连接已有的 frp 服务端，将指定的本地服务转发出去。需填写服务端地址并补充映射规则。", Category.NETWORK,
            7400, "/etc/frp",
            List.of(new EnvField("FRP_SERVER_ADDR", "服务端地址", true, false, null,
                        "形如 frp.example.com"),
                    new EnvField("FRP_SERVER_PORT", "服务端端口", true, false, "7000", "默认 7000"),
                    new EnvField("FRP_TOKEN", "认证令牌", false, true, null, "与服务端一致")),
            null, 7400,
            "客户端需要一份 frpc.toml 才能转发具体端口，本模板只起进程；"
                + "配置文件请挂载到 /etc/frp/frpc.toml。"),

        // ==================== 存储 ====================
        new App("openlist", "OpenList", "将多种网盘、对象存储和本地目录汇集到同一个文件列表。添加存储后可统一浏览、下载和分享文件。", Category.STORAGE,
            5244, "/opt/openlist/data",
            List.of(),
            null, 5244,
            "首次启动会生成随机管理员口令，可用 docker logs 查看。"),

        // ==================== 实用工具 ====================
        new App("postgres", "PostgreSQL", "使用 SQL、事务和 JSONB 存储结构化与半结构化数据，适合复杂查询和需要扩展能力的业务系统。", Category.DATABASE,
            5432, "/var/lib/postgresql/data", List.of(new EnvField("POSTGRES_PASSWORD", "管理员口令", true, true, null, null)),
            null, 5432, "默认管理员为 postgres。"),
        new App("mariadb", "MariaDB", "为使用 MySQL 协议的网站和应用提供关系型存储。支持事务与复制，迁移前请核对 SQL 和字符集兼容性。", Category.DATABASE,
            3306, "/var/lib/mysql", List.of(new EnvField("MARIADB_ROOT_PASSWORD", "管理员口令", true, true, null, null)),
            null, 3307, "默认使用宿主机 3307 端口，避免与 MySQL 冲突。"),
        new App("mongo", "MongoDB", "用文档集合保存字段灵活的业务数据，支持嵌套结构、索引与聚合查询，适合快速变化的数据模型。", Category.DATABASE,
            27017, "/data/db", List.of(new EnvField("MONGO_INITDB_ROOT_USERNAME", "管理员账号", true, false, null, null), new EnvField("MONGO_INITDB_ROOT_PASSWORD", "管理员口令", true, true, null, null)),
            null, 27017, "初始管理员在 admin 数据库中创建。"),
        new App("influxdb", "InfluxDB", "按时间写入和聚合设备指标、监控采样与传感器数据。设置保留周期后，可配合 Grafana 查看长期趋势。", Category.DATABASE,
            8086, "/var/lib/influxdb2", List.of(),
            null, 8086, "首次访问请初始化用户、组织和存储桶。"),
        new App("memcached", "Memcached", "在内存中临时保存查询结果或页面片段，减轻数据库压力。数据可随时淘汰，应用需能从原始数据源重建缓存。", Category.CACHE,
            11211, null, List.of(),
            null, 11211, "缓存随重启清空，未配置认证，请勿开放公网访问。"),
        new App("httpd", "Apache HTTP Server", "通过 Apache 提供静态站点和 HTTP 服务，适合验证网页与代理配置。模板默认启动示例站点。", Category.WEB,
            80, null, List.of(),
            null, 8085, "默认提供示例页面，容器重建不会保留容器内的网站修改。"),
        new App("adminer", "Adminer", "用轻量网页连接 MySQL、PostgreSQL 等数据库，浏览表结构、执行 SQL 和导入导出数据，适合临时维护。", Category.TOOL,
            8080, null, List.of(),
            null, 8087, "登录时填写容器可访问的数据库地址。"),
        new App("phpmyadmin", "phpMyAdmin", "在浏览器中维护 MySQL 或 MariaDB，查看表结构、管理索引、运行查询并导出备份。需要已有数据库服务。", Category.TOOL,
            80, null, List.of(new EnvField("PMA_HOST", "数据库地址", true, false, null, null), new EnvField("PMA_PORT", "数据库端口", true, false, "3306", null)),
            null, 8088, "数据库地址需从容器内可达。"),
        new App("uptime-kuma", "Uptime Kuma", "定时探测网站、TCP 端口和证书有效期，在服务中断或恢复时发送通知，也可对外发布状态页。", Category.MONITOR,
            3001, "/app/data", List.of(),
            null, 3001, "首次访问请创建管理员账号。"),
        new App("gitea", "Gitea", "托管 Git 仓库，集中处理代码评审、分支合并和工单。单机可使用 SQLite，本模板通过 HTTP 访问仓库。", Category.OPS,
            3000, "/data", List.of(),
            null, 3030, "首次访问可选择 SQLite。本模板使用 HTTP 克隆，不映射 SSH。"),
        new App("registry", "Docker Registry", "在内网保存和分发 Docker 镜像，让构建节点和部署主机复用同一份产物，减少反复从外部拉取镜像。", Category.STORAGE,
            5000, "/var/lib/registry", List.of(),
            null, 5050, "默认无认证，仅供本机使用。跨主机使用前请配置认证与 TLS。"),
        new App("rabbitmq", "RabbitMQ", "通过队列和路由规则在服务间异步传递消息，适合任务分发、削峰与失败重试。本模板开放 AMQP 服务端口。", Category.QUEUE,
            5672, "/var/lib/rabbitmq", List.of(new EnvField("RABBITMQ_DEFAULT_USER", "管理员账号", true, false, null, null), new EnvField("RABBITMQ_DEFAULT_PASS", "管理员口令", true, true, null, null)),
            null, 5672, "仅映射 AMQP 端口，不对外映射管理控制台。"),
        new App("ddns-go", "ddns-go", "检测公网 IP 变化并自动更新域名解析，适合使用动态地址的家庭宽带或小型机房。需配置 DNS 服务商凭据。", Category.TOOL,
            9876, "/root",
            List.of(),
            null, 9876,
            "首次进入界面后配置 DNS 服务商凭据与要更新的域名。"),
        new App("jenkins", "Jenkins", "从 Git 拉取代码，自动构建、测试和打包。可在「项目发布」连接 Jenkins 并查看构建结果。", Category.OPS,
            8080, "/var/jenkins_home", List.of(),
            null, 8180, "首次使用先解锁 Jenkins。接入项目发布时填写实际宿主机端口，默认 8180。未映射入站代理端口。"),
        new App("n8n", "n8n", "通过可视化工作流串联定时器、Webhook 和业务接口，例如收到告警后自动创建工单并发送通知。", Category.OPS,
            5678, "/home/node/.n8n", List.of(),
            null, 5678, "首次访问创建所有者账号。远程使用请配置 HTTPS 和 Webhook 地址，迁移时保留加密密钥。"),
        new App("grafana", "Grafana", "连接 Prometheus、InfluxDB 等数据源，在同一套仪表盘中比较主机负载、接口延迟和告警趋势。", Category.MONITOR,
            3000, "/var/lib/grafana", List.of(new EnvField("GF_SECURITY_ADMIN_PASSWORD", "管理员初始口令", true, true, null, "仅首次初始化生效")),
            null, 3100, "首次使用 admin 和下方设置的口令登录，再添加容器可访问的数据源。"),
        new App("prometheus", "Prometheus", "定时采集服务指标，用 PromQL 分析 CPU、内存和请求耗时。可为 Grafana 仪表盘提供时序数据。", Category.MONITOR,
            9090, "/prometheus", List.of(),
            null, 9090, "使用镜像内置的采集配置。监控其他主机需另行部署指标导出器并配置采集目标。"),
        new App("beszel", "Beszel", "集中查看多台服务器的资源曲线、容器统计和告警，适合小型机房与家庭服务器。", Category.MONITOR,
            8090, "/beszel_data", List.of(),
            null, 8090, "模板只安装管理端。创建管理员后，按面板提示为每台被监控主机接入 Agent。"),
        new App("ntfy", "ntfy", "通过 HTTP 向指定主题推送通知。手机或浏览器订阅后即可接收构建、备份和巡检结果。", Category.MONITOR,
            80, null, List.of(),
            "serve", 8091, "启动基础通知服务，不保存长期消息。默认未设置主题访问控制，请先在本机测试。"),
        new App("open-webui", "Open WebUI", "在浏览器中连接 Ollama 或兼容 OpenAI 接口的模型，管理对话、上传文档并建立问答知识库。", Category.AI,
            8080, "/app/backend/data", List.of(new EnvField("WEBUI_SECRET_KEY", "会话密钥", true, true, null, "使用独立的随机长字符串")),
            null, 8092, "启动后创建管理员并连接模型服务，镜像不含模型权重。请保存会话密钥，重装时保持一致。"),
        new App("qdrant", "Qdrant", "保存文本或图片的向量，按相似度和元数据筛选结果，适合知识库检索和推荐服务。", Category.DATABASE,
            6333, "/qdrant/storage", List.of(new EnvField("QDRANT__SERVICE__API_KEY", "访问密钥", true, true, null, "使用独立的随机密钥")),
            null, 6333, "提供 REST 接口与 /dashboard 控制台，未映射 gRPC 端口。向量需由外部嵌入模型生成。"),
        new App("meilisearch", "Meilisearch", "为文档、商品和知识库建立全文索引，支持输入联想、拼写容错和按字段筛选。", Category.DATABASE,
            7700, "/meili_data", List.of(new EnvField("MEILI_MASTER_KEY", "主密钥", true, true, null, "至少 16 个字符")),
            null, 7700, "通过 API 导入文档并设置检索字段。主密钥仅用于管理，业务客户端应使用单独的搜索密钥。"),
        new App("nextcloud", "Nextcloud", "搭建团队网盘，支持桌面同步、文件分享与版本管理，适合集中存放项目文档和交付文件。", Category.STORAGE,
            80, "/var/www/html", List.of(),
            null, 8093, "首次访问创建管理员。试用可选 SQLite，多人使用建议接入独立数据库并设置受信任域名。"),
        new App("memos", "Memos", "用时间线记录值班笔记、排障过程和待办事项，支持 Markdown、标签检索和附件。", Category.COLLAB,
            5230, "/var/opt/memos", List.of(),
            null, 5230, "默认使用本地 SQLite。首次访问注册管理员，按需设置注册权限与笔记可见范围。"),
        new App("nocodb", "NocoDB", "用在线表格维护资产台账和工单，按需创建表单与看板，也可以通过 API 读写数据。", Category.COLLAB,
            8080, "/usr/app/data", List.of(),
            null, 8094, "此模板采用单容器本地存储。首次访问创建管理员，导入数据前确认备份与成员访问范围。"),
        new App("drawio", "draw.io", "绘制网络拓扑、系统架构和数据库关系图，支持导入和编辑 .drawio 文件并导出为图片。", Category.COLLAB,
            8080, null, List.of(),
            null, 8095, "图纸由浏览器打开和保存，请将源文件另存到本机或已配置的存储。"),
        new App("excalidraw", "Excalidraw", "在手绘风格的白板上梳理请求链路、故障现场和方案草图，支持导出图片和可编辑源文件。", Category.COLLAB,
            80, null, List.of(),
            null, 8096, "仅部署白板前端，未部署实时协作服务。重要草图请导出保存，避免清除浏览器数据后丢失。"),
        new App("stirling-pdf", "Stirling PDF", "在自己的服务器上拆分、合并、旋转和压缩 PDF，适合整理扫描件、巡检报告与交付文档。", Category.TOOL,
            8080, "/configs", List.of(),
            null, 8097, "首次启动可能较慢。处理内部文档前请限制访问范围，部分 OCR 功能还需要对应语言包。"),
        new App("it-tools", "IT-Tools", "在浏览器中格式化 JSON、换算时间戳、转换编码和计算 IPv4 子网，适合接口联调与网络排障。", Category.TOOL,
            80, null, List.of(),
            null, 8098, "静态工具集，无需额外数据库。输入内容前请核对访问的站点和工具用途。")
    );

    // 这些镜像使用非 root 用户或依赖镜像内的初始文件，交由 Docker 初始化卷权限。
    public static final java.util.Set<String> NAMED_DATA = java.util.Set.of(
        "jenkins", "n8n", "grafana", "prometheus", "beszel", "open-webui", "qdrant", "meilisearch",
        "nextcloud", "memos", "nocodb", "stirling-pdf");

    /**
     * 需要额外挂进容器的宿主机目录，宿主路径与容器内路径相同。
     *
     * <p>nginx 要能被「网站」页管理，就得读写宿主机的 {@code /etc/nginx/conf.d}：
     * 平台把站点配置写在宿主机，容器通过同路径挂载看到它；日志与自签证书同理。
     * 路径只从这里取，不接受用户输入。
     */
    public static final Map<String, List<String>> EXTRA_MOUNTS = Map.of(
        "nginx", List.of("/etc/nginx/conf.d", "/etc/nginx/ssl", "/var/log/nginx"),
        "caddy", List.of("/etc/caddy"));

    /**
     * 每个应用的可用镜像版本。第一条是默认选中的版本。
     *
     * <p>只列长期维护的版本线：数据库选当前主版本与上一个稳定版，运行时选当前 LTS。
     * 不列 EOL 版本 —— 装了跑不起来或者带着已知漏洞，比没得选更糟。
     */
    public static final Map<String, List<Version>> VERSIONS = Map.ofEntries(
        Map.entry("jenkins", List.of(new Version("lts-jdk21", "lts-jdk21", null))),
        Map.entry("n8n", List.of(new Version("3.5.6", "3.5.6", null))),
        Map.entry("grafana", List.of(new Version("13.3.3", "13.3.3", null))),
        Map.entry("prometheus", List.of(new Version("v3.17.0", "v3.17.0", null))),
        Map.entry("beszel", List.of(new Version("0.21.2", "0.21.2", null))),
        Map.entry("ntfy", List.of(new Version("v2.38.4", "v2.38.4", null))),
        Map.entry("open-webui", List.of(new Version("v0.14.0", "v0.14.0", null))),
        Map.entry("qdrant", List.of(new Version("v1.20.3", "v1.20.3", null))),
        Map.entry("meilisearch", List.of(new Version("v1.60.1", "v1.60.1", null))),
        Map.entry("nextcloud", List.of(new Version("35.0.4-apache", "35.0.4-apache", null))),
        Map.entry("memos", List.of(new Version("26.11.3", "26.11.3", null))),
        Map.entry("nocodb", List.of(new Version("2026.11.0", "2026.11.0", null))),
        Map.entry("drawio", List.of(new Version("32.8.3", "32.8.3", null))),
        Map.entry("excalidraw", List.of(new Version("latest", "latest", null))),
        Map.entry("stirling-pdf", List.of(new Version("3.6.0", "3.6.0", null))),
        Map.entry("it-tools", List.of(new Version("2024.10.22-7ca5933", "2024.10.22-7ca5933", null))),
        Map.entry("postgres", List.of(new Version("16-alpine", "16-alpine", null))),
        Map.entry("mariadb", List.of(new Version("11.4", "11.4", null))),
        Map.entry("mongo", List.of(new Version("8.0", "8.0", null))),
        Map.entry("influxdb", List.of(new Version("2.7", "2.7", null))),
        Map.entry("memcached", List.of(new Version("1.6-alpine", "1.6-alpine", null))),
        Map.entry("httpd", List.of(new Version("2.4-alpine", "2.4-alpine", null))),
        Map.entry("adminer", List.of(new Version("5", "5", null))),
        Map.entry("phpmyadmin", List.of(new Version("5-apache", "5-apache", null))),
        Map.entry("uptime-kuma", List.of(new Version("1", "1", null))),
        Map.entry("gitea", List.of(new Version("1.24", "1.24", null))),
        Map.entry("registry", List.of(new Version("2", "2", null))),
        Map.entry("rabbitmq", List.of(new Version("4-management", "4-management", null))),
        Map.entry("nginx", List.of(
            new Version("1.29-alpine", "1.29 (Alpine)", "最新稳定线，镜像约 50MB"),
            new Version("1.27-alpine", "1.27 (Alpine)", "上一个稳定线"),
            new Version("1.29", "1.29 (Debian)", "体积更大但工具齐全"))),
        Map.entry("caddy", List.of(
            new Version("2-alpine", "2.x (Alpine)", "最新稳定线，镜像约 45MB"),
            new Version("2.9-alpine", "2.9 (Alpine)", "2.9 稳定线"),
            new Version("2", "2.x (Debian)", "完整基础镜像"))),
        Map.entry("openresty", List.of(
            new Version("1.27-alpine", "1.27 (Alpine)", "当前稳定线"),
            new Version("1.25-alpine", "1.25 (Alpine)", "上一个稳定线"))),
        Map.entry("wordpress", List.of(
            new Version("6-php8.3-apache", "6.x (PHP 8.3)", "推荐"),
            new Version("6-php8.2-apache", "6.x (PHP 8.2)", "兼容旧插件"))),
        Map.entry("mysql", List.of(
            new Version("8.4", "MySQL 8.4 LTS", "长期支持版，推荐"),
            new Version("9.1", "MySQL 9.1", "创新版本，特性新但支持期短"),
            new Version("8.0", "MySQL 8.0", "旧版，仅兼容存量环境"))),
        Map.entry("redis", List.of(
            new Version("7-alpine", "Redis 7", "稳定版"),
            new Version("7.4-alpine", "Redis 7.4", "7.x 最新小版本"))),
        Map.entry("nodejs", List.of(
            new Version("22-alpine", "Node.js 22 LTS", "当前长期支持版"),
            new Version("20-alpine", "Node.js 20 LTS", "上一个长期支持版"))),
        Map.entry("python", List.of(
            new Version("3.12-slim", "Python 3.12", "当前稳定版"),
            new Version("3.11-slim", "Python 3.11", "上一个稳定版"))),
        Map.entry("golang", List.of(
            new Version("1.24-alpine", "Go 1.24", "当前稳定版"),
            new Version("1.23-alpine", "Go 1.23", "上一个稳定版"))),
        Map.entry("dotnet", List.of(
            new Version("9.0", ".NET 9", "当前版本"),
            new Version("8.0", ".NET 8 LTS", "长期支持版"))),
        Map.entry("java", List.of(
            new Version("21-jdk", "OpenJDK 21 LTS", "当前长期支持版"),
            new Version("17-jdk", "OpenJDK 17 LTS", "上一个长期支持版"))),
        Map.entry("php", List.of(
            new Version("8.3-fpm-alpine", "PHP 8.3", "当前稳定版"),
            new Version("8.2-fpm-alpine", "PHP 8.2", "上一个稳定版"))),
        Map.entry("jumpserver", List.of(
            new Version("v4", "v4", "当前主版本"),
            new Version("v3", "v3", "旧版，仅兼容存量环境"))),
        Map.entry("qlpanel", List.of(
            new Version("latest", "最新版", "跟随 latest"))),
        Map.entry("dataease", List.of(
            new Version("v2", "v2", "当前主版本"))),
        Map.entry("zabbix-proxy", List.of(
            new Version("7.0-alpine", "7.0", "当前主版本"),
            new Version("6.4-alpine", "6.4 LTS", "长期支持版"))),
        Map.entry("ollama", List.of(
            new Version("latest", "最新版", "跟随 latest"))),
        Map.entry("deepseek-harness", List.of(
            new Version("latest", "最新版", "跟随 latest"))),
        Map.entry("hermes-agent", List.of(
            new Version("latest", "最新版", "跟随 latest"))),
        Map.entry("openclaw", List.of(
            new Version("latest", "最新版", "跟随 latest"))),
        Map.entry("frps", List.of(
            new Version("v0.61", "v0.61", "当前稳定版"),
            new Version("v0.58", "v0.58", "旧版"))),
        Map.entry("frpc", List.of(
            new Version("v0.61", "v0.61", "当前稳定版"),
            new Version("v0.58", "v0.58", "旧版"))),
        Map.entry("openlist", List.of(
            new Version("latest", "最新版", "跟随 latest"))),
        Map.entry("ddns-go", List.of(
            new Version("latest", "最新版", "跟随 latest")))
    );

    /**
     * 应用 key → 镜像仓库名。key 与仓库名一致的不用登记。
     *
     * <p>仓库名写死在这里，用户只能选 tag —— 否则等于让前端指定任意镜像。
     */
    private static final Map<String, String> REPO = Map.ofEntries(
        Map.entry("jenkins", "jenkins/jenkins"),
        Map.entry("n8n", "n8nio/n8n"),
        Map.entry("grafana", "grafana/grafana"),
        Map.entry("prometheus", "prom/prometheus"),
        Map.entry("beszel", "henrygd/beszel"),
        Map.entry("ntfy", "binwiederhier/ntfy"),
        Map.entry("open-webui", "ghcr.io/open-webui/open-webui"),
        Map.entry("qdrant", "qdrant/qdrant"),
        Map.entry("meilisearch", "getmeili/meilisearch"),
        Map.entry("memos", "neosmemo/memos"),
        Map.entry("nocodb", "nocodb/nocodb"),
        Map.entry("drawio", "jgraph/drawio"),
        Map.entry("excalidraw", "excalidraw/excalidraw"),
        Map.entry("stirling-pdf", "stirlingtools/stirling-pdf"),
        Map.entry("it-tools", "corentinth/it-tools"),
        Map.entry("openresty", "openresty/openresty"),
        Map.entry("wordpress", "wordpress"),
        Map.entry("nodejs", "node"),
        Map.entry("python", "python"),
        Map.entry("golang", "golang"),
        Map.entry("dotnet", "mcr.microsoft.com/dotnet/aspnet"),
        Map.entry("java", "eclipse-temurin"),
        Map.entry("php", "php"),
        Map.entry("jumpserver", "jumpserver/jms_all"),
        Map.entry("qlpanel", "whyour/qinglong"),
        Map.entry("dataease", "dataease/dataease"),
        Map.entry("zabbix-proxy", "zabbix/zabbix-proxy-sqlite3"),
        Map.entry("ollama", "ollama/ollama"),
        Map.entry("openclaw", "openclaw/openclaw"),
        Map.entry("frps", "snowdreamtech/frps"),
        Map.entry("frpc", "snowdreamtech/frpc"),
        Map.entry("openlist", "openlistteam/openlist"),
        Map.entry("uptime-kuma", "louislam/uptime-kuma"),
        Map.entry("gitea", "gitea/gitea"),
        Map.entry("ddns-go", "jeessy/ddns-go")
    );

    /** 按 key 找应用；找不到返回 null。 */
    public static App find(String key) {
        if (key == null) {
            return null;
        }
        for (App a : CATALOG) {
            if (a.key().equals(key)) {
                return a;
            }
        }
        return null;
    }

    /** 某应用的可用版本；没有登记时返回空列表。 */
    public static List<Version> versionsOf(String key) {
        return VERSIONS.getOrDefault(key, List.of());
    }

    /** 校验一个 tag 是否在该应用的可用版本里；不在就返回 null。 */
    public static Version findVersion(String key, String tag) {
        for (Version v : versionsOf(key)) {
            if (v.tag().equals(tag)) {
                return v;
            }
        }
        return null;
    }

    /** 完整镜像名：{@code 仓库:tag}。仓库名由目录决定，tag 由用户选。 */
    public static String imageOf(App app, String tag) {
        return REPO.getOrDefault(app.key(), app.key()) + ":" + tag;
    }
}
