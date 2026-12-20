package com.aiops.common;

/**
 * HTML 转义工具。
 *
 * <p>通知正文在页面上是用 {@code v-html} 渲染的（公告确实是富文本）。但系统自动生成的
 * 通知里会拼接**用户提交的文本**——例如部署权限申请的「申请用途」，
 * 而这段文本会原样推给管理员。攻击者只要在申请用途里写一段脚本，
 * 管理员打开消息中心时就会执行，从而被读走 localStorage 里的令牌。
 *
 * <p>因此规则是：<b>系统生成的通知一律按纯文本转义，只有管理员撰写的公告才走 HTML 通道</b>。
 * 前端还有一层 DOMPurify 净化，两层不互相替代。
 */
public final class HtmlEscape {

    private HtmlEscape() {
    }

    /** 转义 HTML 特殊字符，使文本只能作为文本显示，不能被解析成标签或属性。 */
    public static String text(String raw) {
        if (raw == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
