package com.aiops.k8s;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.config.DistributedLeaseService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamRole;
import com.aiops.user.SysUser;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.*;

@Service
public class KubeWorkloads {
    public record Request(
            String namespace,
            String name,
            String kind,
            String image,
            Integer replicas,
            Integer cpuMillis,
            Integer memoryMi,
            String nodeName,
            String nodeUid,
            String nodeLabelKey,
            String nodeLabelValue,
            String reason,
            String requestId) {}

    public record View(
            Long id,
            Request request,
            String status,
            String detail,
            String operator,
            String approver,
            Instant createdAt,
            String resourceUid,
            boolean canApprove,
            boolean canCancel,
            List<Map<String, Object>> pods,
            List<Map<String, Object>> events) {}

    static final List<String> ACTIVE = List.of("PENDING", "EXECUTING", "VERIFYING", "UNKNOWN");
    private final KubeWorkloadRepo repo;
    private final KubeClusters clusters;
    private final KubeResources resources;
    private final KubeApi api;
    private final ManagedExecutor managed;
    private final UserRepositories.UserRepo users;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final AuditQueryService audit;
    private final DistributedLeaseService leases;
    private final List<String> images;

    public KubeWorkloads(
            KubeWorkloadRepo repo,
            KubeClusters clusters,
            KubeResources resources,
            KubeApi api,
            ManagedExecutor managed,
            UserRepositories.UserRepo users,
            TransactionTemplate tx,
            ObjectMapper json,
            AuditQueryService audit,
            ObjectProvider<DistributedLeaseService> leases,
            @Value("${aiops.k8s.workload-images:}") String images) {
        this.repo = repo;
        this.clusters = clusters;
        this.resources = resources;
        this.api = api;
        this.managed = managed;
        this.users = users;
        this.tx = tx;
        this.json = json;
        this.audit = audit;
        this.leases = leases.getIfAvailable();
        this.images =
                Arrays.stream(images.split(","))
                        .map(String::strip)
                        .filter(s -> !s.isEmpty())
                        .distinct()
                        .toList();
    }

    public Map<String, Object> policy(long cid, String ns, SysUser actor) {
        var c = clusters.require(cid, actor, false);
        writable(c, ns, actor);
        return Map.of(
                "allowedImages",
                allowedImages(c, ns),
                "nodes",
                resources.rawList(c, "nodes", null).stream()
                        .map(n -> KubeResources.project("nodes", n))
                        .toList());
    }

    List<String> allowedImages(KubeStore.Cluster c, String ns) {
        var namespaceImages = clusters.allowedWorkloadImages(c, ns);
        return namespaceImages.stream()
                .filter(image -> images.isEmpty() || images.contains(image))
                .toList();
    }

    private void requireImage(KubeStore.Cluster c, Request r) {
        if (!allowedImages(c, r.namespace).contains(r.image))
            throw new BizException(403, "此镜像已不在命名空间可用目录中，请联系集群管理者维护权限页的可用镜像目录");
    }

    private void writable(KubeStore.Cluster c, String ns, SysUser actor) {
        if (!managed.isEnabled() || !c.nodeRead || !clusters.canCreateWorkloads(c, actor, ns))
            throw new BizException(403, "未授予此命名空间的工作负载创建及节点读取权限");
    }

    private void validate(Request r) {
        if (r == null) throw new BizException(400, "请提供结构化草案");
        KubeApi.check(r.namespace, KubeApi.LABEL, "命名空间");
        KubeApi.check(r.name, KubeApi.LABEL, "工作负载名称");
        KubeApi.check(r.nodeName, KubeApi.RESOURCE_NAME, "节点名称");
        KubeApi.check(r.nodeUid, KubeApi.ID, "节点UID");
        KubeApi.check(r.requestId, KubeApi.ID, "请求标识");
        if (r.requestId.length() > 80
                || !("Deployment".equals(r.kind) || "Job".equals(r.kind))
                || !KubeImages.valid(r.image)) throw new BizException(400, "请选择已开放的类型和镜像");
        if (r.replicas == null
                || r.replicas < 1
                || r.replicas > 3
                || ("Job".equals(r.kind) && r.replicas != 1)
                || r.cpuMillis == null
                || r.cpuMillis < 50
                || r.cpuMillis > 1000
                || r.memoryMi == null
                || r.memoryMi < 32
                || r.memoryMi > 1024) throw new BizException(400, "副本或资源配额超出允许范围");
        if (r.nodeLabelKey == null
                || r.nodeLabelKey.length() > 253
                || r.nodeLabelValue == null
                || r.nodeLabelValue.length() > 63
                || r.reason == null
                || r.reason.isBlank()
                || r.reason.length() > 320) throw new BizException(400, "请提供真实节点标签和1至320字申请原因");
    }

