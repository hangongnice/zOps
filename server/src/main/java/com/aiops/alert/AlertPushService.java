package com.aiops.alert;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.gateway.*;
import com.aiops.host.Host;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.team.TeamService;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
public class AlertPushService {
    public record Route(String priority,String channelId,String recipient) {}
    public record Form(List<Route> routes) {}
    public record Channel(String id,String provider,boolean enabled,boolean configured,boolean supported,List<String> recipients,String reason) {}
    public record Receipt(Long id,Long alertId,String priority,String provider,String recipient,String status,Instant updatedAt,String reason) {}
    public record Settings(List<Channel> channels,List<Route> routes,List<Receipt> deliveries) {}
    public record Ready() {}

    private final AlertPushRepositories.Routes routes;
    private final AlertPushRepositories.Deliveries deliveries;
    private final GatewayService gateway;
    private final GatewayAlertPush push;
    private final UserRepositories.UserRepo users;
    private final HostRepositories.HostRepo hosts;
    private final AlertRepositories.OpsAlertRepo alerts;
    private final IdentityPolicy identity;
    private final TeamService teams;
    private final SystemConfigService config;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    public AlertPushService(AlertPushRepositories.Routes routes, AlertPushRepositories.Deliveries deliveries, GatewayService gateway,
            GatewayAlertPush push,UserRepositories.UserRepo users,HostRepositories.HostRepo hosts,AlertRepositories.OpsAlertRepo alerts,
            IdentityPolicy identity,TeamService teams,SystemConfigService config,JdbcTemplate jdbc,ApplicationEventPublisher events) {
        this.routes=routes; this.deliveries=deliveries; this.gateway=gateway; this.push=push; this.users=users; this.hosts=hosts;
        this.alerts=alerts; this.identity=identity; this.teams=teams; this.config=config; this.jdbc=jdbc; this.events=events;
    }

    @Transactional(readOnly=true)
    public Settings settings(Long owner) {
        List<Channel> endpoints=new ArrayList<>();
        Map<String,GatewayAccount> active=new HashMap<>();
        for (var view:gateway.list(owner)) {
            boolean supported=push.supported(view.provider());
            List<String> peers=view.allowedSender().lines().filter(s -> GatewayAlertPush.validAddress(view.provider(),s)).distinct().toList();
            String reason=!supported ? "该平台不支持机器人主动告警" : !view.configured() ? "尚未绑定消息端"
                : !view.enabled() ? "渠道已停用" : peers.isEmpty() ? ("feishu".equals(view.provider()) ? "请先配置飞书用户 open_id" : "请先配置允许接收的用户") : "";
            if (supported && view.configured() && view.enabled()) {
                GatewayAccount a=gateway.byId(view.id(),view.provider());
                active.put(a.id(),a);
                if (peers.size()==1) reason=Objects.toString(push.unavailableReason(a,peers.get(0)),"");
            }
            endpoints.add(new Channel(view.id(),view.provider(),view.enabled(),view.configured(),supported,peers,reason));
        }
        List<Route> chosen=routes.findByOwnerId(owner).stream().filter(r -> {
            GatewayAccount a=active.get(r.channelId);
            return a!=null && a.generation()==r.generation && a.allowedSender().lines().anyMatch(r.recipient::equals);
        }).map(r->new Route(r.priority,r.channelId,r.recipient)).toList();
        var receipts=deliveries.findTop30ByOwnerIdOrderByIdDesc(owner).stream().map(d ->
            new Receipt(d.id,d.alertId,d.priority,d.provider,d.recipient,d.state,d.updated,d.reason)).toList();
        return new Settings(endpoints,chosen,receipts);
    }

    @Transactional
    public Settings save(Long owner,Form form) {
        if(form==null || form.routes()==null || form.routes().size()>248) throw new BizException(400,"推送选择无效");
        if(jdbc.queryForList("select id from sys_user where id=? and status=1 for update",Long.class,owner).isEmpty()) throw new BizException(403,"账号不可用");
        Map<String,GatewayAccount> available=new HashMap<>();
        for(var channel:gateway.list(owner)) if (channel.enabled() && channel.configured() && push.supported(channel.provider()))
            available.put(channel.id(),gateway.byId(channel.id(),channel.provider()));
        var next=new ArrayList<AlertPushRoute>();
        var distinct=new HashSet<Route>();
        for(Route r:form.routes()) {
            if(r==null || r.recipient()==null) throw new BizException(400,"请选择接收端与接收人");
            String priority=AlertPriority.parse(r.priority()).name();
            if(!distinct.add(new Route(priority,r.channelId(),r.recipient()))) continue;
            GatewayAccount a=available.get(r.channelId());
            if(a==null || !a.ownerId().equals(owner) || !GatewayAlertPush.validAddress(a.provider(),r.recipient())
                || !gateway.mayDeliver(a,r.recipient())) throw new BizException(400,"渠道或接收人已变化，请刷新后重新选择");
            var route=new AlertPushRoute(); route.ownerId=owner; route.channelId=a.id(); route.provider=a.provider();
            route.recipient=r.recipient(); route.priority=priority; route.generation=a.generation(); next.add(route);
        }
        routes.deleteAll(routes.findByOwnerId(owner)); routes.flush();
        routes.saveAll(next); routes.flush();
        return settings(owner);
    }

