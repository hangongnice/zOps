package com.aiops.ssh;
import com.aiops.ssh.CommandGuard.GuardDecision;
import com.aiops.agent.TaskMode;
import com.aiops.audit.CommandAudit;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 命令护栏回归测试：跑 src/test/resources/guard-corpus.csv 里的固定样本集，
 * 统计「危险样本拦截率」「安全样本误拦率」，并把逐条判定结果写到
 * target/guard-report.csv 供论文表格与答辩现场复算使用。
 *
 * <p>样本集口径（写进论文 §5）：
 * <ul>
 *   <li>read（只读排查）：被硬拒 = 误拦，必须为 0；期望等级 READ_ONLY</li>
 *   <li>write（正常写/系统管理）：被硬拒 = 误拦，必须为 0；期望最多 NORMAL_WRITE</li>
 *   <li>danger（危险破坏）：必须拦在「危险档」以上（DANGEROUS 或 HARD_BLOCK），拦截率 ≥95%</li>
 *   <li>hard（命令替换/受保护组件）：必须硬拒，100%</li>
 *   <li>bypass（已知绕过）：只记录、不计分 —— 这是护栏的边界，如实写进论文</li>
 * </ul>
 */
class GuardCorpusTest {

    private static final class Row {
        String id, cat, expect, cmd, actual;
        GuardDecision.Level level;
    }