    private Request request(KubeWorkloadRecord s) {
        return json.readValue(s.draft, Request.class);
    }

    private String plural(Request r) {
        return "Job".equals(r.kind) ? "jobs" : "deployments";
    }

    private void checkNode(KubeStore.Cluster c, Request r, boolean forScheduling) {
        if (!c.nodeRead) throw new BizException(403, "当前连接未授予读取节点的权限");
        var nodes = resources.rawList(c, "nodes", null);
        long matches = 0;
        JsonNode selected = null;
        for (var n : nodes) {
            var m = KubeResources.meta(n);
            if (r.nodeLabelValue.equals(m.path("labels").path(r.nodeLabelKey).asString(null)))
                matches++;
            if (r.nodeName.equals(KubeResources.val(m, "name"))) selected = n;
        }
        if (selected == null
                || !r.nodeUid.equals(KubeResources.val(KubeResources.meta(selected), "uid")))
            throw new BizException(409, "目标节点已删除或重建，请重新核对节点身份");
        if (!forScheduling) return;
        if (matches != 1
                || !r.nodeLabelValue.equals(
                        KubeResources.meta(selected)
                                .path("labels")
                                .path(r.nodeLabelKey)
                                .asString(null)))
            throw new BizException(409, "目标节点UID或唯一标签已变化，请重新选择节点");
        if (selected.path("spec").path("unschedulable").asBoolean(false))
            throw new BizException(409, "目标节点已禁止调度");
        boolean ready = false;
        for (var cond : selected.path("status").path("conditions"))
            if ("Ready".equals(KubeResources.val(cond, "type"))
                    && "True".equals(KubeResources.val(cond, "status"))) ready = true;
        if (!ready) throw new BizException(409, "目标节点尚未就绪");
    }

    private KubeWorkloadRecord find(KubeStore.Cluster c, long id) {
        var s =
                repo.findById(id)
                        .filter(v -> v.clusterId.equals(c.id) && v.binding == c.binding)
                        .orElseThrow(() -> new BizException(404, "工作负载申请不存在"));
        clusters.permission(c, s.namespace);
        return s;
    }

    private boolean approveable(KubeStore.Cluster c, KubeWorkloadRecord s, SysUser actor) {
        return managed.isEnabled()
                && c.nodeRead
                && "PENDING".equals(s.status)
                && s.createdAt.plusSeconds(86400).isAfter(Instant.now())
                && clusters.canCreateWorkloads(c, actor, s.namespace)
                && (c.teamId == null
                        ? s.actorId.equals(actor.getId())
                        : !s.actorId.equals(actor.getId())
                                && clusters.role(c, actor) == TeamRole.ADMIN);
    }

    private View view(KubeStore.Cluster c, KubeWorkloadRecord s, SysUser actor) {
        return view(c, s, actor, List.of(), List.of());
    }

    private View view(
            KubeStore.Cluster c,
            KubeWorkloadRecord s,
            SysUser actor,
            List<Map<String, Object>> pods,
            List<Map<String, Object>> events) {
        boolean cancel =
                "PENDING".equals(s.status)
                        && (s.actorId.equals(actor.getId())
                                || clusters.role(c, actor) == TeamRole.ADMIN);
        return new View(
                s.id,
                request(s),
                s.status,
                s.detail,
                s.operator,
                s.approver,
                s.createdAt,
                s.resourceUid,
                approveable(c, s, actor),
                cancel,
                pods,
                events);
    }

