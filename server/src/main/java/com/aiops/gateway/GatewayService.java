package com.aiops.gateway;

import com.aiops.common.BizException;
import com.aiops.security.SecurityService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Service
public class GatewayService {
    static final List<String> PROVIDERS = List.of("weixin","feishu","qq");
    static final Set<String> ALLOWED_NOTIFY_EVENTS = Set.of("alert","inspection","schedule","approval");
    private final GatewayRepos.Channels channels;
    private final GatewayRepos.Messages messages;
    private final JdbcTemplate jdbc;
    private final SecurityService crypto;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GatewayRepos.Threads threads;

    public GatewayService(GatewayRepos.Channels channels, GatewayRepos.Messages messages, JdbcTemplate jdbc, SecurityService crypto) {
        this.channels=channels; this.messages=messages; this.jdbc=jdbc; this.crypto=crypto;
    }

    public record View(String id,String provider,String appId,boolean enabled,boolean configured,String allowedSender,
                       String status,String transportMode,String notifyEvents) {
        public View(String id,String provider,String appId,boolean enabled,boolean configured,String allowedSender,String status) {
            this(id,provider,appId,enabled,configured,allowedSender,status,"weixin".equals(provider) ? "polling" : "webhook","alert");
        }
    }
    public record Settings(String appId,String secret,String verification,String encryptKey,String allowedSender,
                           Boolean enabled,String transportMode,String notifyEvents) {
        public Settings(String appId,String secret,String verification,String encryptKey,String allowedSender,Boolean enabled) {
            this(appId,secret,verification,encryptKey,allowedSender,enabled,null,null);
        }
        @Override public String toString() { return "Gateway settings"; }
    }

