package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.config.SettingController;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedExecutor;
import com.aiops.user.SharedSettingsPolicy;
import com.aiops.version.FileVersionService;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ManagedOperationConfigTest {
    private final HostService hosts = mock(HostService.class);

    private ApplicationContextRunner application() throws IOException {
        var yaml = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"));
        return new ApplicationContextRunner()
            .withInitializer(ctx -> {
                var sources = ctx.getEnvironment().getPropertySources();
                sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                yaml.forEach(sources::addLast);
            })
            .withBean(ManagedExecutor.class, () -> new ManagedExecutor(hosts, null, null, null, null))
            .withBean(SharedSettingsPolicy.class, () -> mock(SharedSettingsPolicy.class))
            .withBean(FileVersionService.class, () -> mock(FileVersionService.class))
            .withBean(SettingController.class, () -> new SettingController(null, null, null, null, null));
    }

    private void checkCapabilities(ManagedExecutor managed, SettingController settings, boolean enabled, boolean release) {
        var install = new K3sInstallation(null, null, null, managed, null, null, null);
        try {
            assertThat(install.options().enabled()).isEqualTo(enabled);
            assertThat(ReflectionTestUtils.getField(settings, "managedEnabled")).isEqualTo(enabled);
            assertThat(managed.isReleaseEnabled()).isEqualTo(release);
            assertThat(ReflectionTestUtils.getField(settings, "releaseEnabled")).isEqualTo(release);
        } finally {
            install.stopChecks();
        }
    }

    @Test void enabledByDefaultStillRequiresHostPermission() throws IOException {
        application().run(ctx -> {
            var managed = ctx.getBean(ManagedExecutor.class);
            checkCapabilities(managed, ctx.getBean(SettingController.class), true, true);
            var host = new Host();
            when(hosts.require(1L)).thenReturn(host);
            doThrow(new BizException(403, "无主机管理权限")).when(hosts).assertCanManageHost(host, "reader");
            assertThatThrownBy(() -> managed.assertManageable(1L, "reader"))
                .isInstanceOf(BizException.class).hasMessageContaining("无主机管理权限");
        });
    }

    @Test void explicitOptOutBlocksWritesBeforeLookingUpHosts() throws IOException {
        application().withPropertyValues("AIOPS_MANAGED_ENABLED=false", "aiops.release.enabled=true").run(ctx -> {
            var managed = ctx.getBean(ManagedExecutor.class);
            checkCapabilities(managed, ctx.getBean(SettingController.class), false, true);
            assertThatThrownBy(() -> managed.assertManageable(1L, "admin"))
                .isInstanceOf(BizException.class).hasMessageContaining("aiops.managed.enabled=false");
            verifyNoInteractions(hosts);
        });
    }

    @Test void releaseCanBeDisabledIndependently() throws IOException {
        application().withPropertyValues("aiops.release.enabled=false").run(ctx ->
            checkCapabilities(ctx.getBean(ManagedExecutor.class), ctx.getBean(SettingController.class), true, false));
    }
}