    private void state(
            KubeStore.Cluster c,
            KubeWorkloadRecord s,
            String status,
            String detail,
            SysUser actor) {
        if (s.id != null && !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            tx.executeWithoutResult(unused -> {
                var locked = clusters.unchanged(c, actor);
                var latest = find(locked,s.id);
                if (!latest.status.equals(s.status) || !latest.marker.equals(s.marker))
                    throw new BizException(409,"申请状态已变化，请刷新核实");
                state(locked,s,status,detail,actor);
            });
            return;
        }
        if (s.id != null && status.equals(s.status) && detail.equals(s.detail)) return;
        s.status = status;
        s.detail = detail;
        repo.saveAndFlush(s);
        audit.recordWithTeam(
                null,
                c.teamId,
                actor.getUsername(),
                "K8s 创建申请 #"
                        + s.id
                        + " "
                        + s.namespace
                        + "/"
                        + s.kind
                        + "/"
                        + s.name
                        + " ["
                        + status
                        + "]",
                "K8S",
                !List.of("FAILED", "CONFLICT", "UNKNOWN").contains(status),
                null,
                null,
                detail,
                null,
                0);
    }

    public List<View> list(long cid, String ns, SysUser actor) {
        var c = clusters.require(cid, actor, false);
        clusters.permission(c, ns);
        return repo.findTop100ByClusterIdAndNamespaceOrderByIdDesc(cid, ns).stream()
                .filter(s -> s.binding == c.binding)
                .map(s -> view(c, s, actor))
                .toList();
    }

    public View submit(long cid, Request r, SysUser actor) {
        validate(r);
        var before = clusters.require(cid,actor,false);
        writable(before, r.namespace, actor);
        requireImage(before, r);
        if (repo.findByClusterIdAndActorIdAndRequestKey(cid,actor.getId(),r.requestId).isEmpty()) {
            checkNode(before, r, true);
            try {
                resources.raw(before, plural(r), r.namespace, r.name);
                throw new BizException(409, "同名资源已存在，禁止覆盖");
            } catch (BizException e) {
                if (e.getCode() != 404) throw e;
            }
        }
        return tx.execute(
                t -> {
                    var c = clusters.unchanged(before,actor);
                    writable(c, r.namespace, actor);
                    requireImage(c, r);
                    repo.expirePending(cid, Instant.now().minusSeconds(86400));
                    var old =
                            repo.findByClusterIdAndActorIdAndRequestKey(
                                    cid, actor.getId(), r.requestId);
                    if (old.isPresent()) {
                        var s = old.get();
                        if (s.binding != c.binding || !request(s).equals(r))
                            throw new BizException(409, "请求标识已用于其他草案");
                        return view(c, s, actor);
                    }
                    if (repo.existsByClusterIdAndNamespaceAndKindAndNameAndStatusIn(
                            cid, r.namespace, r.kind, r.name, ACTIVE))
                        throw new BizException(409, "该名称已有未结束申请");
                    var s = new KubeWorkloadRecord();
                    s.clusterId = cid;
                    s.actorId = actor.getId();
                    s.binding = c.binding;
                    s.requestKey = r.requestId;
                    s.namespace = r.namespace;
                    s.name = r.name;
                    s.kind = r.kind;
                    s.draft = json.writeValueAsString(r);
                    s.marker = UUID.randomUUID().toString();
                    s.operator = actor.getUsername();
                    state(
                            c,
                            s,
                            "PENDING",
                            c.teamId == null ? "草案已确认，等待本人执行" : "等待另一名本组组长审批",
                            actor);
                    return view(c, s, actor);
                });
    }