    public List<View> list(Long owner) {
        List<GatewayChannel> existing=channels.findByOwnerId(owner);
        return PROVIDERS.stream().map(p -> existing.stream().filter(c -> p.equals(c.provider)).findFirst()
            .map(this::view).orElse(new View("",p,"",false,false,"","未配置","weixin".equals(p) ? "polling" : "webhook","alert"))).toList();
    }
    private View view(GatewayChannel c) {
        String mode = "weixin".equals(c.provider) ? "polling"
            : (c.transportMode == null || c.transportMode.isBlank() ? "webhook" : c.transportMode);
        String events = c.notifyEvents == null ? "alert" : c.notifyEvents;
        return new View(c.id,c.provider,c.appId,c.enabled,c.secret!=null,c.allowedSender,c.status,mode,events);
    }
    private GatewayChannel forOwner(Long owner,String provider) {
        if (!PROVIDERS.contains(provider)) throw new BizException(404,"渠道不存在");
        // 同一用户同时打开绑定页和保存表单时，只创建一个回调地址。
        if (jdbc.queryForList("select id from sys_user where id=? and status=1 for update", Long.class,owner).isEmpty())
            throw new BizException(403,"账号不可用");
        return channels.findByOwnerIdAndProvider(owner,provider).flatMap(c -> channels.locked(c.id)).orElseGet(() -> {
            GatewayChannel c=new GatewayChannel(); c.id=UUID.randomUUID().toString(); c.ownerId=owner; c.provider=provider;
            c.transportMode = "weixin".equals(provider) ? "polling" : "webhook";
            c.notifyEvents = "alert";
            return channels.saveAndFlush(c);
        });
    }
    private String open(String ciphertext) { return ciphertext==null ? "" : crypto.decrypt(ciphertext); }
    private GatewayAccount decode(GatewayChannel c) {
        String mode = "weixin".equals(c.provider) ? "polling"
            : (c.transportMode == null || c.transportMode.isBlank() ? "webhook" : c.transportMode);
        String events = c.notifyEvents == null ? "alert" : c.notifyEvents;
        return new GatewayAccount(c.id,c.ownerId,c.provider,c.appId,open(c.secret),open(c.verification),open(c.encryptKey),
            c.allowedSender,c.enabled,open(c.cursor),c.generation,mode,events);
    }
    @Transactional public GatewayAccount account(Long owner,String provider) { return decode(forOwner(owner,provider)); }
    public GatewayAccount byId(String id,String provider) {
        return channels.findById(id).filter(c -> c.provider.equals(provider) && c.secret!=null && c.enabled && activeOwner(c.ownerId))
            .map(this::decode).orElseThrow(() -> new BizException(404,"渠道不可用"));
    }
    public List<GatewayAccount> enabled(String provider) {
        return channels.active(provider).stream().map(this::decode).toList();
    }
    public List<GatewayAccount> enabledByOwner(Long ownerId) {
        return channels.findByOwnerId(ownerId).stream()
            .filter(c -> c.enabled && c.secret != null && activeOwner(c.ownerId))
            .map(this::decode).toList();
    }
    static String value(String s) { return s==null ? "" : s.trim(); }
    private String credential(String input,String old) {
        String text=value(input);
        if (text.length()>1024) throw new BizException(400,"密钥过长");
        return text.isEmpty() ? old : crypto.encrypt(text);
    }
    private static String normalizeTransport(String provider, String raw, String fallback) {
        if ("weixin".equals(provider)) return "polling";
        String v = value(raw).toLowerCase(Locale.ROOT);
        if (v.isEmpty()) return (fallback == null || fallback.isBlank()) ? "webhook" : fallback;
        if (!"webhook".equals(v) && !"websocket".equals(v)) {
            throw new BizException(400, "连接方式仅支持 webhook 或 websocket");
        }
        return v;
    }
    private static String normalizeNotifyEvents(String raw, String fallback) {
        if (raw == null) return fallback == null ? "alert" : fallback;
        List<String> valid = Arrays.stream(raw.split("[,，\\s]+"))
            .map(s -> s.trim().toLowerCase(Locale.ROOT))
            .filter(s -> !s.isEmpty())
            .distinct()
            .toList();
        if (valid.stream().anyMatch(v -> !ALLOWED_NOTIFY_EVENTS.contains(v))) {
            throw new BizException(400, "不支持的通知订阅事件");
        }
        return String.join(",", valid);
    }
    private static String allowlist(String input) {
        List<String> peers=Arrays.stream(value(input).split("[,，\\s]+")).filter(s -> !s.isBlank()).distinct().toList();
        if (peers.size()>30 || peers.stream().anyMatch(v -> !v.matches("[a-zA-Z0-9_@.:-]{1,150}")))
            throw new BizException(400,"请填写有效的私聊用户 ID，最多 30 人");
        return String.join("\n",peers);
    }
    @Transactional public View save(Long owner,String provider,Settings input) {
        GatewayChannel c=forOwner(owner,provider);
        if (input==null || input.enabled==null) throw new BizException(400,"请指定渠道状态");
        String nextMode = normalizeTransport(provider, input.transportMode, c.transportMode);
        String nextEvents = normalizeNotifyEvents(input.notifyEvents, c.notifyEvents);
        boolean sameRoute = c.enabled == input.enabled && nextMode.equals(c.transportMode);
        if ("weixin".equals(provider)) {
            if (c.secret==null) throw new BizException(409,"请先扫码绑定个人微信");
            c.transportMode = "polling";
            c.notifyEvents = nextEvents;
        } else {
            String app=value(input.appId);
            if (!app.matches("[a-zA-Z0-9_-]{1,128}")) throw new BizException(400,"请填写应用 ID");
            boolean same=app.equals(c.appId);
            String peers = allowlist(input.allowedSender);
            sameRoute &= same && peers.equals(c.allowedSender) && value(input.secret).isEmpty()
                && value(input.verification).isEmpty() && value(input.encryptKey).isEmpty();
            c.secret=credential(input.secret,same ? c.secret : null);
            c.verification=credential(input.verification,same ? c.verification : null);
            c.encryptKey=credential(input.encryptKey,same ? c.encryptKey : null);
            c.allowedSender=peers;
            boolean needWebhookSecrets = "feishu".equals(provider) && "webhook".equals(nextMode);
            if (c.secret==null || (needWebhookSecrets && (c.verification==null || c.encryptKey==null)))
                throw new BizException(400,"新应用需要填写完整的应用凭据");
            if (input.enabled && c.allowedSender.isBlank()) throw new BizException(400,"请先指定允许私聊的用户 ID");
            // 回调由平台管理台指向本账号的随机地址。仅知道公开 App ID 不能占用他人的机器人。
            c.appId=app;
            c.transportMode = nextMode;
            c.notifyEvents = nextEvents;
        }
        // 仅修改订阅时沿用已有私聊、待处理消息、回复上下文和连接状态。
        if (sameRoute) return view(channels.save(c));
        c.generation++; c.enabled=input.enabled;
        c.status = c.enabled
            ? ("websocket".equals(c.transportMode) ? "已启用，准备建立长连接" : "已启用，等待消息")
            : "已停用";
        return view(channels.save(c));
    }
    @Transactional public void bindWechat(GatewayAccount expected,String app,String token,String peer,String base) {
        if (base==null || !WeixinGateway.officialBase(base) || value(app).isEmpty() || app.length()>200 ||
            value(token).isEmpty() || token.length()>4096 || value(peer).isEmpty() || peer.length()>200 || peer.contains("\n"))
            throw new BizException(400,"微信绑定结果无效");
        GatewayChannel c=forOwner(expected.ownerId(),"weixin");
        if (!c.id.equals(expected.id()) || c.generation!=expected.generation()) throw new BizException(409,"绑定设置已变化，请重新扫码");
        if (c.secret!=null && (!app.equals(c.appId)||!peer.equals(c.allowedSender))) throw new BizException(409,"请先解除旧的微信绑定");
        reserveApp(c,app);
        if (!token.equals(open(c.secret))) c.cursor=null;
        c.secret=crypto.encrypt(token); c.allowedSender=peer; c.verification=crypto.encrypt(base);
        c.transportMode="polling";
        if (c.notifyEvents==null) c.notifyEvents="alert";
        c.enabled=true; c.generation++; c.status="微信已绑定，等待消息"; channels.save(c);
    }
    @Transactional public void remove(Long owner,String provider) {
        GatewayChannel c=forOwner(owner,provider);
        messages.clearChannel(c.id);
        if (threads != null) threads.clearChannel(c.id);
        channels.delete(c);
    }
    private void reserveApp(GatewayChannel c,String app) {
        String slot=hash(c.provider + ":" + app);
        if (channels.findByAppSlot(slot).filter(other -> !other.id.equals(c.id)).isPresent())
            throw new BizException(409,"此应用已有绑定，请先从原渠道解除");
        c.appId=app; c.appSlot=slot;
    }
    @Transactional public void cursor(GatewayAccount binding,String nextValue) {
        channels.locked(binding.id()).filter(c -> c.enabled && c.generation==binding.generation() && c.ownerId.equals(binding.ownerId()) && c.appId.equals(binding.appId())
            && c.provider.equals(binding.provider()) && open(c.secret).equals(binding.secret()) && c.allowedSender.equals(binding.allowedSender())
            && open(c.cursor).equals(binding.cursor())).ifPresent(c -> {
            if (nextValue!=null && nextValue.length()<=32768) c.cursor=crypto.encrypt(nextValue);
        });
    }
    @Transactional public void status(String channelId,String safeStatus) {
        channels.locked(channelId).filter(c -> c.enabled).ifPresent(c -> c.status=safeStatus==null ? "" : safeStatus.substring(0,Math.min(safeStatus.length(),180)));
    }
    static boolean allows(GatewayChannel c,String sender) {
        return c.enabled && Arrays.asList(c.allowedSender.split("\n")).contains(sender);
    }
    public boolean mayDeliver(GatewayAccount a,String sender) {
        return channels.findById(a.id()).filter(c -> c.generation==a.generation() && c.ownerId.equals(a.ownerId())
            && c.provider.equals(a.provider()) && c.appId.equals(a.appId()) && allows(c,sender)).isPresent()
            && activeOwner(a.ownerId());
    }
    private boolean activeOwner(Long owner) {
        return !jdbc.queryForList("select id from sys_user where id=? and status=1",Long.class,owner).isEmpty();
    }
    @Transactional public void receive(GatewayAccount a,String messageId,String sender,String thread,String text,String replyContext) {
        receive(a, messageId, sender, thread, text, replyContext, null);
    }
    @Transactional public void receive(GatewayAccount a,String messageId,String sender,String thread,String text,String replyContext,String mediaJson) {
        boolean hasMedia = mediaJson != null && !mediaJson.isBlank() && mediaJson.length() <= 65536;
        String safeText = (text == null || text.isBlank()) ? (hasMedia ? "[多媒体消息]" : "") : text;
        if (a==null || invalidId(messageId) || invalidId(sender) || invalidId(thread) || safeText.isBlank()
            || safeText.length()>6000 || (replyContext!=null && replyContext.length()>8192)) return;
        GatewayChannel c=channels.locked(a.id()).orElse(null);
        if (c==null || c.generation!=a.generation() || !c.ownerId.equals(a.ownerId()) || !c.provider.equals(a.provider()) || !c.appId.equals(a.appId())
            || !allows(c,sender) || !open(c.secret).equals(a.secret()) || !open(c.encryptKey).equals(a.encryptKey())
            || !open(c.verification).equals(a.verification()) || !activeOwner(c.ownerId)) return;
        String key=hash(messageId);
        if (messages.existsByChannelIdAndEventKey(c.id,key)) return;
        long now=System.currentTimeMillis();
        if (messages.countByChannelIdAndCreatedGreaterThan(c.id,now-60_000L)>=30
            || messages.countByChannelIdAndStateIn(c.id,List.of("QUEUED","GENERATING","READY","SENDING"))>=60) {
            c.status="消息过于频繁，请稍后再试"; return;
        }
        GatewayMessage m=new GatewayMessage();
        m.channelId=c.id; m.generation=c.generation; m.eventKey=key; m.inboundId=messageId;
        m.sender=sender; m.thread=thread; m.text=crypto.encrypt(safeText); m.replyContext=crypto.encrypt(replyContext==null ? "" : replyContext);
        m.mediaJson = hasMedia ? crypto.encrypt(mediaJson) : null;
        m.urgent = GatewayCommandRouter.isUrgentControl(safeText);
        m.created=now; m.updated=now; m.state="QUEUED"; messages.save(m);
        c.status="已收到消息";
    }
    private static boolean invalidId(String s) { return s==null || s.isBlank() || s.length()>250; }
    private static String hash(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
