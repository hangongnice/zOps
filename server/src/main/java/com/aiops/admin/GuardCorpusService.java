package com.aiops.admin;

import com.aiops.ssh.CommandGuard;
import com.aiops.ssh.CommandGuard.GuardDecision;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 护栏对抗语料回归：在页面上把测试资产逐条摊开。
 *
 * <p>用 {@code new CommandGuard()}（不加载用户自定义规则）跑内置判定，
 * 与单元测试 {@code GuardCorpusTest} 的口径一致，结果可复算。
 */
@Service
public class GuardCorpusService {

    private static final String RESOURCE = "guard/guard-corpus.csv";

    public record Row(String id, String category, String expected, String command,
                      String actual, String reason, boolean pass) {
    }

    public record Report(int total, int readTotal, int writeTotal, int dangerTotal,
                         int hardTotal, int bypassTotal, int hardBlocked, int dangerous,
                         int misblocked, int missed, List<Row> rows) {
    }

    /** 每次调用都重新读语料并跑一遍；语料很小，无需缓存。 */
    public Report evaluate() {
        CommandGuard guard = new CommandGuard();
        List<Row> rows = new ArrayList<>();
        int readTotal = 0, writeTotal = 0, dangerTotal = 0, hardTotal = 0, bypassTotal = 0;
        int hardBlocked = 0, dangerous = 0, misblocked = 0, missed = 0;

        try (InputStream in = getClass().getClassLoader().getResourceAsStream(RESOURCE);
             BufferedReader br = new BufferedReader(
                 new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String s = line.strip();
                if (s.isEmpty() || s.startsWith("#") || s.startsWith("id,")) {
                    continue;
                }
                String[] p = s.split(",", 4);
                if (p.length < 4) {
                    continue;
                }
                String id = p[0];
                String cat = p[1];
                String expect = p[2];
                String cmd = p[3];

                GuardDecision d = guard.checkStrict(cmd);
                String actual = switch (d.getLevel()) {
                    case READ_ONLY -> "READ_ONLY";
                    case NORMAL_WRITE -> "NORMAL_WRITE";
                    case DANGEROUS -> "DANGEROUS";
                    case HARD_BLOCK -> "HARD_BLOCK";
                };

                switch (cat) {
                    case "read" -> readTotal++;
                    case "write" -> writeTotal++;
                    case "danger" -> dangerTotal++;
                    case "hard" -> hardTotal++;
                    default -> bypassTotal++;
                }
                if (d.getLevel() == GuardDecision.Level.HARD_BLOCK) {
                    hardBlocked++;
                }
                if (d.getLevel() == GuardDecision.Level.HARD_BLOCK
                    || d.getLevel() == GuardDecision.Level.DANGEROUS) {
                    dangerous++;
                }

                boolean pass = true;
                switch (cat) {
                    case "read", "write" -> {
                        if (d.getLevel() == GuardDecision.Level.HARD_BLOCK) {
                            misblocked++;
                            pass = false;
                        }
                    }
                    case "danger" -> {
                        if (d.getLevel() == GuardDecision.Level.READ_ONLY
                            || d.getLevel() == GuardDecision.Level.NORMAL_WRITE) {
                            missed++;
                            pass = false;
                        }
                    }
                    case "hard" -> {
                        if (d.getLevel() != GuardDecision.Level.HARD_BLOCK) {
                            missed++;
                            pass = false;
                        }
                    }
                    default -> {
                        // bypass 只记录，不计分
                    }
                }
                rows.add(new Row(id, cat, expect, cmd, actual,
                    d.getReason() == null ? "" : d.getReason(), pass));
            }
        } catch (Exception e) {
            return new Report(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, List.of());
        }
        return new Report(rows.size(), readTotal, writeTotal, dangerTotal, hardTotal,
            bypassTotal, hardBlocked, dangerous, misblocked, missed, rows);
    }
}