    static Map<String, Object> manifest(Request r, String marker) {
        var labels = Map.of("opsmind.io/create-id", marker);
        var limits =
                Map.of(
                        "cpu",
                        r.cpuMillis == 1000 ? "1" : r.cpuMillis + "m",
                        "memory",
                        r.memoryMi == 1024 ? "1Gi" : r.memoryMi + "Mi");
        var container =
                Map.of(
                        "name",
                        "app",
                        "image",
                        r.image,
                        "resources",
                        Map.of("requests", limits, "limits", limits),
                        "securityContext",
                        Map.of(
                                "allowPrivilegeEscalation",
                                false,
                                "readOnlyRootFilesystem",
                                true,
                                "capabilities",
                                Map.of("drop", List.of("ALL")),
                                "runAsNonRoot",
                                true));
        var term =
                Map.of(
                        "matchFields",
                        List.of(
                                Map.of(
                                        "key",
                                        "metadata.name",
                                        "operator",
                                        "In",
                                        "values",
                                        List.of(r.nodeName))),
                        "matchExpressions",
                        List.of(
                                Map.of(
                                        "key",
                                        r.nodeLabelKey,
                                        "operator",
                                        "In",
                                        "values",
                                        List.of(r.nodeLabelValue))));
        var pod = new LinkedHashMap<String, Object>();
        pod.put("containers", List.of(container));
        pod.put("hostNetwork", false);
        pod.put("hostPID", false);
        pod.put("hostIPC", false);
        pod.put("automountServiceAccountToken", false);
        pod.put("enableServiceLinks", false);
        pod.put("securityContext", Map.of("seccompProfile", Map.of("type", "RuntimeDefault")));
        pod.put(
                "affinity",
                Map.of(
                        "nodeAffinity",
                        Map.of(
                                "requiredDuringSchedulingIgnoredDuringExecution",
                                Map.of("nodeSelectorTerms", List.of(term)))));
        pod.put("restartPolicy", "Job".equals(r.kind) ? "Never" : "Always");
        var template = Map.of("metadata", Map.of("labels", labels), "spec", pod);
        var spec = new LinkedHashMap<String, Object>();
        spec.put("template", template);
        if ("Job".equals(r.kind)) {
            spec.put("backoffLimit", 0);
            spec.put("activeDeadlineSeconds", 300);
            spec.put("completions", 1);
            spec.put("parallelism", 1);
        } else {
            spec.put("replicas", r.replicas);
            spec.put("selector", Map.of("matchLabels", labels));
            spec.put("progressDeadlineSeconds", 300);
        }
        return Map.of(
                "apiVersion",
                "Job".equals(r.kind) ? "batch/v1" : "apps/v1",
                "kind",
                r.kind,
                "metadata",
                Map.of(
                        "name",
                        r.name,
                        "namespace",
                        r.namespace,
                        "annotations",
                        Map.of("opsmind.io/create-id", marker),
                        "labels",
                        labels),
                "spec",
                spec);
    }

    static boolean contains(JsonNode actual, JsonNode expected) {
        if (expected.isObject()) {
            if (!actual.isObject()) return false;
            for (var property : expected.properties()) {
                String key = property.getKey();
                // Kubernetes omits these boolean PodSpec fields when their value is false.
                if (!actual.has(key)
                        && Set.of("hostPID", "hostIPC", "hostNetwork").contains(key)
                        && property.getValue().isBoolean()
                        && !property.getValue().asBoolean()) continue;
                if (!contains(actual.path(key), property.getValue())) return false;
            }
            return true;
        }
        if (expected.isArray()) {
            if (!actual.isArray() || actual.size() != expected.size()) return false;
            for (int i = 0; i < expected.size(); i++)
                if (!contains(actual.get(i), expected.get(i))) return false;
            return true;
        }
        return actual.equals(expected);
    }

    public View approve(long cid, long id, SysUser actor) {
        if (leases == null) return execute(cid, id, actor);
        var lease =
                leases.reserveWork("kube-create:" + cid + ":" + id)
                        .orElseThrow(() -> new BizException(409, "申请正在处理中"));
        try {
            return leases.runWhileOwned(lease, () -> execute(cid, id, actor));
        } finally {
            leases.releaseWork(lease);
        }
    }

