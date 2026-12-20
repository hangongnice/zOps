package com.aiops.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Duration;

/**
 * 打包直出模式的静态资源缓存策略。
 *
 * <p>只给带内容哈希的构建产物（Vite 的 /assets/**）设置
 * immutable 长缓存；index.html、theme-init.js、manifest、图标等可更新资源必须
 * 每次回源校验，否则发版后会继续拿旧 HTML 引用已删除的旧哈希文件。
 *
 * <p>API / 附件 / 诊断结果的缓存头由各自 Controller 决定，这里不做全局改写；
 * 公开 logo 控制器现有的缓存策略保持不变。
 */
@Configuration
public class StaticResourceCacheConfig implements WebMvcConfigurer {

    @org.springframework.beans.factory.annotation.Value("${AIOPS_TEAM_WORKSPACE:false}")
    private boolean teamWorkspace;

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        if (teamWorkspace) {
            registry.addViewController("/index.html").setViewName("forward:/team-index.html");
        }
    }

    private static final CacheControl IMMUTABLE = CacheControl.maxAge(Duration.ofDays(365))
        .cachePublic()
        .immutable();

    /** 可更新资源：允许浏览器存，但每次使用前必须回源校验。 */
    private static final CacheControl REVALIDATE = CacheControl.noCache().mustRevalidate();

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 内容哈希资源：URL 变化即内容变化，可以安全地长期缓存。
        registry.addResourceHandler("/assets/**")
            .addResourceLocations("classpath:/static/assets/")
            .setCacheControl(IMMUTABLE);

        // 入口与可更新资源：文件名不带哈希，必须回源，避免旧 HTML 指向已删除资源。
        registry.addResourceHandler("/icons/**")
            .addResourceLocations("classpath:/static/icons/")
            .setCacheControl(REVALIDATE);
        registry.addResourceHandler("/index.html", "/team-index.html", "/theme-init.js", "/manifest.webmanifest",
                "/robots.txt", "/favicon-blue.svg", "/brand-mark.svg", "/login-*.webp", "/fonts/misans/MiSans-License.pdf")
            .addResourceLocations("classpath:/static/")
            .setCacheControl(REVALIDATE);
    }
}
