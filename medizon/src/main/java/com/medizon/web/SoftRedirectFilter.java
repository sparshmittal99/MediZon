package com.medizon.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * The Android app sends small forms in the background (app-nav.js, header {@code X-MZ-Soft}) so it can choose how the
 * next screen joins the Back history. A script can't see where a redirect points, so for those posts the redirect
 * comes back as a plain reply with the address in {@code X-MZ-Location}. The page that follows is asked for as usual,
 * with its one-off message still waiting for it.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class SoftRedirectFilter extends OncePerRequestFilter {

    static final String ASK = "X-MZ-Soft";
    static final String LOCATION = "X-MZ-Location";

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || request.getHeader(ASK) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(request, new HttpServletResponseWrapper(response) {
            @Override
            public void sendRedirect(String location) throws IOException {
                answer(location);
            }

            @Override
            public void sendRedirect(String location, int status, boolean clearBuffer) throws IOException {
                answer(location);
            }

            private void answer(String location) throws IOException {
                resetBuffer();
                setStatus(SC_OK);
                setHeader(LOCATION, location);
                setHeader("Cache-Control", "no-store");
                flushBuffer();
            }
        });
    }
}
