package com.aiops.attachment;

import java.nio.file.Path;

import tools.jackson.databind.ObjectMapper;

/**
 * 独立文档解析进程入口。
 *
 * <p>不启动 Spring、不读取应用配置、不继承数据库/模型/SSH 凭据环境变量；
 * 只接收「输入文件、显示名、结果文件」三个参数。父进程负责硬超时与强制终止；
 * 这里的看门狗是第二道保险，防止父进程异常退出后 worker 长期滞留。
 */
public final class DocumentParserWorker {

    private DocumentParserWorker() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException("expected file, name, result");
        }
        Thread watchdog = Thread.ofPlatform().daemon().name("parse-watchdog").start(() -> {
            try {
                Thread.sleep(50_000);
                Runtime.getRuntime().halt(124);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            // 仅包内测试会传入；生产父进程从不下发这个属性。
            long delayMs = Long.getLong("opsmind.parse.test.delayMs", 0L);
            if (delayMs > 0) {
                Thread.sleep(delayMs);
            }
            ParsedDocument parsed = new DocumentParser().parseAdmitted(Path.of(args[0]), args[1]);
            new ObjectMapper().writeValue(Path.of(args[2]).toFile(), parsed);
        } finally {
            watchdog.interrupt();
        }
    }
}
