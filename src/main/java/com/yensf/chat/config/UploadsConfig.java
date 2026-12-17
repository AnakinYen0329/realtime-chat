package com.yensf.chat.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;

/** Serves locally-stored chat images (fallback when no object storage configured). */
@Configuration
public class UploadsConfig implements WebMvcConfigurer {
    private final String localDir;
    public UploadsConfig(@Value("${app.storage.local-dir:uploads}") String localDir) {
        this.localDir = localDir;
    }
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Path.of(localDir).toAbsolutePath().toUri().toString();
        registry.addResourceHandler("/uploads/**").addResourceLocations(location);
    }
}