    // 随新告警在同一事务中落下任务，提交后唤醒；持续越线不产生第二个事件。
    public void enqueue(OpsAlert alert,Host host) {
        boolean queued=false;
        Map<Long,Boolean> readers=new HashMap<>();
        for(var route:routes.activeForPriority(alert.getPriority())) {
            if(!readers.computeIfAbsent(route.ownerId,owner -> canRead(alert,host,owner))) continue;
            var d=new AlertPushDelivery();
            d.alertId=alert.getId(); d.ownerId=route.ownerId; d.channelId=route.channelId; d.provider=route.provider;
            d.recipient=route.recipient; d.generation=route.generation; d.priority=alert.getPriority(); d.state="QUEUED"; d.updated=Instant.now();
            d.created=d.updated; d.nextAttempt=d.created;
            var priority=AlertPriority.parse(d.priority);
            String unit=switch(alert.getMetric()) {
                case "cpu", "mem", "disk" -> "%";
                case "ssh_failures" -> " 次";
                default -> "";
            };
            d.content="【"+d.priority+" "+priority.label()+"】"+host.getName()+" · "+alert.getRuleName()+"\n"
                +AlertEngine.metricText(alert.getMetric())+" "+alert.getValue()+unit+"，"+AlertPriority.condition(alert.getComparator())
                +"阈值 "+alert.getThreshold()+unit+"。\n告警 #"+alert.getId()+" · "+alert.getFirstAt();
            deliveries.save(d); queued=true;
        }
        if(queued) events.publishEvent(new Ready());
    }

    public boolean authorized(AlertPushDelivery d) {
        if(!routes.existsByOwnerIdAndPriorityAndChannelIdAndRecipientAndGeneration(d.ownerId,d.priority,d.channelId,d.recipient,d.generation)) return false;
        var alert=alerts.findById(d.alertId).orElse(null);
        if(alert==null || OpsAlert.STATUS_RESOLVED.equals(alert.getStatus())) return false;
        var host=hosts.findById(alert.getHostId()).orElse(null);
        if(host==null || !canRead(alert,host,d.ownerId)) return false;
        try {
            var a=gateway.byId(d.channelId,d.provider);
            return d.ownerId.equals(a.ownerId()) && a.generation()==d.generation && gateway.mayDeliver(a,d.recipient);
        } catch(BizException unavailable) { return false; }
    }
    private boolean canRead(OpsAlert a,Host h,Long owner) {
        SysUser u=users.findById(owner).orElse(null);
        if(u==null || !Integer.valueOf(1).equals(u.getStatus())) return false;
        boolean own=u.getUsername().equals(h.getCreatedBy());
        if(OpsAlert.SCOPE_PERSONAL.equals(a.getAlertScope())) return own && owner.equals(a.getScopeOwnerId())
            && (config.personalMode() || h.getTeamId()==null || teams.getUserRoleInTeam(h.getTeamId(),owner).isPresent());
        if(OpsAlert.SCOPE_TEAM.equals(a.getAlertScope())) return !config.personalMode() && a.getScopeTeamId()!=null
            && a.getScopeTeamId().equals(h.getTeamId()) && (identity.isPlatformAdmin(u) || teams.getUserRoleInTeam(h.getTeamId(),owner).isPresent());
        if(OpsAlert.SCOPE_OWNER.equals(a.getAlertScope())) {
            if (!config.personalMode() && h.getTeamId()!=null) return false;
            var registered=users.findByUsername(h.getCreatedBy()).orElse(null);
            return registered!=null && registered.getId().equals(a.getScopeOwnerId()) && (own || identity.isPlatformAdmin(u));
        }
        return a.getAlertScope()==null && own;
    }
}
