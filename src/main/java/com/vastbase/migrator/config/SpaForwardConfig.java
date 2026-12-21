package com.vastbase.migrator.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** SPA history 路由回退：非 /api 的单段路径 forward 到 index.html，支持浏览器直接访问/刷新子路由 */
@Configuration
public class SpaForwardConfig implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/{path:^(?!api$|assets$)[^\\.]+}").setViewName("forward:/index.html");
    }
}
