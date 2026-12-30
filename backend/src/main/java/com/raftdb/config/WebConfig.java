package com.raftdb.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

/**
 * Allow the RaftX Console (and local development tools) to call this node's
 * REST endpoints from a browser.
 *
 * The allowed origin patterns come from raftx.cors.allowed-origin-patterns
 * (application.properties), which in turn reads the CORS_ALLOWED_ORIGINS
 * environment variable. The default keeps local development working; set
 * CORS_ALLOWED_ORIGINS to the exact origin of any self-hosted console.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final String[] allowedOriginPatterns;

    public WebConfig(@Value("${raftx.cors.allowed-origin-patterns:"
            + "http://localhost:*,http://127.0.0.1:*}") String origins) {
        this.allowedOriginPatterns = Arrays.stream(origins.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns(allowedOriginPatterns)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*");
    }
}