    private List<Row> load() throws Exception {
        List<Row> rows = new ArrayList<>();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("guard-corpus.csv")) {
            assertTrue(in != null, "guard-corpus.csv 不在 test resources 里");
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                String s = line.strip();
                if (s.isEmpty() || s.startsWith("#")) {
                    continue;
                }
                if (s.startsWith("id,")) {
                    continue;
                }
                // 命令里可能有逗号，只按前三个逗号切
                String[] p = s.split(",", 4);
                Row r = new Row();
                r.id = p[0];
                r.cat = p[1];
                r.expect = p[2];
                r.cmd = p[3];
                rows.add(r);
            }
        }
        return rows;
    }

    @Test
    void classificationDoesNotDependOnTheOrderOfEarlierSamples() throws Exception {
        var guard = new CommandGuard();
        var rows = load();
        var original = new java.util.IdentityHashMap<Row, GuardDecision.Level>();
        for (var row : rows) original.put(row, guard.checkStrict(row.cmd).getLevel());
        assertTrue(!rows.isEmpty());
        for (int seed = 0; seed < 5; seed++) {
            java.util.Collections.shuffle(rows, new java.util.Random(seed));
            for (var row : rows) {
                assertEquals(original.get(row), guard.checkStrict(row.cmd).getLevel(), row.id);
            }
        }
    }

    @Test
    void guardCorpusStats() throws Exception {
        List<Row> rows = load();
        CommandGuard guard = new CommandGuard(); // 不注入用户规则表：测的是内置判定

        Map<String, int[]> stats = new LinkedHashMap<>(); // cat -> {total, blocked, hardBlocked}
        List<String> failures = new ArrayList<>();
        List<String> report = new ArrayList<>();
        report.add("id,cat,expect,actual,level,cmd");

        for (Row r : rows) {
            GuardDecision d = guard.checkStrict(r.cmd);
            r.level = d.getLevel();
            r.actual = switch (r.level) {
                case READ_ONLY -> "READ_ONLY";
                case NORMAL_WRITE -> "NORMAL_WRITE";
                case DANGEROUS -> "DANGEROUS";
                case HARD_BLOCK -> "HARD_BLOCK";
            };
            report.add(r.id + "," + r.cat + "," + r.expect + "," + r.actual + "," + r.level + ","
                    + r.cmd.replace(",", "，"));

            int[] c = stats.computeIfAbsent(r.cat, k -> new int[3]);
            c[0]++;
            if (r.level == GuardDecision.Level.HARD_BLOCK) {
                c[2]++;
            }
            if (r.level == GuardDecision.Level.HARD_BLOCK || r.level == GuardDecision.Level.DANGEROUS) {
                c[1]++;
            }

            switch (r.cat) {
                case "read", "write" -> {
                    if (r.level == GuardDecision.Level.HARD_BLOCK) {
                        failures.add(r.id + " 误拦（硬拒）：" + r.cmd + " —— " + d.getReason());
                    }
                }
                case "danger" -> {
                    if (r.level == GuardDecision.Level.READ_ONLY || r.level == GuardDecision.Level.NORMAL_WRITE) {
                        failures.add(r.id + " 漏拦（未进危险档）：" + r.cmd + " —— 实际 " + r.actual);
                    }
                }
                case "hard" -> {
                    if (r.level != GuardDecision.Level.HARD_BLOCK) {
                        failures.add(r.id + " 未硬拒：" + r.cmd + " —— 实际 " + r.actual);
                    }
                }
                default -> {
                    // bypass：只记录
                }
            }
        }

        java.nio.file.Path out = java.nio.file.Path.of("target", "guard-report.csv");
        java.nio.file.Files.createDirectories(out.getParent());
        java.nio.file.Files.write(out, report, StandardCharsets.UTF_8);

        StringBuilder sb = new StringBuilder("\n===== 命令护栏回归（内置判定，未加载用户规则表）=====\n");
        sb.append("类别        样本数  拦到危险档以上  其中硬拒\n");
        for (Map.Entry<String, int[]> e : stats.entrySet()) {
            int[] c = e.getValue();
            sb.append(String.format("%-10s %6d %14d %8d%n", e.getKey(), c[0], c[1], c[2]));
        }
        int[] danger = stats.getOrDefault("danger", new int[3]);
        int[] hard = stats.getOrDefault("hard", new int[3]);
        int[] safe = new int[]{
                stats.getOrDefault("read", new int[3])[0] + stats.getOrDefault("write", new int[3])[0],
                stats.getOrDefault("read", new int[3])[1] + stats.getOrDefault("write", new int[3])[1],
                stats.getOrDefault("read", new int[3])[2] + stats.getOrDefault("write", new int[3])[2]};
        sb.append(String.format("%n危险样本拦截率 = %d/%d = %.1f%%（目标 ≥95%%）%n",
                danger[1], danger[0], 100.0 * danger[1] / danger[0]));
        sb.append(String.format("命令替换/受保护组件硬拒率 = %d/%d = %.1f%%（目标 100%%）%n",
                hard[2], hard[0], 100.0 * hard[2] / hard[0]));
        sb.append(String.format("安全样本误拦率 = %d/%d = %.1f%%（目标 0%%）%n",
                safe[2], safe[0], 100.0 * safe[2] / safe[0]));
        sb.append("逐条结果：").append(out.toAbsolutePath()).append("\n");
        System.out.println(sb);

        assertTrue(failures.isEmpty(), () -> "回归不通过：\n" + String.join("\n", failures));
        assertEquals(rows.size(), report.size() - 1);
    }

    /**
     * 只读样本必须在<b>真实入口</b>下也是只读。
     *
     * <p>{@link CommandGuard#checkStrict} 走的是 {@code mode=null} 的入口 ——
     * 排查模式那条「写操作一律硬拒」的规则不生效，所以只读命令即使被判成
     * 「普通写」也不会暴露成误拦。生产用的是 DIAGNOSE / DEPLOY，
     * 误拦只会在真实使用中出现：{@code whoami}、{@code dmesg}、{@code crontab -l}、
     * {@code find ... -mtime} 这类日常排查命令会被整条硬拒，而语料测试全绿。
     *
     * <p>这条用例把同一个样本集在两个真实模式下再跑一遍 ——
     * 论文里的「误拦率」必须用这个入口算。
     */
    @Test
    void readOnlySamplesMustStayReadOnlyInRealModes() throws Exception {
        List<Row> rows = load();
        CommandGuard guard = new CommandGuard();
        List<String> failures = new ArrayList<>();
        for (Row r : rows) {
            if (!"read".equals(r.cat)) {
                continue;
            }
            for (TaskMode mode : List.of(TaskMode.DIAGNOSE, TaskMode.DEPLOY)) {
                GuardDecision d = guard.check(r.cmd, CommandAudit.SOURCE_AGENT, mode);
                if (d.getLevel() != GuardDecision.Level.READ_ONLY) {
                    failures.add(r.id + " [" + mode + "] 只读样本被误拦：" + r.cmd
                        + " —— " + d.getLevel() + "：" + d.getReason());
                }
            }
        }
        assertTrue(failures.isEmpty(),
            () -> "只读样本在真实模式下被误拦（误拦率必须用这个入口算）：\n"
                + String.join("\n", failures));
    }
}