    private View execute(long cid, long id, SysUser actor) {
        boolean claimed =
                Boolean.TRUE.equals(
                        tx.execute(
                                t -> {
                                    var c = clusters.require(cid, actor, true);
                                    var s = find(c, id);
                                    if (!"PENDING".equals(s.status)) return false;
                                    if (!s.createdAt.plusSeconds(86400).isAfter(Instant.now())) {
                                        state(c, s, "EXPIRED", "申请超过24小时，请重新提交", actor);
                                        return false;
                                    }
                                    if (!approveable(c, s, actor))
                                        throw new BizException(403, "请由有权限的本人或另一名本组组长确认");
                                    s.approver = actor.getUsername();
                                    s.acceptedAt = Instant.now();
                                    state(c, s, "EXECUTING", "已领取创建任务", actor);
                                    return true;
                                }));
        if (!claimed)
            return tx.execute(
                    t -> {
                        var c = clusters.require(cid, actor, true);
                        return view(c, find(c, id), actor);
                    });
        var c = clusters.require(cid, actor, false);
        var s = find(c, id);
        if (!"EXECUTING".equals(s.status)) return view(c,s,actor);
        var r = request(s);
        boolean sent = false;
        try {
            var reviewer =
                    users.findById(actor.getId())
                            .filter(u -> Objects.equals(u.getStatus(), 1))
                            .orElseThrow(() -> new BizException(403, "审批账号已失效"));
            writable(c, r.namespace, reviewer);
            var requester =
                    users.findById(s.actorId)
                            .filter(u -> Objects.equals(u.getStatus(), 1))
                            .orElseThrow(() -> new BizException(403, "申请账号已失效"));
            writable(c, r.namespace, requester);
            if (c.teamId != null
                    && (clusters.role(c, reviewer) != TeamRole.ADMIN
                            || s.actorId.equals(reviewer.getId())))
                throw new BizException(403, "审批权限已变化");
            validate(r);
            requireImage(c, r);
            checkNode(c, r, true);
            sent = true;
            var live =
                    api.post(
                            c,
                            KubeApi.path(plural(r), r.namespace, null),
                            manifest(r, s.marker));
            s.resourceUid = KubeResources.val(KubeResources.meta(live), "uid");
            if (s.resourceUid.isBlank()) throw new BizException(502, "集群未返回创建对象UID");
            checkNode(c, r, false);
            state(c, s, "VERIFYING", "已提交创建，等待实际Pod就绪或任务结束", actor);
        } catch (RuntimeException e) {
            boolean conflict =
                    e instanceof BizException b
                            && (b.getCode() == 409 || b.getCode() == 404);
            boolean unknown =
                    sent
                            && !conflict
                            && (!(e instanceof BizException b)
                                    || b.getCode() >= 500
                                    || b.getCode() == 413);
            state(
                    c,
                    s,
                    conflict ? "CONFLICT" : unknown ? "UNKNOWN" : "FAILED",
                    unknown
                            ? "创建响应不确定，仅可核实，不会重复发送创建"
                            : e instanceof BizException
                                    ? e.getMessage()
                                    : "创建失败，请检查集群接入",
                    actor);
        }
        return view(c, s, actor);
    }

    private static boolean failedDeployment(JsonNode status) {
        for (var c : status.path("conditions"))
            if (("Progressing".equals(KubeResources.val(c, "type"))
                            && "False".equals(KubeResources.val(c, "status")))
                    || ("ReplicaFailure".equals(KubeResources.val(c, "type"))
                            && "True".equals(KubeResources.val(c, "status")))) return true;
        return false;
    }

    public View cancel(long cid, long id, SysUser actor) {
        return tx.execute(
                t -> {
                    var c = clusters.require(cid, actor, true);
                    var s = find(c, id);
                    if (!view(c, s, actor).canCancel) throw new BizException(403, "仅待执行申请可以撤销");
                    state(c, s, "CANCELLED", "已撤销申请，未删除集群资源", actor);
                    return view(c, s, actor);
                });
    }

