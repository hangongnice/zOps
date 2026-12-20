package com.aiops.script;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 实例首次初始化脚本库时补齐默认脚本。
 */
@Component
public class BuiltinScriptSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BuiltinScriptSeeder.class);

    private final ScriptLibraryService service;

    public BuiltinScriptSeeder(ScriptLibraryService service) {
        this.service = service;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int added = service.initializeBuiltins();
            if (added > 0) {
                log.info("已补齐 {} 条内置脚本", added);
            }
        } catch (RuntimeException e) {
            // 内置脚本只是便利，补不上不该影响启动
            log.warn("补齐内置脚本失败：{}", e.getMessage());
        }
    }
}
