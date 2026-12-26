package com.medizon.web;

import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterConfig;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/** Only a form the app sends in the background is told where to go next; every other redirect stays one. */
class SoftRedirectFilterTest {

    private static MockHttpServletResponse send(String method, boolean soft) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/cart/coupon");
        if (soft) request.addHeader(SoftRedirectFilter.ASK, "1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        SoftRedirectFilter filter = new SoftRedirectFilter();
        filter.init(new MockFilterConfig());
        filter.doFilter(request, response, new MockFilterChain(new HttpServlet() {
            @Override
            protected void service(HttpServletRequest req, HttpServletResponse res) throws IOException {
                res.sendRedirect("/cart");
            }
        }));
        return response;
    }

    @Test
    void backgroundFormIsToldWhereToGo() throws Exception {
        MockHttpServletResponse r = send("POST", true);
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getHeader(SoftRedirectFilter.LOCATION)).isEqualTo("/cart");
        assertThat(r.getHeader("Location")).isNull();
        assertThat(r.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    void otherRedirectsAreUntouched() throws Exception {
        assertThat(send("POST", false).getRedirectedUrl()).isEqualTo("/cart");
        assertThat(send("GET", true).getRedirectedUrl()).isEqualTo("/cart");
    }
}
