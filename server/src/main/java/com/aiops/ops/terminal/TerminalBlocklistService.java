package com.aiops.ops.terminal;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 终端的「风险命令拦截」清单。
 *
 * <p>这是用户自定义的额外黑名单：输入整行命中任一片段就不发送，只提示。
 * 平台内置的硬拦截（命令替换、K8S 核心组件写）仍然由服务端护栏负责，
 * 这一层挡的是「手滑」而不是「越权」。
 *
 * <p>存成换行分隔的纯文本放进 sys_config，不建新表。
 */
@Service
public class TerminalBlocklistService {

    static final String KEY = "terminal.blocked_commands";
    private static final int MAX_ITEMS = 200;
    private static final int MAX_ITEM_LEN = 200;

    private final SystemConfigService config;

    public TerminalBlocklistService(SystemConfigService config) {
        this.config = config;
    }

    public List<String> list() {
        String raw = config.get(KEY);
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            String t = line.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    /** 严格按配置片段匹配；仅用于服务端受控命令，不适用于 PTY 原始输入。 */
    public boolean blocks(String command) {
        if (command == null || command.isBlank()) return false;
        return list().stream().anyMatch(command::contains);
    }

    public List<String> save(List<String> items) {
        if (items == null) {
            throw new BizException(400, "清单不能为空");
        }
        if (items.size() > MAX_ITEMS) {
            throw new BizException(400, "最多 " + MAX_ITEMS + " 条");
        }
        List<String> clean = new ArrayList<>();
        for (String item : items) {
            if (item == null) {
                continue;
            }
            String t = item.trim();
            if (t.isEmpty()) {
                continue;
            }
            if (t.indexOf('\n') >= 0 || t.indexOf('\r') >= 0) {
                throw new BizException(400, "每条规则只能占一行");
            }
            if (t.length() > MAX_ITEM_LEN) {
                throw new BizException(400, "单条规则过长（上限 " + MAX_ITEM_LEN + " 字）");
            }
            if (!clean.contains(t)) {
                clean.add(t);
            }
        }
        String value = String.join("\n", clean);
        if (value.length() > 2000) throw new BizException(400, "规则总长度不能超过 2000 字");
        config.set(KEY, value);
        return clean;
    }
}
