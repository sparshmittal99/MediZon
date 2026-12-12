package com.medizon.config;

import com.medizon.service.AppReleaseService;
import com.medizon.service.FileStorageService;
import com.medizon.web.AppPageCache;
import com.medizon.web.PhoneRequiredInterceptor;
import com.medizon.web.VisitInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Duration;

@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final VisitInterceptor visitInterceptor;
    private final PhoneRequiredInterceptor phoneRequired;
    private final FileStorageService fileStorage;
    private final AppPageCache appPageCache;

    /**
     * Uploaded medicine images are public, unlike prescription files. Each upload gets a new random name and a file is
     * never overwritten (a new picture is a new name), so browsers, the app and Cloudflare keep them for a year without
     * asking again; without this every screen downloaded every picture afresh.
     */
    static final CacheControl MEDICINE_IMAGE_CACHE = CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler(FileStorageService.MEDICINE_IMAGE_PATH + "**")
                .addResourceLocations(fileStorage.imageRoot().toUri().toString())
                .setCacheControl(MEDICINE_IMAGE_CACHE);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(visitInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns("/admin/**", "/api/**", "/error", "/css/**", "/js/**", "/images/**", "/uploads/**",
                        FileStorageService.MEDICINE_IMAGE_PATH + "**", AppReleaseService.DOWNLOAD_PATH + "**");
        // Customers without a mobile number add one first (pages only; the JSON API and sign-in pages are left alone)
        registry.addInterceptor(phoneRequired)
                .addPathPatterns("/**")
                .excludePathPatterns("/account/phone", "/account/secure", "/logout", "/login", "/login/**", "/oauth2/**",
                        "/api/**", "/error", "/help", "/css/**", "/js/**", "/images/**", "/fonts/**", "/uploads/**",
                        "/favicon*", "/apple-touch-icon*", "/.well-known/**", "/admin/**",
                        FileStorageService.MEDICINE_IMAGE_PATH + "**", AppReleaseService.DOWNLOAD_PATH + "**");
        // Android app: Back shows the kept page at once (pages only)
        registry.addInterceptor(appPageCache)
                .addPathPatterns("/**")
                .excludePathPatterns("/api/**", "/error", "/css/**", "/js/**", "/images/**", "/fonts/**", "/uploads/**",
                        FileStorageService.MEDICINE_IMAGE_PATH + "**", AppReleaseService.DOWNLOAD_PATH + "**");
    }
}
