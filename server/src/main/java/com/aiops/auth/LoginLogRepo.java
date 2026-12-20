package com.aiops.auth;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface LoginLogRepo extends JpaRepository<LoginLog, Long> {

    List<LoginLog> findTop200ByOrderByCreatedAtDesc();

    /**
     * 组合筛选 + 分页。
     *
     * <p>参数为 null 表示该项不限制，所以每个条件都写成「参数为空 或 命中」。
     * 状态用字符串而不是布尔，是为了让接口的取值集合与前端下拉一一对应
     * （all / success / failed）。
     */
    @Query("""
        select x from LoginLog x
        where (:username is null or x.username = :username)
          and (:status is null
               or (:status = 'success' and x.success = 1)
               or (:status = 'failed' and x.success = 0))
          and (:keyword is null
               or lower(x.ip) like lower(concat('%', :keyword, '%'))
               or lower(x.userAgent) like lower(concat('%', :keyword, '%'))
               or lower(x.uaName) like lower(concat('%', :keyword, '%'))
               or lower(x.username) like lower(concat('%', :keyword, '%')))
          and (:from is null or x.createdAt >= :from)
          and (:to is null or x.createdAt <= :to)
        """)
    Page<LoginLog> search(@Param("username") String username,
                          @Param("status") String status,
                          @Param("keyword") String keyword,
                          @Param("from") Instant from,
                          @Param("to") Instant to,
                          Pageable pageable);

    /** 清空：只删某时间点之前的记录，避免把「刚才那次登录」也一起抹掉。 */
    long deleteByCreatedAtBefore(Instant cutoff);
}