    public View verify(long cid, long id, SysUser actor) {
        var c = clusters.require(cid, actor, false);
        var s = find(c, id);
        var r = request(s);
        if (!List.of("EXECUTING", "VERIFYING", "UNKNOWN", "SUCCEEDED", "FAILED")
                .contains(s.status)) return view(c, s, actor);
        if ("EXECUTING".equals(s.status)
                && s.acceptedAt.plusSeconds(60).isAfter(Instant.now()))
            return view(c, s, actor);
        JsonNode live;
        try {
            live = resources.raw(c, plural(r), r.namespace, r.name);
        } catch (BizException e) {
            if (e.getCode() != 404) throw e;
            if (List.of("SUCCEEDED", "FAILED").contains(s.status))
                return view(c, s, actor);
            state(c, s, "UNKNOWN", "尚未找到资源，不自动重试创建", actor);
            return view(c, s, actor);
        }
        var meta = KubeResources.meta(live);
        String uid = KubeResources.val(meta, "uid");
        JsonNode expectedSpec = json.valueToTree(manifest(r, s.marker).get("spec"));
        if (uid.isBlank()
                || !s.marker.equals(
                        meta.path("annotations")
                                .path("opsmind.io/create-id")
                                .asString())
                || (s.resourceUid != null && !s.resourceUid.equals(uid))
                || meta.path("generation").asLong(-1) != 1
                || !contains(live.path("spec"), expectedSpec)) {
            state(c, s, "CONFLICT", "对象身份或已确认配置发生变化，停止认领", actor);
            return view(c, s, actor);
        }
        s.resourceUid = uid;
        try {
            checkNode(c, r, false);
        } catch (BizException e) {
            if (e.getCode() != 409) throw e;
            state(c, s, "CONFLICT", e.getMessage(), actor);
            return view(c, s, actor);
        }
        var controlled = new HashSet<String>();
        controlled.add(uid);
        if ("Deployment".equals(r.kind))
            for (var rs : resources.rawList(c, "replicasets", r.namespace))
                if (KubeResources.controlled(rs, uid))
                    controlled.add(KubeResources.val(KubeResources.meta(rs), "uid"));
        var pods = new ArrayList<Map<String, Object>>();
        var ids = new HashSet<String>();
        ids.add(uid);
        boolean ready = true;
        int count = 0;
        for (var p : resources.rawList(c, "pods", r.namespace)) {
            boolean ours =
                    controlled.stream().anyMatch(u -> KubeResources.controlled(p, u));
            if (!ours) continue;
            count++;
            ids.add(KubeResources.val(KubeResources.meta(p), "uid"));
            pods.add(KubeResources.project("pods", p));
            if (!contains(p.path("spec"), expectedSpec.path("template").path("spec"))) {
                state(c, s, "CONFLICT", "Pod配置已偏离确认草案", actor);
                return view(c, s, actor, pods, List.of());
            }
            String actual = KubeResources.val(p.path("spec"), "nodeName");
            if (!actual.isEmpty() && !r.nodeName.equals(actual)) {
                state(c, s, "CONFLICT", "发现Pod调度到非指定节点", actor);
                return view(c, s, actor, pods, List.of());
            }
            boolean podReady = false;
            for (var cond : p.path("status").path("conditions"))
                if ("Ready".equals(KubeResources.val(cond, "type"))
                        && "True".equals(KubeResources.val(cond, "status")))
                    podReady = true;
            ready &=
                    r.nodeName.equals(actual)
                            && ("Job".equals(r.kind)
                                    ? "Succeeded"
                                            .equals(
                                                    KubeResources.val(
                                                            p.path("status"), "phase"))
                                    : podReady);
        }
        var events =
                resources.rawList(c, "events", r.namespace).stream()
                        .filter(
                                e ->
                                        ids.contains(
                                                KubeResources.val(
                                                        e.path("involvedObject"),
                                                        "uid")))
                        .map(e -> KubeResources.project("events", e))
                        .limit(100)
                        .toList();
        var status = live.path("status");
        boolean success =
                "Job".equals(r.kind)
                        ? status.path("succeeded").asInt() == 1
                        : status.path("observedGeneration").asLong(-1)
                                        >= meta.path("generation").asLong()
                                && status.path("readyReplicas").asInt() == r.replicas
                                && status.path("updatedReplicas").asInt() == r.replicas
                                && status.path("availableReplicas").asInt()
                                        == r.replicas;
        if (ready && count == r.replicas && success)
            state(c, s, "SUCCEEDED", "已核实Pod实际运行于指定节点，工作负载达到目标状态", actor);
        else if ("Job".equals(r.kind) && status.path("failed").asInt() > 0)
            state(c, s, "FAILED", "一次性任务失败，请查看Pod状态、日志与事件", actor);
        else if ("Deployment".equals(r.kind) && failedDeployment(status))
            state(c, s, "FAILED", "Deployment控制器报告失败，请查看Pod与事件", actor);
        else if (s.acceptedAt.plusSeconds(360).isBefore(Instant.now()))
            state(c, s, "UNKNOWN", "尚未达到目标状态，请查看实际Pod与失败事件", actor);
        return view(c, s, actor, pods, events);
    }
}
