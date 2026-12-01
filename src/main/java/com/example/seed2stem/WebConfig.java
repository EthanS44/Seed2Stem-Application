package com.example.seed2stem;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final SessionUserInterceptor sessionUserInterceptor;

    public WebConfig(SessionUserInterceptor sessionUserInterceptor) {
        this.sessionUserInterceptor = sessionUserInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(sessionUserInterceptor)
                .excludePathPatterns("/auth/**", "/css/**", "/vendor/**", "/*.png", "/*.jpeg", "/favicon.ico", "/error");
    }
}
