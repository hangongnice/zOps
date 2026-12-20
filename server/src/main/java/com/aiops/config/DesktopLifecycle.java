package com.aiops.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 本地启动器专用。文件只位于启动器限定访问的工作目录，不开放 HTTP 关机接口。 */
@Component
@ConditionalOnProperty(name = "zops.desktop.lifecycle", havingValue = "true")
public final class DesktopLifecycle {
    @EventListener
    public void start(ApplicationReadyEvent event) {
        ConfigurableApplicationContext context = event.getApplicationContext();
        Path request = Path.of("stop.request").toAbsolutePath();
        Thread.ofPlatform().daemon(true).name("zops-desktop-stop").start(() -> {
            while (context.isActive()) {
                try {
                    if (Files.isRegularFile(request) && Files.deleteIfExists(request)) {
                        context.close();
                        return;
                    }
                    Thread.sleep(Duration.ofMillis(500));
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (IOException denied) {
                    return;
                }
            }
        });
    }
}
