package com.aiops.notice;

import com.aiops.common.BizException;
import com.aiops.repo.NoticeRepositories.NoticeRepo;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.*;

public record InboxFilter(Long teamId, String scope, String category, Boolean unreadOnly, String q) {
    private static final Map<String,List<String>> TYPES = Map.of(
        "approval", List.of("TEAM_APPROVAL","DEPLOY_GRANT"),
        "handoff", List.of("TEAM_HANDOFF"),
        "work", List.of("TEAM_WORK"),
        "invite", List.of("INVITE"),
        "alert", List.of("ALERT","ALERT_PERSONAL","ALERT_GOVERNANCE"),
        "announcement", List.of("ANNOUNCEMENT","TEAM_ANNOUNCEMENT"));

    /** “只看未读”不会改变未读总数，其余条件才会缩小计数范围。 */
    boolean includesAllUnread() {
        return teamId == null && scope == null && category == null && (q == null || q.isBlank());
    }

    Query query(EntityManager em, String operation, Long user, boolean teamMode, long through, boolean unread) {
        String where = " where n.userId=:userId and " + NoticeRepo.TEAM_VISIBLE + " and n.id<=:through";
        Map<String,Object> args = new HashMap<>(Map.of("userId",user,"teamMode",teamMode,"through",through));
        if (teamId != null) {
            if (teamId < 1 || scope != null) throw new BizException(400,"团队范围无效");
            where += " and n.teamId=:team";
            args.put("team", teamId);
        }
        if (scope != null) {
            if (!"personal".equals(scope)) throw new BizException(400,"范围无效");
            where += " and n.teamId is null";
        }
        if (category != null) {
            boolean other = "other".equals(category);
            if (!other && !TYPES.containsKey(category)) throw new BizException(400,"消息分类无效");
            where += other ? " and n.type not in :types" : " and n.type in :types";
            args.put("types",other ? TYPES.values().stream().flatMap(List::stream).toList() : TYPES.get(category));
        }
        if (q != null && !q.isBlank()) {
            if (q.length()>120) throw new BizException(400,"标题关键词过长");
            where += " and locate(lower(:keyword),lower(n.title))>0";
            args.put("keyword",q.trim());
        }
        if (unread || Boolean.TRUE.equals(unreadOnly)) where += " and n.read=0";
        Query query = em.createQuery(operation + where + (unread ? "" : " order by n.id desc"));
        args.forEach(query::setParameter);
        return query;
    }
}
