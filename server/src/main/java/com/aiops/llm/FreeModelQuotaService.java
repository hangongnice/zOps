package com.aiops.llm;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.repo.UserRepositories;
import com.aiops.security.DistributedRateLimiter;
import com.aiops.security.DistributedRateLimiter.Window;
import com.aiops.security.InMemoryRateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 平台免费模型的额度与速率检查。
 *
 * <p>调用方只在 {@link LlmConfigService#usingFreeModel()} 为 true 时使用本服务：
 * 请求前记一次请求数并按每分钟滑动窗口限速，拿到模型用量后再累加 token。
 */
@Service
public class FreeModelQuotaService {
    private static final Logger log = LoggerFactory.getLogger(FreeModelQuotaService.class);

    /** 速率窗口固定 60 秒。 */
    private static final long RATE_WINDOW_MILLIS = 60_000L;

    private final UserRepositories.UsageRepo repo;
    private final FreeModelConfigService config;
    private final Clock clock;
    private DistributedRateLimiter limiter = new InMemoryRateLimiter();
    /** 缺表告警只打一次，避免设置页每次轮询都刷日志。 */
    private final AtomicBoolean tableWarningLogged = new AtomicBoolean(false);

    /** A conservative pre-charge, retained on timeout or missing provider usage. */
    public record Reservation(Long userId, LocalDate date, long tokens) {}

    @Autowired
    public FreeModelQuotaService(UserRepositories.UsageRepo repo, FreeModelConfigService config) {
        this(repo, config, Clock.systemDefaultZone());
    }

    /** 测试可注入固定/可控时钟。 */
    FreeModelQuotaService(UserRepositories.UsageRepo repo, FreeModelConfigService config, Clock clock) {
        this.repo = repo;
        this.config = config;
        this.clock = clock;
    }

    @Autowired(required = false)
    public void setRateLimiter(DistributedRateLimiter limiter) {
        this.limiter = limiter;
    }

    /**
     * 请求前检查并记一次请求。次数、token 或速率任一超限都直接拒绝本次调用。
     *
     * <p>先检查后累加：被拒绝的请求不占用额度，也不会进入速率窗口。
     */
    @Transactional
    public void checkAndRecordRequest(Long userId) {
        recordRequest(userId, 0);
    }

    @Transactional
    public Reservation reserveRequest(Long userId, long estimatedTokens) {
        if (userId == null || estimatedTokens <= 0) {
            throw new IllegalArgumentException("invalid quota reservation");
        }
        return recordRequest(userId, estimatedTokens);
    }

    private Reservation recordRequest(Long userId, long estimatedTokens) {
        if (userId == null) {
            return null;
        }
        LocalDate today = LocalDate.now(clock);
        UserLlmUsage usage = findOrCreate(userId, today);

        int dailyRequests = config.dailyRequests();
        if (dailyRequests > 0 && usage.getRequests() >= dailyRequests) {
            throw new LlmException(LlmException.Kind.PERMANENT,
                "今日免费模型调用次数已用完，请在设置里填写自己的 API Key");
        }
        long dailyTokens = config.dailyTokens();
        if (dailyTokens > 0 && (usage.getTokens() >= dailyTokens
                || estimatedTokens > dailyTokens - usage.getTokens())) {
            throw new LlmException(LlmException.Kind.PERMANENT,
                "今日免费模型 Token 额度已用完，请在设置里填写自己的 API Key");
        }
        checkRate(userId, config.ratePerMinute());

        usage.setRequests(usage.getRequests() + 1);
        usage.setTokens(Math.addExact(usage.getTokens(), estimatedTokens));
        try {
            repo.save(usage);
        } catch (RuntimeException e) {
            throw tableUnavailable(e);
        }
        return new Reservation(userId, today, estimatedTokens);
    }

    /** Replace the reservation with reported usage on the original request date. */
    @Transactional
    public void settle(Reservation reservation, long actualTokens) {
        if (reservation == null || actualTokens <= 0) return;
        UserLlmUsage usage = findOrCreate(reservation.userId(), reservation.date());
        usage.setTokens(Math.addExact(Math.max(0, usage.getTokens() - reservation.tokens()), actualTokens));
        try {
            repo.save(usage);
        } catch (RuntimeException e) {
            throw tableUnavailable(e);
        }
    }

    /** 拿到模型返回的 usage 后累加 token；失败/未返回 usage 时不会调用。 */
    @Transactional
    public void recordTokens(Long userId, long tokens) {
        if (userId == null || tokens <= 0) {
            return;
        }
        LocalDate today = LocalDate.now(clock);
        UserLlmUsage usage = findOrCreate(userId, today);
        usage.setTokens(usage.getTokens() + tokens);
        try {
            repo.save(usage);
        } catch (RuntimeException e) {
            throw tableUnavailable(e);
        }
    }

    /** 今日用量（前端展示用）；没有记录时返回 0/0。 */
    public Map<String, Object> todayUsage(Long userId) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (userId == null) {
            m.put("requests", 0);
            m.put("tokens", 0L);
            return m;
        }
        UserLlmUsage usage;
        try {
            usage = repo.findByUserIdAndUsageDate(userId, LocalDate.now(clock)).orElse(null);
        } catch (RuntimeException e) {
            // 缺表（未执行 sql/012）不能让整个设置页 500：按 0 用量展示即可
            if (tableWarningLogged.compareAndSet(false, true)) {
                log.warn("平台免费模型额度表不可用（请确认已执行 sql/012）：{}", e.getMessage());
            }
            usage = null;
        }
        m.put("requests", usage == null ? 0 : usage.getRequests());
        m.put("tokens", usage == null ? 0L : usage.getTokens());
        return m;
    }

    private UserLlmUsage findOrCreate(Long userId, LocalDate date) {
        try {
            // Establish the row before the locking read to avoid a MySQL gap lock on the first request.
            repo.insertIfAbsent(userId, date);
            return repo.findForUpdate(userId, date)
                .orElseThrow(() -> tableUnavailable(
                    new IllegalStateException("插入后仍未取到当天用量行")));
        } catch (LlmException e) {
            throw e;
        } catch (RuntimeException e) {
            throw tableUnavailable(e);
        }
    }

    private static LlmException tableUnavailable(RuntimeException cause) {
        return new LlmException(LlmException.Kind.PERMANENT,
            "平台免费模型额度表未初始化，请联系管理员", -1, cause);
    }

    /** 每用户一个 60 秒滑动窗口；窗口 0 表示未配置限额，不做速率限制。 */
    private void checkRate(Long userId, int ratePerMinute) {
        if (ratePerMinute > 0 && !limiter.tryAcquire("free-model:" + userId, clock.millis(),
                new Window(RATE_WINDOW_MILLIS, ratePerMinute))) {
            throw new LlmException(LlmException.Kind.PERMANENT,
                "请求太频繁，请稍后再试；也可以填写自己的 API Key 避免平台限流");
        }
    }
}
