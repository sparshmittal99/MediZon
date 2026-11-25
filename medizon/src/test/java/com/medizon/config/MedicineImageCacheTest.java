package com.medizon.config;

import com.medizon.service.CartService;
import com.medizon.service.CurrentUser;
import com.medizon.service.FileStorageService;
import com.medizon.service.LiveUpdates;
import com.medizon.web.AppPageCache;
import com.medizon.web.PhoneRequiredInterceptor;
import com.medizon.web.VisitInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Product pictures are kept by browsers, the app and Cloudflare; pages still aren't (they show personal data). */
@SpringJUnitWebConfig(MedicineImageCacheTest.Config.class)
class MedicineImageCacheTest {

    static final Path DIR;
    static {
        try {
            DIR = Files.createTempDirectory("mz-images");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import(WebConfig.class)
    static class Config {
        @Bean FileStorageService fileStorage() throws IOException { return new FileStorageService(DIR.toString()); }
        @Bean VisitInterceptor visitInterceptor() throws Exception { return passing(mock(VisitInterceptor.class)); }
        @Bean PhoneRequiredInterceptor phoneRequired() throws Exception { return passing(mock(PhoneRequiredInterceptor.class)); }

        /** A mocked interceptor lets requests through to the page, like the real ones do for a visitor. */
        static <T extends org.springframework.web.servlet.HandlerInterceptor> T passing(T interceptor) throws Exception {
            org.mockito.Mockito.when(interceptor.preHandle(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.any())).thenReturn(true);
            return interceptor;
        }
        @Bean Page page() { return new Page(); }
        @Bean Views views() { return new Views(); }
        @Bean AppPageCache appPageCache() {
            return new AppPageCache(mock(CurrentUser.class), mock(LiveUpdates.class), mock(CartService.class));
        }

        /** Spring Security's default headers (no-store on everything that sets nothing itself), as in production. */
        @Bean
        SecurityFilterChain chain(HttpSecurity http) throws Exception {
            http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
            return http.build();
        }
    }

    @RestController
    static class Page {
        @GetMapping("/some-page")
        String page() { return "hello"; }
    }

    @Controller
    static class Views {
        @GetMapping("/orders") String orders() { return "orders/list"; }
        @GetMapping("/pay") String checkout() { return "checkout"; }
        @GetMapping("/go") String go() { return "redirect:/orders"; }
    }

    static final String APP_UA = "Mozilla/5.0 (Linux; Android 14; wv) MediZonApp/1.0 MediZonDevice/Phone";

    @Autowired
    WebApplicationContext context;

    @Test
    void aProductPictureIsKeptForAYear() throws Exception {
        Files.write(DIR.resolve("medicine-images").resolve("0b7c2a1e-pic.png"), new byte[]{(byte) 0x89, 'P', 'N', 'G'});
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

        mvc.perform(get("/medicine-images/0b7c2a1e-pic.png"))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(header().string("Cache-Control", "max-age=31536000, public, immutable"))
                .andExpect(header().doesNotExist("Pragma"));
    }

    @Test
    void pagesAreStillNotStored() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(get("/some-page"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    /** Back in the app shows the kept page at once; a normal visit still asks the server (no-cache). */
    @Test
    void theAppKeepsPagesForBack() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(get("/orders").header("User-Agent", APP_UA))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-cache"))
                .andExpect(header().doesNotExist("Pragma"))
                .andExpect(model().attributeExists("appPageKey", "appPageVersion", "appPageUser"));
    }

    @Test
    void theWebsiteAndPaymentPagesAreStillNotStored() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(get("/orders"))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(model().attributeDoesNotExist("appPageKey"));
        mvc.perform(get("/pay").header("User-Agent", APP_UA))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
        mvc.perform(get("/go").header("User-Agent", APP_UA))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }
}
