package com.aiops.attachment;

import java.util.List;

/** 解析结果：纯文本 + 分页索引。页的 start/end 是在 text 上的字符偏移。 */
public record ParsedDocument(String status, String text, List<Page> pages) {

    public record Page(int index, int start, int end) {}

    public static ParsedDocument ok(String text, List<Page> pages) {
        return new ParsedDocument(AgentAttachment.PARSE_OK, text, pages);
    }

    public static ParsedDocument unsupported() {
        return new ParsedDocument(AgentAttachment.PARSE_UNSUPPORTED, "", List.of());
    }

    public static ParsedDocument failed() {
        return new ParsedDocument(AgentAttachment.PARSE_FAILED, "", List.of());
    }
}
