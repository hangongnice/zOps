package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class K3sInstallation {
    record NodeInput(Long hostId, String nodeName, String address, String interfaceName, String externalAddress,
                     String precheckHash) {
        NodeInput(Long id, String name, String ip) { this(id,name,ip,null,null,null); }
    }
    record Plan(String requestId, String name, Long controllerId, boolean allowServerWorkloads, List<NodeInput> nodes,
                String networkMode, String precheckHash) {
        Plan(String id,String name,Long controller,boolean allow,List<NodeInput> nodes) {
            this(id,name,controller,allow,nodes,null,null);
        }
    }
    record NodeView(long hostId, String nodeName, String address, String role, String state, String message, int attempts,
                    String interfaceName, String externalAddress, String externalSource, String networkState, String precheckHash) {}
    record JobView(String id, String name, long controllerId, boolean allowServerWorkloads, String version,
                   String state, List<NodeView> nodes, Instant createdAt, Long teamId, boolean cancelled,
                   Integer networkVersion, String networkMode, String joinEndpoint, List<String> tlsSans) {}
    record Finding(String stage, Long hostId, String code, String state, String message) {}
    record Check(boolean ready, List<NodeView> nodes, boolean canSubmit, String precheckHash,
                 String networkMode, String joinEndpoint, List<String> tlsSans, List<Finding> checks,
                 List<String> blockingReasons) {}
    record Options(boolean enabled, String version, List<String> networkModes, int networkVersion) {}
    @org.springframework.beans.factory.annotation.Value("${aiops.k8s.network-modes:PRIVATE,VPN,PUBLIC_WG}")
    private String enabledModes = "PRIVATE,VPN,PUBLIC_WG";
    private List<String> modes() {
        var enabled = Arrays.stream(enabledModes.split(",")).map(String::strip).toList();
        return K3sNetwork.MODES.stream().filter(enabled::contains).toList();
    }
    private static List<String> sans(K3sJob job) {
        return job.tlsSans==null ? List.of() : List.of(job.tlsSans.split(","));
    }
    private record Prepared(K3sJob job, List<K3sNode> nodes) {}
    private final K3sJobRepo jobs;
    private final K3sNodeRepo nodes;
    private final K3sRemote remote;
    private final ManagedExecutor managed;
    private final SystemConfigService config;
    private final SecurityService crypto;
    private final TransactionTemplate tx;
    private final SecureRandom random = new SecureRandom();
    private final ExecutorService checks = new ThreadPoolExecutor(4, 4, 0L, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(96), Thread.ofVirtual().name("k3s-check-", 0).factory());

    @jakarta.annotation.PreDestroy void stopChecks() { checks.shutdownNow(); }
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    K3sInstallation(K3sJobRepo jobs, K3sNodeRepo nodes, K3sRemote remote, ManagedExecutor managed,
                    SystemConfigService config, SecurityService crypto, TransactionTemplate tx) {
        this.jobs = jobs;
        this.nodes = nodes;
        this.remote = remote;
        this.managed = managed;
        this.config = config;
        this.crypto = crypto;
        this.tx = tx;
    }

    Options options() { return new Options(managed.isEnabled(), K3sRemote.VERSION, modes(), 2); }

    private Prepared prepare(Plan plan, SysUser user, boolean create) {
        if (plan == null || plan.name == null || plan.name.isBlank() || plan.name.strip().length() > 80
            || plan.name.chars().anyMatch(Character::isISOControl)) throw new BizException(400, "请填写 1 至 80 字的任务名称");
        if (plan.nodes == null || plan.nodes.isEmpty() || plan.nodes.size() > 24 || plan.controllerId == null)
            throw new BizException(400, "请选择一个控制节点，每次最多安装 24 台主机");
        if (plan.nodes.size() == 1 && !plan.allowServerWorkloads) throw new BizException(400, "单节点集群需要允许控制节点运行业务");
        var job = new K3sJob();
        job.id = !create ? UUID.randomUUID().toString() : plan.requestId;
        if (job.id == null || !job.id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new BizException(400, "安装请求编号格式无效，请重新提交");
        job.name = plan.name.strip();
        job.edition = config.deploymentMode();
        job.ownerId = user.getId();
        job.controllerId = plan.controllerId;
        job.allowServerWorkloads = plan.allowServerWorkloads;
        job.version = K3sRemote.VERSION;
        job.createdAt = Instant.now();
        job.networkVersion = 2;
        job.networkMode = plan.networkMode == null ? "PRIVATE" : plan.networkMode;
        if (!modes().contains(job.networkMode)) throw new BizException(409,"此实例暂未开放所选网络模式");
        var picked = new ArrayList<K3sNode>();
        var ids = new HashSet<Long>();
        var names = new HashSet<String>();
        var ips = new HashSet<String>();
        for (NodeInput input : plan.nodes) {
            var n = checkedNode(job, input, user);
            if (!ids.add(n.hostId) || !names.add(n.nodeName) || !ips.add(n.address))
                throw new BizException(400, "所选主机、节点名称和节点地址必须分别唯一");
            if (picked.isEmpty()) job.teamId = n.teamId;
            if (!Objects.equals(job.teamId, n.teamId)) throw new BizException(400, "请在同一团队或个人主机范围内创建集群");
            picked.add(n);
        }
        if (!ids.contains(job.controllerId)) throw new BizException(400, "控制节点必须来自本次选择的主机");
        K3sNetwork.configure(job, picked);
        StringBuilder key = new StringBuilder(job.name);
        picked.stream().sorted(Comparator.comparing(n -> n.hostId)).forEach(n ->
            key.append('\n').append(K3sNetwork.binding(job,n)));
        job.planHash = K3sNetwork.digest(key.toString());
        return new Prepared(job, picked);
    }

    private K3sNode checkedNode(K3sJob job, NodeInput input, SysUser user) {
        if (input == null || input.hostId == null || input.hostId <= 0 || input.nodeName == null
            || !input.nodeName.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))
            throw new BizException(400, "节点名称限 1 至 63 个小写字母、数字或短横线，首尾需为字母或数字");
        validateAddress(input.address);
        Host host = remote.authorized(input.hostId, user.getUsername());
        var n = new K3sNode();
        n.jobId = job.id;
        n.hostId = n.claimedHostId = input.hostId;
        n.nodeName = input.nodeName;
        n.address = input.address;
        n.interfaceName = input.interfaceName;
        n.externalAddress = input.externalAddress;
        n.networkState = job.networkVersion == null ? null : "PENDING";
        K3sNetwork.validate(job,n);
        n.teamId = host.getTeamId();
        n.fingerprint = host.getHostKeyFp();
        mark(n, "QUEUED", "等待安装");
        return n;
    }

    static void validateAddress(String ip) {
        if (!K3sNetworkDiscovery.validIp(ip))
            throw new BizException(400, "请输入主机网卡实际使用的 IPv4 地址");
    }

    Check precheck(Plan plan, SysUser user) {
        return checkNodes(prepare(plan, user, false), user);
    }

    private Check checkNodes(Prepared p, SysUser user) {
        Set<Long> occupied = new HashSet<>();
        for (var n : nodes.findByClaimedHostIdIn(p.nodes.stream().map(x -> x.hostId).toList())) {
            if (!p.job.id.equals(n.jobId)) occupied.add(n.hostId);
        }
        var tasks = new ArrayList<Callable<String>>();
        for (var n : p.nodes) tasks.add(() -> {
            if (occupied.contains(n.hostId)) return "此主机已由其他安装任务占用";
            try {
                remote.verifyNetwork(p.job,n,p.nodes,user.getUsername());
                remote.check(p.job,n,user.getUsername());
                return null;
            }
            catch (BizException e) { return e.getMessage(); }
        });
        var results = new ArrayList<NodeView>();
        try {
            var futures = checks.invokeAll(tasks, 85, TimeUnit.SECONDS);
            for (int i = 0; i < futures.size(); i++) {
                var future = futures.get(i);
                String error;
                try { error = future.get(); }
                catch (CancellationException e) { error = "本轮预检超时，请核对主机连接后重新检查"; }
                catch (ExecutionException e) { error = "主机预检未完成，请重新测试连接"; }
                var n = p.nodes.get(i);
                results.add(new NodeView(n.hostId, n.nodeName, n.address, p.job.controllerId.equals(n.hostId) ? "SERVER" : "AGENT",
                    error == null ? "READY" : "FAILED", error == null ? "本机及路由检查通过" : error, 0, n.interfaceName, n.externalAddress,
                    n.externalSource, n.networkState, null));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(503, "预检已中断，请重新检查");
        } catch (RejectedExecutionException e) {
            throw new BizException(429, "正在检查的主机较多，请稍后重试");
        }
        var checks = new ArrayList<Finding>();
        var blockers = new ArrayList<String>();
        for (var row:results) {
            boolean ok = row.state.equals("READY");
            checks.add(new Finding("HOST",row.hostId,ok ? "HOST_READY" : "HOST_REJECTED",
                ok ? "PASSED" : "FAILED",row.message));
            if (!ok) blockers.add(row.nodeName+"："+row.message);
        }
        if (p.nodes.size()>1) {
            checks.add(new Finding("JOIN",p.job.controllerId,"API_TLS","PENDING","控制节点启动后，从各工作节点核验加入入口与 CA"));
            checks.add(new Finding("NETWORK",null,"CNI","PENDING","路由检查不代表跨节点业务已互通，安装后仍需验证"));
        }
        boolean ok = blockers.isEmpty() && !results.isEmpty();
        return new Check(ok,results,ok,p.job.planHash,p.job.networkMode,p.job.joinEndpoint,sans(p.job),checks,blockers);
    }

    JobView create(Plan plan, SysUser user) {
        // A retry of a pre-V126 request must use its original identity, even for old public NICs.
        if (plan != null && plan.requestId != null && plan.networkMode == null && plan.nodes != null) {
            var old = jobs.findById(plan.requestId).orElse(null);
            if (old != null && old.networkVersion == null) {
                var rows = accessible(owned(plan.requestId,user,false),user);
                if (!old.name.equals(plan.name == null ? "" : plan.name.strip()) || !old.controllerId.equals(plan.controllerId)
                    || old.allowServerWorkloads != plan.allowServerWorkloads || plan.nodes.size()!=rows.size()
                    || !rows.stream().allMatch(n -> plan.nodes.stream().anyMatch(input -> input != null &&
                        n.hostId.equals(input.hostId) && n.nodeName.equals(input.nodeName) && n.address.equals(input.address)
                        && input.externalAddress == null && input.interfaceName == null
                        && n.fingerprint.equals(remote.authorized(n.hostId,user.getUsername()).getHostKeyFp())))) throw conflict();
                return view(old,rows);
            }
        }
        var p = prepare(plan, user, true);
        var old = jobs.findById(p.job.id);
        if (old.isPresent()) return existing(p.job, old.get(), user);
        if (plan.networkMode != null && !p.job.planHash.equals(plan.precheckHash))
            throw new BizException(409, "安装计划或主机身份已变化，请重新检查主机条件");
        var checked = checkNodes(p, user);
        if (!checked.canSubmit) throw new BizException(409,String.join("；",checked.blockingReasons));
        byte[] token = new byte[32];
        random.nextBytes(token);
        p.job.agentSecret = crypto.encrypt(HexFormat.of().formatHex(token));
        Arrays.fill(token, (byte) 0);
        try {
            return tx.execute(status -> {
                entityManager.persist(p.job);
                entityManager.flush();
                nodes.saveAllAndFlush(p.nodes);
                return view(p.job, p.nodes);
            });
        } catch (DataIntegrityViolationException | jakarta.persistence.PersistenceException e) {
            return jobs.findById(p.job.id).map(j -> existing(p.job, j, user)).orElseThrow(K3sInstallation::conflict);
        }
    }

    private JobView existing(K3sJob plan, K3sJob saved, SysUser user) {
        if (plan.ownerId.equals(saved.ownerId) && plan.edition.equals(saved.edition) && plan.planHash.equals(saved.planHash))
            return get(saved.id, user);
        throw conflict();
    }
    private static BizException conflict() { return new BizException(409, "请求编号、节点或主机已被其他安装任务使用"); }
    private K3sJob owned(String id, SysUser user, boolean lock) {
        var found = lock ? jobs.lock(id) : jobs.findById(id);
        return found.filter(j -> j.ownerId.equals(user.getId()) && j.edition.equals(config.deploymentMode()))
            .orElseThrow(() -> new BizException(404, "安装任务不存在或当前账号无权查看"));
    }
    private List<K3sNode> accessible(K3sJob j, SysUser user) {
        var all = nodes.findByJobIdOrderById(j.id);
        for (var n : all) {
            Host h = managed.require(n.hostId, user.getUsername());
            if (!Objects.equals(j.teamId, h.getTeamId())) throw new BizException(403, "主机归属发生变化，请核对安装范围");
        }
        return all;
    }

    JobView get(String id, SysUser user) {
        var job = owned(id, user, false);
        return view(job, accessible(job, user));
    }

    List<Finding> verifyTransport(String id, SysUser user) {
        var j = owned(id,user,false);
        var all = accessible(j,user).stream().filter(n -> !"CANCELLED".equals(n.state)).toList();
        if (j.networkVersion == null || all.isEmpty() || all.stream().anyMatch(n -> !"READY".equals(n.state)))
            throw new BizException(409,"请在新版安装任务的全部节点就绪后再核验网络");
        var controller=server(j,all);
        var tasks = new ArrayList<Callable<Finding>>();
        for (var n:all) tasks.add(() -> {
            String name = user.getUsername();
            remote.verifyNetwork(j,n,all,name);
            if (!remote.ready(j,controller,n,name))
                return new Finding("NETWORK",n.hostId,"NOT_READY","FAILED","节点身份、地址或 Ready 状态已变化");
            if (all.size()==1) return new Finding("NETWORK",n.hostId,"SINGLE","PASSED","单节点已就绪，无跨节点链路");
            return switch (remote.transport(j,n,all.size()-1,name)) {
                case "HANDSHAKES" -> new Finding("NETWORK",n.hostId,"HANDSHAKES","PASSED","已观察到近期 WireGuard 对端握手");
                case "ROUTES" -> new Finding("NETWORK",n.hostId,"ROUTES","PASSED","已观察到 Flannel 跨节点路由");
                default -> new Finding("NETWORK",n.hostId,"NO_EVIDENCE","PENDING","尚无充分的传输证据，请核对路由、端口及节点工具");
            };
        });
        var result = new ArrayList<Finding>();
        try {
            var futures=checks.invokeAll(tasks,85,TimeUnit.SECONDS);
            for (int i=0;i<futures.size();i++) {
                try { result.add(futures.get(i).get()); }
                catch (CancellationException | ExecutionException ex) {
                    result.add(new Finding("NETWORK",all.get(i).hostId,"UNCERTAIN","PENDING",
                        ex.getCause() instanceof BizException b ? b.getMessage() : "无法核验，请检查连接与授权"));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(503,"网络核验已中断");
        } catch (RejectedExecutionException e) {
            throw new BizException(429,"请稍后重试");
        }
        return result;
    }

    List<JobView> list(SysUser user) {
        var result = new ArrayList<JobView>();
        for (var j : jobs.findByOwnerIdAndEditionOrderByCreatedAtDesc(user.getId(), config.deploymentMode())) {
            try { result.add(view(j, accessible(j, user))); }
            catch (BizException e) { if (e.getCode() != 403 && e.getCode() != 404) throw e; }
        }
        return result;
    }

    private Optional<K3sNode> matchingAgent(K3sJob job, List<K3sNode> all, K3sNode candidate) {
        for (var old : all) {
            if (old.hostId.equals(candidate.hostId) && !job.controllerId.equals(old.hostId)
                && old.nodeName.equals(candidate.nodeName) && old.address.equals(candidate.address)
                && Objects.equals(old.externalAddress,candidate.externalAddress)
                && Objects.equals(old.interfaceName,candidate.interfaceName)
                && old.fingerprint.equals(candidate.fingerprint) && !old.state.equals("CANCELLED")) return Optional.of(old);
            if (old.hostId.equals(candidate.hostId) || old.nodeName.equals(candidate.nodeName) || old.address.equals(candidate.address)
                || (candidate.externalAddress != null && (candidate.externalAddress.equals(old.externalAddress) || candidate.externalAddress.equals(old.address)))
                || candidate.address.equals(old.externalAddress))
                throw conflict();
        }
        return Optional.empty();
    }
    private K3sNode joinCandidate(String id, NodeInput input, SysUser user) {
        var j = owned(id, user, false);
        var n = checkedNode(j, input, user);
        if (!Objects.equals(j.teamId, n.teamId)) throw new BizException(400, "请选择与控制节点同属一个范围的主机");
        var all = accessible(j, user);
        remote.authorized(j.controllerId, user.getUsername());
        var existing = matchingAgent(j, all, n);
        if (existing.isPresent()) return existing.get();
        if (j.networkVersion!=null && !modes().contains(j.networkMode)) throw new BizException(409,"此网络模式暂不允许扩容");
        if (j.cancelled || !server(j, all).state.equals("READY") || all.size() >= 24)
            throw new BizException(409, "请先确认安装任务开放且控制节点已就绪");
        if (nodes.findByClaimedHostIdIn(List.of(n.hostId)).stream().anyMatch(old -> !id.equals(old.jobId))) throw conflict();
        return n;
    }
    private void verifyJoin(K3sJob j, K3sNode n, SysUser user) {
        var peers = new ArrayList<>(accessible(j,user));
        peers.add(n);
        if (j.networkVersion == null) {
            remote.check(j,n,user.getUsername());
            return;
        }
        var work = new ArrayList<Callable<Void>>();
        for (var peer : peers) {
            if ("CANCELLED".equals(peer.state)) continue;
            work.add(() -> {
                remote.verifyNetwork(j,peer,peers,user.getUsername());
                if (peer==n) remote.check(j,n,user.getUsername());
                return null;
            });
        }
        try {
            for (var task:checks.invokeAll(work,85,TimeUnit.SECONDS)) task.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(503,"扩容预检已中断");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof BizException b) throw b;
            throw new BizException(502,"无法核对扩容网络条件");
        } catch (RejectedExecutionException | CancellationException e) {
            throw new BizException(503,"扩容预检超时或繁忙，请稍后重试");
        }
    }
    NodeView checkJoin(String id, NodeInput input, SysUser user) {
        var j = owned(id, user, false);
        var n = joinCandidate(id, input, user);
        if (n.id != null) throw new BizException(409, "该节点已在安装任务中，请查看节点进度");
        try {
            verifyJoin(j,n,user);
            mark(n, "READY", "主机满足加入条件");
        } catch (BizException e) { mark(n, "FAILED", e.getMessage()); }
        return nodeView(j, n);
    }
    JobView join(String id, NodeInput input, SysUser user) {
        var j = owned(id, user, false);
        var n = joinCandidate(id, input, user);
        if (n.id != null) return get(id, user);
        if (j.networkVersion!=null && (input.interfaceName!=null || !"PRIVATE".equals(j.networkMode) || input.precheckHash!=null)
            && !K3sNetwork.binding(j,n).equals(input.precheckHash))
            throw new BizException(409,"节点信息已变化，请重新预检");
        verifyJoin(j,n,user);
        try {
            return tx.execute(status -> {
                var locked = owned(id, user, true);
                var all = nodes.findByJobIdOrderById(id);
                if (matchingAgent(locked, all, n).isPresent()) return view(locked, all);
                if (locked.cancelled || all.size() >= 24 || !server(locked, all).state.equals("READY"))
                    throw new BizException(409, "请确认控制节点已就绪、任务仍开放且节点总数小于 24");
                nodes.saveAndFlush(n);
                return view(locked, nodes.findByJobIdOrderById(id));
            });
        } catch (DataIntegrityViolationException e) { throw conflict(); }
    }

    JobView retry(String id, long hostId, SysUser user) {
        return tx.execute(status -> {
            var job = owned(id, user, true);
            var all = accessible(job, user);
            var n = all.stream().filter(v -> v.hostId == hostId).findFirst().orElseThrow(() -> new BizException(404, "节点不在任务中"));
            remote.authorized(hostId, user.getUsername());
            if (job.cancelled || !Set.of("FAILED","UNKNOWN","BLOCKED").contains(n.state)
                || (!job.controllerId.equals(hostId) && !server(job, all).state.equals("READY")))
                throw new BizException(409, "当前节点状态不支持重试，请先核对控制节点");
            mark(n, "QUEUED", "准备核对已有安装并重试");
            nodes.save(n);
            return view(job, all);
        });
    }

    JobView cancel(String id, SysUser user) {
        return tx.execute(status -> {
            var job = owned(id, user, true);
            var all = accessible(job, user);
            if (!job.cancelled && all.stream().noneMatch(n -> n.state.equals("QUEUED") || n.state.equals("BLOCKED")))
                throw new BizException(409, "没有等待安装的节点");
            job.cancelled = true;
            for (var n : all) if (n.state.equals("QUEUED") || n.state.equals("BLOCKED")) {
                if (n.attempts == 0) n.claimedHostId = null;
                mark(n, "CANCELLED", "已取消等待中的安装");
            }
            nodes.saveAll(all);
            jobs.save(job);
            return view(job, all);
        });
    }
    static K3sNode server(K3sJob j, List<K3sNode> all) {
        return all.stream().filter(n -> n.hostId.equals(j.controllerId)).findFirst().orElseThrow();
    }
    static void mark(K3sNode n, String state, String message) {
        n.state = state;
        n.message = message;
        n.changedAt = Instant.now();
    }
    static NodeView nodeView(K3sJob j, K3sNode n) {
        return new NodeView(n.hostId,n.nodeName,n.address,j.controllerId.equals(n.hostId) ? "SERVER" : "AGENT",
            n.state,n.message,n.attempts,n.interfaceName,n.externalAddress,n.externalSource,n.networkState,
            n.id==null && "READY".equals(n.state) ? K3sNetwork.binding(j,n) : null);
    }
    static JobView view(K3sJob j, List<K3sNode> all) {
        var states = all.stream().map(n -> n.state).toList();
        String state;
        if (states.contains("RUNNING") || states.contains("VERIFYING")) state = "RUNNING";
        else if (j.cancelled) state = "CANCELLED";
        else if (states.contains("QUEUED")) state = "QUEUED";
        else if (states.stream().allMatch("READY"::equals)) state = "READY";
        else state = states.contains("READY") ? "PARTIAL" : "FAILED";
        return new JobView(j.id, j.name, j.controllerId, j.allowServerWorkloads, j.version, state,
            all.stream().map(n -> nodeView(j, n)).toList(), j.createdAt, j.teamId, j.cancelled, j.networkVersion, j.networkMode, j.joinEndpoint, sans(j));
    }
}
